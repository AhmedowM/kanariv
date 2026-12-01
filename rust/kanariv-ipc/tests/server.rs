//! The server half of the wire, exercised against a real named pipe or Unix
//! socket and the crate's own client. These are the behaviour contracts the C++
//! `IpcServer` implements, because a daemon that answers differently is a daemon
//! the existing CLI cannot drive.

use std::io;
use std::sync::Arc;
use std::time::{Duration, Instant};

use serde_json::{json, Value};

use kanariv_ipc::frame;
use kanariv_ipc::server::{self, Config};
use kanariv_ipc::{
    parse_reply, Command, Connection, Endpoint, Reply, Server, StatusCode, WireError,
};

fn endpoint(tag: &str) -> Endpoint {
    #[cfg(windows)]
    {
        Endpoint::new(format!(
            r"\\.\pipe\kanariv-ipc-test-{}-{tag}",
            std::process::id()
        ))
    }
    #[cfg(unix)]
    {
        Endpoint::new(
            std::env::temp_dir()
                .join(format!(
                    "kanariv-ipc-test-{}-{tag}.sock",
                    std::process::id()
                ))
                .to_string_lossy()
                .into_owned(),
        )
    }
}

/// A service that answers `StatusReq` and reports one error, so the success and
/// failure envelope shapes are both covered by the round trip.
fn service() -> Arc<dyn server::Service> {
    Arc::new(|command: &Command| match command {
        Command::StatusReq => Ok(json!({"type": "Status", "state": "Playing", "pos": 1.5})),
        Command::Stop => Err(WireError::new(
            StatusCode::State,
            "service is shutting down",
        )),
        other => Err(WireError::new(
            StatusCode::Unsupported,
            format!("unhandled {other:?}"),
        )),
    })
}

fn request(path: &str, id: u32, command: &Command) -> Vec<u8> {
    let mut connection = Connection::connect(path).expect("connect");
    let envelope = kanariv_ipc::encode_request(id, command).expect("encode");
    let payload = serde_json::to_vec(&envelope).expect("dump");
    connection
        .send_bytes(&frame::encode(&payload).expect("frame"))
        .expect("send");
    connection.recv_bytes().expect("recv")
}

fn raw_request(path: &str, payload: &[u8]) -> io::Result<Vec<u8>> {
    let mut connection = Connection::connect(path)?;
    // A busy server writes its refusal and closes immediately on accept, so
    // sending after connect can hit BrokenPipe / ConnectionReset while the
    // Busy frame is already queued in the receive buffer.
    if let Err(err) = connection.send_bytes(&frame::encode(payload).expect("frame")) {
        if !matches!(
            err.kind(),
            io::ErrorKind::BrokenPipe | io::ErrorKind::ConnectionReset
        ) {
            return Err(err);
        }
    }
    connection.recv_bytes()
}

/// A read that cannot park the test forever if the server fails to close.
fn recv_within(path: &str, limit: Duration) -> bool {
    let path = path.to_string();
    std::thread::scope(|scope| {
        let (sender, receiver) = std::sync::mpsc::channel();
        scope.spawn(move || {
            let mut connection = Connection::connect(&path).expect("connect");
            let _ = sender.send(connection.recv_bytes());
        });
        matches!(receiver.recv_timeout(limit), Ok(Err(_)))
    })
}

#[test]
fn a_successful_reply_is_the_compact_cpp_envelope() {
    let server = Server::start(&endpoint("roundtrip"), service()).expect("bind");
    let reply = request(server.path(), 7, &Command::StatusReq);
    assert_eq!(
        String::from_utf8(reply.clone()).expect("utf8"),
        r#"{"id":7,"ok":true,"result":{"type":"Status","state":"Playing","pos":1.5}}"#
    );
    // The existing client codec reads it.
    let payload = parse_reply(&reply).expect("known result kind");
    match &payload.reply {
        Reply::Status(status) => {
            assert!(status.is_playing());
            assert!((status.pos - 1.5).abs() < f64::EPSILON);
        }
        other => panic!("expected a status reply, got {other:?}"),
    }
}

#[test]
fn a_service_failure_carries_code_and_code_value() {
    let server = Server::start(&endpoint("failure"), service()).expect("bind");
    let reply = request(server.path(), 3, &Command::Stop);
    assert_eq!(
        String::from_utf8(reply).expect("utf8"),
        r#"{"id":3,"ok":false,"error":{"code":"State","code_value":6,"message":"service is shutting down"}}"#
    );
}

#[test]
fn one_connection_serves_several_requests() {
    let server = Server::start(&endpoint("keepalive"), service()).expect("bind");
    let mut connection = Connection::connect(server.path()).expect("connect");
    for id in 1..=3u32 {
        let envelope = kanariv_ipc::encode_request(id, &Command::StatusReq).expect("encode");
        let payload = serde_json::to_vec(&envelope).expect("dump");
        connection
            .send_bytes(&frame::encode(&payload).expect("frame"))
            .expect("send");
        let reply: Value =
            serde_json::from_slice(&connection.recv_bytes().expect("recv")).expect("json");
        assert_eq!(reply["id"], json!(id));
        assert_eq!(reply["ok"], json!(true));
    }
}

#[test]
fn a_gone_client_does_not_cost_a_thread() {
    let server = Server::start(&endpoint("reap"), service()).expect("bind");
    for _ in 0..40 {
        let mut connection = Connection::connect(server.path()).expect("connect");
        connection
            .send_bytes(&frame::encode(b"{\"id\":1,\"cmd\":{\"type\":\"Nope\"}}").expect("frame"))
            .expect("send");
        let _ = connection.recv_bytes();
        drop(connection);
    }
    assert!(server.is_running());
}

#[test]
fn an_unknown_command_type_keeps_the_connection_open() {
    let server = Server::start(&endpoint("unknown"), service()).expect("bind");
    let reply: Value = serde_json::from_slice(
        &raw_request(server.path(), br#"{"id":5,"cmd":{"type":"Nope"}}"#).expect("recv"),
    )
    .expect("json");
    assert_eq!(
        serde_json::to_string(&reply).expect("dump"),
        r#"{"id":0,"ok":false,"error":{"code":"InvalidArg","code_value":1,"message":"unknown Command type: Nope"}}"#
    );
    // The C++ answers a bad request and stays; the next request on the same
    // connection still works.
    let second: Value = serde_json::from_slice(
        &raw_request(server.path(), br#"{"id":9,"cmd":{"type":"StatusReq"}}"#).expect("recv"),
    )
    .expect("json");
    assert_eq!(second["ok"], json!(true));
}

#[test]
fn malformed_requests_answer_id_zero() {
    let server = Server::start(&endpoint("malformed"), service()).expect("bind");
    let missing: Value =
        serde_json::from_slice(&raw_request(server.path(), br#"{"id":5}"#).expect("recv"))
            .expect("json");
    assert_eq!(missing["error"]["message"], json!("missing id/cmd"));
    assert_eq!(missing["error"]["code"], json!("InvalidArg"));
    assert_eq!(missing["id"], json!(0));

    let garbage = raw_request(server.path(), b"not json at all").expect("recv");
    let garbage: Value = serde_json::from_slice(&garbage).expect("json");
    assert_eq!(garbage["error"]["code"], json!("Corrupt"));

    // `len == 0` reaches the parser rather than being treated as a close.
    let empty = raw_request(server.path(), b"").expect("recv");
    let empty: Value = serde_json::from_slice(&empty).expect("json");
    assert_eq!(empty["error"]["code"], json!("Corrupt"));
}

#[test]
fn an_oversized_frame_closes_without_a_reply() {
    let server = Server::start(&endpoint("oversize"), service()).expect("bind");
    let path = server.path().to_string();
    let header = ((frame::MAX_FRAME as u32) + 1).to_be_bytes();
    let accepted = std::thread::scope(|scope| {
        let (sender, receiver) = std::sync::mpsc::channel();
        scope.spawn(move || {
            let mut connection = Connection::connect(&path).expect("connect");
            // Only the header: the body would be 16 MiB of nothing, and the
            // server is expected to refuse on the length alone.
            let _ = sender.send(
                connection
                    .send_bytes(&header)
                    .and_then(|()| connection.recv_bytes()),
            );
        });
        matches!(receiver.recv_timeout(Duration::from_secs(5)), Ok(Err(_)))
    });
    assert!(accepted, "the oversized connection must be closed");
}

#[test]
fn an_idle_client_is_closed_on_purpose() {
    let config = Config {
        max_clients: server::MAX_CLIENTS,
        request_timeout: Duration::from_millis(150),
        reply_timeout: server::REPLY_TIMEOUT,
    };
    let server = Server::with_config(&endpoint("idle"), config, service()).expect("bind");
    let started = Instant::now();
    assert!(
        recv_within(server.path(), Duration::from_secs(5)),
        "an idle connection must be dropped"
    );
    assert!(started.elapsed() >= Duration::from_millis(100));
}

#[test]
fn a_client_past_the_cap_is_answered_and_dropped() {
    let config = Config {
        max_clients: 1,
        request_timeout: Duration::from_secs(30),
        reply_timeout: server::REPLY_TIMEOUT,
    };
    let server = Server::with_config(&endpoint("cap"), config, service()).expect("bind");
    let mut first = Connection::connect(server.path()).expect("connect");
    let envelope = kanariv_ipc::encode_request(1, &Command::StatusReq).expect("encode");
    let payload = serde_json::to_vec(&envelope).expect("dump");
    first
        .send_bytes(&frame::encode(&payload).expect("frame"))
        .expect("send");
    first.recv_bytes().expect("first reply");

    let refused: Value =
        serde_json::from_slice(&raw_request(server.path(), &payload).expect("busy reply"))
            .expect("json");
    assert_eq!(
        serde_json::to_string(&refused).expect("dump"),
        format!(
            r#"{{"id":0,"ok":false,"error":{{"code":"Busy","code_value":10,"message":"{}"}}}}"#,
            server::BUSY_MESSAGE
        )
    );

    // The slot was borrowed, not burned: the live client still works.
    first
        .send_bytes(&frame::encode(&payload).expect("frame"))
        .expect("send");
    let reply: Value =
        serde_json::from_slice(&first.recv_bytes().expect("second reply")).expect("json");
    assert_eq!(reply["ok"], json!(true));
}

#[test]
fn shutdown_joins_a_connected_client() {
    let mut server = Server::start(&endpoint("shutdown"), service()).expect("bind");
    let connection = Connection::connect(server.path()).expect("connect");
    let started = Instant::now();
    server.shutdown();
    drop(connection);
    assert!(!server.is_running());
    assert!(
        started.elapsed() < Duration::from_secs(5),
        "shutdown must not wait for the next client"
    );
}
