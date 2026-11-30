//! Round trip through a real listener: accept, exchange bytes, and the
//! `close` that unblocks a parked accept.

use std::io::{self, Read, Write};
use std::sync::mpsc;
use std::time::Duration;

use kanariv_platform::{read_exact_until, Deadline, Endpoint, Listener};

#[cfg(windows)]
fn client(path: &str) -> io::Result<impl Read + Write> {
    std::fs::OpenOptions::new()
        .read(true)
        .write(true)
        .open(path)
}

#[cfg(unix)]
fn client(path: &str) -> io::Result<impl Read + Write> {
    std::os::unix::net::UnixStream::connect(path)
}

fn endpoint(tag: &str) -> Endpoint {
    let unique = format!("kanariv-platform-{tag}-{}", std::process::id());
    #[cfg(windows)]
    {
        Endpoint::new(format!(r"\\.\pipe\{unique}"))
    }
    #[cfg(unix)]
    {
        let _ = unique;
        Endpoint::new(format!(
            "{}/kanariv-platform-{tag}-{}.sock",
            std::env::temp_dir().display(),
            std::process::id()
        ))
    }
}

#[test]
fn accepted_stream_carries_bytes_both_ways() {
    let listener = Listener::bind(&endpoint("echo")).expect("bind");
    let path = listener.path().to_string();

    std::thread::scope(|scope| {
        scope.spawn(|| {
            let mut stream = listener.accept().expect("accept");
            let mut request = [0_u8; 4];
            stream.read_exact(&mut request).expect("read");
            assert_eq!(&request, b"ping");
            stream.write_all(b"pong").expect("write");
            stream.flush().expect("flush");
        });

        let mut stream = client(&path).expect("connect");
        stream.write_all(b"ping").expect("write");
        stream.flush().expect("flush");
        let mut reply = [0_u8; 4];
        stream.read_exact(&mut reply).expect("read");
        assert_eq!(&reply, b"pong");
    });
}

#[test]
fn close_returns_from_a_parked_accept() {
    let listener = Listener::bind(&endpoint("wake")).expect("bind");
    let (sender, receiver) = mpsc::channel();

    std::thread::scope(|scope| {
        scope.spawn(|| {
            let _ = sender.send(listener.accept().err());
        });
        // Long enough that the thread is parked in the platform call, not just
        // about to enter it.
        std::thread::sleep(Duration::from_millis(200));
        listener.close();

        let error = receiver
            .recv_timeout(Duration::from_secs(5))
            .expect("accept returned after close")
            .expect("accept failed");
        assert_eq!(error.kind(), io::ErrorKind::Interrupted);
    });
}

/// The daemon's idle timeout needs the difference between "nothing yet" and
/// "gone", which a nonblocking read does not report on its own: a Windows pipe
/// in NOWAIT mode answers both with a zero-length success.
#[test]
fn a_polling_stream_distinguishes_idle_from_closed() {
    let listener = Listener::bind(&endpoint("poll")).expect("bind");
    let path = listener.path().to_string();
    let accepted = std::thread::spawn(move || listener.accept());
    let mut client = client(&path).expect("client");
    let mut stream = accepted.join().expect("join").expect("accept");
    stream.set_nonblocking().expect("nonblocking");

    let stop = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
    let mut buf = [0u8; 4];

    let err = read_exact_until(
        &mut stream,
        &mut buf,
        &Deadline::after(Duration::from_millis(150), &stop),
    )
    .expect_err("idle");
    assert_eq!(err.kind(), io::ErrorKind::TimedOut);

    client.write_all(b"ping").expect("write");
    read_exact_until(
        &mut stream,
        &mut buf,
        &Deadline::after(Duration::from_secs(5), &stop),
    )
    .expect("data");
    assert_eq!(&buf, b"ping");

    drop(client);
    let err = read_exact_until(
        &mut stream,
        &mut buf,
        &Deadline::after(Duration::from_secs(5), &stop),
    )
    .expect_err("closed");
    assert_eq!(err.kind(), io::ErrorKind::UnexpectedEof);
}

/// The C++ D-10 case, driven in a fixed order rather than by racing a live accept
/// loop: with no acceptor running, a client opens the only listening instance and
/// closes it without a word. `ConnectNamedPipe` then answers that handle with
/// `ERROR_NO_DATA` for as long as it is retried, so a loop that merely sleeps and
/// calls it again is a live but deaf daemon -- every later client gets
/// `ERROR_PIPE_BUSY`, and the daemon never recovers on its own.
#[test]
fn a_vanished_client_leaves_the_listener_listening() {
    let listener = Listener::bind(&endpoint("vanish")).expect("bind");
    let path = listener.path().to_string();

    drop(client(&path).expect("probe connects"));

    let served = std::thread::spawn(move || loop {
        let mut stream = listener.accept().expect("accept");
        let mut request = [0_u8; 4];
        match stream.read_exact(&mut request) {
            Ok(()) => return &request == b"ping",
            // On Unix, the vanished client is still in the listen backlog, so
            // the first accept yields EOF before the later client arrives.
            Err(err) if err.kind() == io::ErrorKind::UnexpectedEof => continue,
            Err(err) => panic!("read: {err:?}"),
        }
    });
    // Long enough for the accept thread to hit the dead instance and replace it.
    std::thread::sleep(Duration::from_millis(200));
    let mut client = client(&path).expect("a later client still gets in");
    client.write_all(b"ping").expect("write");
    assert!(served.join().expect("join"), "the exchange completes");
}
