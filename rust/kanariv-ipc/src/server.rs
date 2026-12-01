//! The daemon side of the wire: accept loop, framing, envelope, deadlines.
//!
//! This is `src/service/ipc_server.cpp`'s transport half, with the service
//! dispatch left as a [`Service`] callback so the daemon's state machine can be
//! built without touching sockets. Every number and message here is the C++
//! one: byte-mode pipes and 0700 Unix sockets come from [`kanariv_platform`],
//! the frame ceiling and envelope come from [`crate::frame`].
//!
//! Deliberately *not* mirrored: the C++ last-resort handler writes
//! `"server error: <what()>"` onto the wire, leaking an exception string to
//! whatever connected. A panic here ends the connection thread instead, which
//! closes the pipe exactly as the C++ `catch (...)` arm does.

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::Duration;

use serde_json::{json, Map, Value};

use kanariv_platform::{read_exact_until, write_all_until, Deadline, Endpoint, Listener, Stream};

use crate::command::Command;
use crate::error::{StatusCode, WireError};
use crate::frame;

/// `IpcServer::Impl::maxClients`: a connection past this is answered and dropped
/// instead of given a thread.
pub const MAX_CLIENTS: usize = 32;
/// `IpcServer::Impl::requestTimeout`: an idle client is closed on purpose, so a
/// leaked CLI process cannot pin a thread forever.
pub const REQUEST_TIMEOUT: Duration = Duration::from_millis(5000);
/// `IpcServer::Impl::replyTimeout` for one framed reply.
pub const REPLY_TIMEOUT: Duration = Duration::from_millis(5000);
/// The accept loop's pause after an unexpected failure, as in the C++: a
/// descriptor-exhaustion error would otherwise spin the thread.
pub const ACCEPT_RETRY: Duration = Duration::from_millis(50);
/// `IpcServer`'s busy reply text, which a client surfaces verbatim.
pub const BUSY_MESSAGE: &str = "server busy: too many concurrent connections";

/// What a service returns for one command: the `result` object, or the error the
/// envelope carries as `ok:false`.
pub type Dispatch = Result<Value, WireError>;

/// Everything the transport needs from the daemon.
pub trait Service: Send + Sync + 'static {
    /// Dispatches one parsed IPC command and returns either its JSON result or a [`WireError`].
    fn dispatch(&self, command: &Command) -> Dispatch;
}

impl<F> Service for F
where
    F: Fn(&Command) -> Dispatch + Send + Sync + 'static,
{
    fn dispatch(&self, command: &Command) -> Dispatch {
        self(command)
    }
}

/// The budgets a server runs with; the defaults are the C++ constants.
#[derive(Clone, Copy, Debug)]
pub struct Config {
    /// Maximum number of concurrent client connection threads before returning [`BUSY_MESSAGE`].
    pub max_clients: usize,
    /// Timeout for reading a single framed request from a connected client.
    pub request_timeout: Duration,
    /// Timeout for writing a single framed reply to a connected client.
    pub reply_timeout: Duration,
}

impl Default for Config {
    fn default() -> Self {
        Self {
            max_clients: MAX_CLIENTS,
            request_timeout: REQUEST_TIMEOUT,
            reply_timeout: REPLY_TIMEOUT,
        }
    }
}

/// A running listener with its connection threads.
///
/// Dropping it stops the daemon's transport: the flag makes every transfer loop
/// return, `Listener::close` wakes a parked `accept`, and both joins are bounded
/// by those same checks.
pub struct Server {
    listener: Arc<Listener>,
    stop: Arc<AtomicBool>,
    accept: Option<JoinHandle<()>>,
    clients: Arc<Mutex<Vec<JoinHandle<()>>>>,
}

impl Server {
    /// Binds `endpoint` and starts accepting, with the C++ timeouts and cap.
    ///
    /// # Errors
    /// The bind error from the platform layer: a stale socket file is replaced,
    /// so a failure here means another daemon really is listening.
    pub fn start(endpoint: &Endpoint, service: Arc<dyn Service>) -> std::io::Result<Self> {
        Self::with_config(endpoint, Config::default(), service)
    }

    /// Same as [`Server::start`] with explicit budgets.
    ///
    /// # Errors
    /// As [`Server::start`].
    pub fn with_config(
        endpoint: &Endpoint,
        config: Config,
        service: Arc<dyn Service>,
    ) -> std::io::Result<Self> {
        let listener = Arc::new(Listener::bind(endpoint)?);
        let stop = Arc::new(AtomicBool::new(false));
        let clients = Arc::new(Mutex::new(Vec::new()));
        let accept = {
            let listener = Arc::clone(&listener);
            let stop = Arc::clone(&stop);
            let clients = Arc::clone(&clients);
            std::thread::spawn(move || accept_loop(&listener, config, &service, &stop, &clients))
        };
        Ok(Self {
            listener,
            stop,
            accept: Some(accept),
            clients,
        })
    }

    /// The endpoint being served, for a client that connects to it.
    #[must_use]
    pub fn path(&self) -> &str {
        self.listener.path()
    }

    /// Whether `shutdown` has been called.
    #[must_use]
    pub fn is_running(&self) -> bool {
        !self.stop.load(Ordering::Acquire)
    }

    /// Stops accepting, wakes in-flight transfers, and joins every thread.
    pub fn shutdown(&mut self) {
        self.stop.store(true, Ordering::Release);
        // A thread parked in `accept` is not woken by a flag, so the listener
        // connects to itself; `Listener::close` bounds that probe as the C++
        // shutdown does.
        self.listener.close();
        if let Some(handle) = self.accept.take() {
            let _ = handle.join();
        }
        let handles = {
            let mut guard = self
                .clients
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            std::mem::take(&mut *guard)
        };
        for handle in handles {
            let _ = handle.join();
        }
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        Server::shutdown(self);
    }
}

/// One accept iteration per client, and a reap before the cap check so a slot
/// freed by an idle close is reusable.
fn accept_loop(
    listener: &Arc<Listener>,
    config: Config,
    service: &Arc<dyn Service>,
    stop: &Arc<AtomicBool>,
    clients: &Arc<Mutex<Vec<JoinHandle<()>>>>,
) {
    loop {
        if stop.load(Ordering::Acquire) {
            return;
        }
        let stream = match listener.accept() {
            Ok(stream) => stream,
            // `Interrupted` is the close probe; anything else is a transient
            // accept failure, which must not take the daemon's listener down.
            Err(err) if err.kind() == std::io::ErrorKind::Interrupted => return,
            Err(_) => {
                std::thread::sleep(ACCEPT_RETRY);
                continue;
            }
        };
        let mut guard = clients
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        guard.retain(|handle| !handle.is_finished());
        if guard.len() >= config.max_clients {
            drop(guard);
            refuse(stream, config, stop);
            continue;
        }
        let service = Arc::clone(service);
        let stop = Arc::clone(stop);
        guard.push(std::thread::spawn(move || {
            serve(stream, config, &service, &stop);
        }));
    }
}

/// Serves one connection until the peer closes, goes idle past
/// `request_timeout`, or a transfer fails.
fn serve(mut stream: Stream, config: Config, service: &Arc<dyn Service>, stop: &Arc<AtomicBool>) {
    // A connection that cannot poll is dropped rather than left blocking.
    if stream.set_nonblocking().is_err() {
        return;
    }
    loop {
        let budget = Deadline::after(config.request_timeout, stop);
        let mut header = [0u8; 4];
        if read_exact_until(&mut stream, &mut header, &budget).is_err() {
            return;
        }
        // `u32::from_be_bytes` keeps the C++ header decode, and the ceiling is
        // checked before the payload is allocated.
        let len = u32::from_be_bytes(header) as usize;
        if len > frame::MAX_FRAME {
            return;
        }
        let mut payload = vec![0u8; len];
        if !payload.is_empty() && read_exact_until(&mut stream, &mut payload, &budget).is_err() {
            return;
        }
        let (id, outcome) = handle_request(&payload, service);
        let reply = reply_frame(id, &outcome);
        let Ok(framed) = frame::encode(&reply) else {
            return;
        };
        let write_budget =
            Deadline::after_with_grace(config.reply_timeout, stop, Duration::from_millis(100));
        if write_all_until(&mut stream, &framed, &write_budget).is_err() {
            return;
        }
    }
}

/// The over-cap path: answer with `Busy`, then drop. Configuring nonblocking
/// mode first with a short budget keeps a non-reading peer from stalling the
/// accept loop's refusal.
fn refuse(mut stream: Stream, _config: Config, stop: &Arc<AtomicBool>) {
    if stream.set_nonblocking().is_err() {
        return;
    }
    let outcome = Err(WireError::new(StatusCode::Busy, BUSY_MESSAGE));
    let Ok(framed) = frame::encode(&reply_frame(0, &outcome)) else {
        return;
    };
    let budget = Deadline::after(Duration::from_millis(50), stop);
    let _ = write_all_until(&mut stream, &framed, &budget);
}

/// One request payload to one reply payload, as the C++ connection loop does it:
/// a malformed request is answered with `id: 0` and the connection stays open.
pub fn handle_request(payload: &[u8], service: &Arc<dyn Service>) -> (u64, Dispatch) {
    match parse_request(payload) {
        Ok((id, command)) => (id, service.dispatch(&command)),
        Err(err) => (0, Err(err)),
    }
}

/// Parses the `IpcRequest` envelope `{"id": n, "cmd": {...}}`.
///
/// # Errors
/// `InvalidArg` for a missing field or an unknown command type, `Corrupt` for
/// JSON that will not parse or carry a usable `id`.
pub fn parse_request(payload: &[u8]) -> Result<(u64, Command), WireError> {
    let Ok(value) = serde_json::from_slice::<Value>(payload) else {
        return Err(WireError::corrupt("request is not valid JSON".to_string()));
    };
    let id = value.get("id").cloned();
    let cmd = value.get("cmd").cloned();
    let (Some(id), Some(cmd)) = (id, cmd) else {
        return Err(WireError::invalid_arg("missing id/cmd"));
    };
    let Some(id) = id.as_u64() else {
        return Err(WireError::corrupt("id is not a number"));
    };
    let command = serde_json::from_value::<Command>(cmd).map_err(|err| request_error(&err))?;
    Ok((id, command))
}

/// `deserializeRequest`'s two faces of failure: an unrecognized tag is the
/// caller's fault (`InvalidArg` with the type named), anything else is a
/// malformed request.
fn request_error(err: &serde_json::Error) -> WireError {
    let text = err.to_string();
    match text
        .strip_prefix("unknown variant `")
        .and_then(|rest| rest.split('`').next())
    {
        Some(name) => WireError::invalid_arg(format!("unknown Command type: {name}")),
        None => WireError::corrupt(text),
    }
}

/// Builds `serializeReply`'s object: `id`, `ok`, then `result` or `error`.
#[must_use]
pub fn envelope(id: u64, outcome: &Dispatch) -> Value {
    let mut body = Map::new();
    body.insert("id".to_string(), json!(id));
    match outcome {
        Ok(result) => {
            body.insert("ok".to_string(), json!(true));
            body.insert("result".to_string(), result.clone());
        }
        Err(err) => {
            body.insert("ok".to_string(), json!(false));
            body.insert(
                "error".to_string(),
                json!({
                    "code": err.code.as_str(),
                    "code_value": err.code.as_value(),
                    "message": err.message,
                }),
            );
        }
    }
    Value::Object(body)
}

/// One reply as compact JSON, which is what `Json::dump()` produces. A result
/// the serializer refuses (a non-finite float) becomes an internal error rather
/// than an empty frame.
fn reply_frame(id: u64, outcome: &Dispatch) -> Vec<u8> {
    serde_json::to_vec(&envelope(id, outcome)).unwrap_or_else(|_| {
        serde_json::to_vec(&envelope(
            id,
            &Err(WireError::new(
                StatusCode::Internal,
                "result is not JSON-representable",
            )),
        ))
        .unwrap_or_default()
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::RepeatMode;
    use crate::TagBatchEditEntry;

    /// The C++ client writes every optional key, so the request the Rust daemon
    /// receives is the one `Command` serializes. Round-tripping the shapes with
    /// renamed, omitted, and null-valued fields is what keeps `parse_request`
    /// able to read a real client.
    #[test]
    fn a_serialized_request_parses_back_into_its_command() {
        let samples = [
            Command::Play,
            Command::StatusReq,
            Command::Seek { seconds: 12.5 },
            Command::VolumeSet {
                level: None,
                mute: Some(true),
                delta_pct: None,
            },
            Command::PlayFiles {
                paths: vec!["a.wav".to_string()],
                save: true,
            },
            Command::QueueCreate {
                name: "night".to_string(),
            },
            Command::QueueRepeat {
                mode: Some(RepeatMode::One),
            },
            Command::TagBatchEdit {
                dry_run: false,
                entries: vec![TagBatchEditEntry {
                    id: Some(4),
                    path: None,
                    field: "artist".to_string(),
                    value: "x".to_string(),
                }],
            },
        ];
        for (id, command) in samples.iter().enumerate() {
            let envelope = crate::encode_request(id as u32, command).expect("encode");
            let payload = serde_json::to_vec(&envelope).expect("dump");
            let (parsed_id, parsed) = parse_request(&payload).expect("parse");
            assert_eq!(parsed_id, id as u64);
            // Compared on the wire: the daemon answers what the client meant.
            let again = crate::encode_request(parsed_id as u32, &parsed).expect("re-encode");
            assert_eq!(
                serde_json::to_string(&again).expect("dump"),
                String::from_utf8(payload.clone()).expect("utf8")
            );
        }
    }

    #[test]
    fn an_unknown_type_is_named_and_every_other_shape_is_corrupt() {
        let err = parse_request(br#"{"id":1,"cmd":{"type":"Nonesuch"}}"#).expect_err("unknown");
        assert_eq!(err.code, StatusCode::InvalidArg);
        assert_eq!(err.message, "unknown Command type: Nonesuch");
        // A known type with a missing member is the daemon's complaint, not the
        // protocol's.
        let err = parse_request(br#"{"id":1,"cmd":{"type":"Seek"}}"#).expect_err("missing field");
        assert_eq!(err.code, StatusCode::Corrupt);
    }

    #[test]
    fn the_error_object_carries_both_code_spellings() {
        let outcome = Err(WireError::new(StatusCode::NotFound, "no such track"));
        assert_eq!(
            serde_json::to_string(&envelope(9, &outcome)).expect("dump"),
            r#"{"id":9,"ok":false,"error":{"code":"NotFound","code_value":2,"message":"no such track"}}"#
        );
    }
}
