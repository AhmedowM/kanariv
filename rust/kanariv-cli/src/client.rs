//! Request/response client with the daemon's framing and timeout policy.

use std::sync::mpsc;
use std::time::Duration;

use crate::error::{Error, Result, StatusCode};
use crate::ipc::{encode, encode_request, parse_reply, Command, Connection, Payload};

pub const DEFAULT_TIMEOUT: Duration = Duration::from_millis(2000);
pub const BATCH_TIMEOUT: Duration = Duration::from_secs(5 * 60);
pub const LONG_TIMEOUT: Duration = Duration::from_secs(30 * 60);

/// `statusWaitMargin`: the daemon holds a `StatusWait` open for the full
/// requested time, so the transport has to outwait it by a margin.
pub const STATUS_WAIT_MARGIN: Duration = Duration::from_millis(500);

/// `kanariv::ipc::transportPolicyFor`: the deadline class attached to each
/// command's schema row. Unlisted commands are Interactive.
#[must_use]
pub fn deadline_for(command: &Command) -> Duration {
    match command {
        Command::QueueAddBatch { .. }
        | Command::QueueRemoveBatch { .. }
        | Command::PlaylistExport { .. }
        | Command::PlaylistImport { .. }
        | Command::LibraryAdd { .. }
        | Command::LibraryMaintenance { .. }
        | Command::TagBatchEdit { .. } => BATCH_TIMEOUT,
        Command::LibraryScan { .. } | Command::LibraryAnalyze { .. } => LONG_TIMEOUT,
        _ => DEFAULT_TIMEOUT,
    }
}

/// Connect-only check (used for readiness and teardown polling).
#[must_use]
pub fn probe(socket_path: &str) -> bool {
    Connection::connect(socket_path).is_ok()
}

/// Sends one command and waits for its reply.
///
/// A failed connect is reported as `State/"daemon not running"` (the
/// transport detail is uninteresting to users and would break parity). The
/// exchange runs on a worker thread so a wedged peer surfaces `Io/"timeout"`
/// instead of blocking forever, mirroring `Client::send`.
pub fn send(socket_path: &str, command: &Command, timeout: Duration) -> Result<Payload> {
    let (sender, receiver) = mpsc::channel();
    let socket = socket_path.to_string();
    let command = command.clone();
    std::thread::spawn(move || {
        let result = transact(&socket, &command);
        let _ = sender.send(result);
    });

    match receiver.recv_timeout(timeout) {
        Ok(result) => result,
        Err(mpsc::RecvTimeoutError::Timeout | mpsc::RecvTimeoutError::Disconnected) => {
            Err(Error::new(StatusCode::Timeout, "timeout"))
        }
    }
}

fn transact(socket_path: &str, command: &Command) -> Result<Payload> {
    let mut connection = Connection::connect(socket_path)
        .map_err(|_| Error::new(StatusCode::State, "daemon not running"))?;
    transfer(&mut connection, command)
}

fn transfer(connection: &mut Connection, command: &Command) -> Result<Payload> {
    let request = encode_request(1, command)?;
    let payload = serde_json::to_vec(&request)
        .map_err(|err| Error::new(StatusCode::Corrupt, err.to_string()))?;
    connection
        .send_bytes(&encode(&payload)?)
        .map_err(|err| Error::io(format!("send failed: {err}")))?;
    let reply = connection
        .recv_bytes()
        .map_err(|err| Error::io(format!("recv failed: {err}")))?;
    parse_reply(&reply).map_err(Error::from)
}

/// `kanariv::client::Session`: one connection reused across a stream of
/// commands. A status-observing loop polls every few hundred milliseconds, and
/// reconnecting on each poll would churn a daemon thread per update.
pub struct Session {
    socket_path: String,
    connection: Option<Connection>,
}

impl Session {
    #[must_use]
    pub fn new(socket_path: &str) -> Self {
        Self {
            socket_path: socket_path.to_string(),
            connection: None,
        }
    }

    /// Sends one command over the cached connection. A failed transfer drops it,
    /// so the next call reconnects; the command itself is never retried, because
    /// it may already have run.
    pub fn send(&mut self, command: &Command, timeout: Duration) -> Result<Payload> {
        let mut connection = match self.connection.take() {
            Some(connection) => connection,
            None => match Connection::connect(&self.socket_path) {
                Ok(connection) => connection,
                Err(_) => return Err(Error::new(StatusCode::State, "daemon not running")),
            },
        };
        let command = command.clone();
        let (sender, receiver) = mpsc::channel();
        std::thread::spawn(move || {
            let result = transfer(&mut connection, &command);
            // The connection travels back with the result so a healthy stream is
            // kept; on any error the caller discards the pair it receives.
            let _ = sender.send((result, connection));
        });

        match receiver.recv_timeout(timeout) {
            Ok((Ok(payload), connection)) => {
                self.connection = Some(connection);
                Ok(payload)
            }
            Ok((Err(err), _)) => Err(err),
            Err(mpsc::RecvTimeoutError::Timeout | mpsc::RecvTimeoutError::Disconnected) => {
                Err(Error::new(StatusCode::Timeout, "timeout"))
            }
        }
    }

    /// `Session::waitForStatus`: blocks until the status changes or `timeout`
    /// elapses, with the transport budget carrying the margin over the daemon's
    /// own wait.
    pub fn wait_for_status(&mut self, timeout: Duration) -> Result<Payload> {
        let wait_ms = i32::try_from(timeout.as_millis()).unwrap_or(i32::MAX);
        self.send(
            &Command::StatusWait {
                timeout_ms: wait_ms,
            },
            timeout + STATUS_WAIT_MARGIN,
        )
    }
}
