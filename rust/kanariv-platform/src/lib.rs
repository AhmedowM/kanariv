//! OS-facing IPC listeners.
//!
//! This crate is the exception to the workspace's `forbid(unsafe_code)`: a
//! daemon's listening socket cannot be built without platform calls, so instead
//! of spreading `unsafe` through the service or loosening the rule everywhere,
//! all of it lives here behind one small safe API. Everything above it
//! (`kanariv-ipc` and up) stays unsafe-free.
//!
//! The shape mirrors `src/service/ipc_server.cpp`: a `Listener` owns the
//! listening endpoint and hands out connected `Stream`s, and `close` makes a
//! blocked `accept` return so a shutdown does not wait for the next client.

use std::io::{self, Read, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

#[cfg(unix)]
mod unix;
#[cfg(unix)]
pub use unix::Listener;
#[cfg(unix)]
pub use unix::Stream;
#[cfg(unix)]
pub use unix::{pid_alive, spawn_detached, FileLock};

#[cfg(windows)]
mod windows;
#[cfg(windows)]
pub use windows::Listener;
#[cfg(windows)]
pub use windows::Stream;
#[cfg(windows)]
pub use windows::{pid_alive, spawn_detached, FileLock};

#[cfg(not(any(unix, windows)))]
mod wasm;
#[cfg(not(any(unix, windows)))]
pub use wasm::Listener;
#[cfg(not(any(unix, windows)))]
pub use wasm::Stream;
#[cfg(not(any(unix, windows)))]
pub use wasm::{pid_alive, spawn_detached, FileLock};

/// A listening endpoint, named exactly as the daemon names it: a
/// `\\.\pipe\...` path on Windows, a filesystem socket path elsewhere.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Endpoint {
    path: String,
}

impl Endpoint {
    /// Creates an IPC endpoint from a socket path or Windows named pipe name.
    #[must_use]
    pub fn new(path: impl Into<String>) -> Self {
        Self { path: path.into() }
    }

    /// Returns the endpoint path or pipe name.
    #[must_use]
    pub fn path(&self) -> &str {
        &self.path
    }
}

// All non-unix/non-windows targets use the `wasm` stub module above.

/// The error `accept` reports once the listener has been closed.
#[must_use]
pub fn interrupted_error() -> io::Error {
    io::Error::new(io::ErrorKind::Interrupted, "listener closed")
}

/// `ipc_io.hpp`'s poll interval: transfers are nonblocking with a bounded sleep,
/// never a blocking read, so one stalled client cannot hold a connection thread.
const POLL_INTERVAL: Duration = Duration::from_millis(2);
/// `ipc_io.hpp`'s largest single read; a pipe buffer may be smaller.
const READ_CHUNK: usize = 64 * 1024;
/// `ipc_io.hpp`'s largest single write, so a reply cannot wedge a full pipe.
const WRITE_CHUNK: usize = 4096;

/// A transfer budget: an absolute deadline plus the server's shutdown flag.
///
/// Both belong together because every C++ transfer loop checks the stop token
/// between polls: `shutdown` must interrupt a connection mid-frame rather than
/// after the next request.
pub struct Deadline {
    at: Instant,
    stop: Arc<AtomicBool>,
    stop_grace: Duration,
    stopped_at: std::sync::OnceLock<Instant>,
}

impl Deadline {
    /// Creates a deadline that expires after `timeout` or when `stop` becomes `true`.
    #[must_use]
    pub fn after(timeout: Duration, stop: &Arc<AtomicBool>) -> Self {
        Self::after_with_grace(timeout, stop, Duration::ZERO)
    }

    /// Creates a deadline that grants `stop_grace` after `stop` becomes true before
    /// interrupting an in-flight transfer (so final replies can flush).
    #[must_use]
    pub fn after_with_grace(
        timeout: Duration,
        stop: &Arc<AtomicBool>,
        stop_grace: Duration,
    ) -> Self {
        Self {
            at: Instant::now() + timeout,
            stop: Arc::clone(stop),
            stop_grace,
            stopped_at: std::sync::OnceLock::new(),
        }
    }

    /// A budget that never expires, for a caller that only wants the stop check.
    #[must_use]
    pub fn until(at: Instant, stop: &Arc<AtomicBool>) -> Self {
        Self {
            at,
            stop: Arc::clone(stop),
            stop_grace: Duration::ZERO,
            stopped_at: std::sync::OnceLock::new(),
        }
    }

    fn expired(&self) -> bool {
        Instant::now() >= self.at
    }

    fn stopped(&self) -> bool {
        if !self.stop.load(Ordering::Relaxed) {
            return false;
        }
        if self.stop_grace.is_zero() {
            return true;
        }
        let first = *self.stopped_at.get_or_init(Instant::now);
        first.elapsed() >= self.stop_grace
    }

    /// The error for a transfer that the budget ended: `TimedOut`, `Interrupted`
    /// or `UnexpectedEof`, mirroring `IoStatus::{Timeout,Stopped,Closed}`.
    fn overrun(&self) -> io::Error {
        if self.stopped() {
            interrupted_error()
        } else {
            io::Error::new(io::ErrorKind::TimedOut, "transfer deadline exceeded")
        }
    }
}

/// `ERROR_NO_DATA`: a nonblocking pipe with nothing buffered, and the same code
/// for a write whose buffer is momentarily full. Never a dead connection.
fn would_block(err: &io::Error) -> bool {
    err.kind() == io::ErrorKind::WouldBlock || err.raw_os_error() == Some(232)
}

/// Reads exactly `out.len()` bytes before the budget runs out.
///
/// # Errors
/// `UnexpectedEof` when the peer closes mid-transfer, `TimedOut` when the
/// deadline passes, `Interrupted` when the server is shutting down.
pub fn read_exact_until<R: Read>(
    reader: &mut R,
    out: &mut [u8],
    budget: &Deadline,
) -> io::Result<()> {
    let mut got = 0usize;
    while got < out.len() {
        if budget.stopped() {
            return Err(interrupted_error());
        }
        let end = (got + READ_CHUNK).min(out.len());
        let span = &mut out[got..end];
        match reader.read(span) {
            // A zero-length read on a stream socket or a pipe means the peer is
            // gone, not that the call would have blocked.
            Ok(0) => return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "peer closed")),
            Ok(n) => got += n,
            Err(err) if err.kind() == io::ErrorKind::Interrupted => {}
            Err(err) if would_block(&err) => {
                if budget.expired() {
                    return Err(budget.overrun());
                }
                std::thread::sleep(POLL_INTERVAL);
            }
            Err(err) => return Err(err),
        }
    }
    Ok(())
}

/// Writes every byte of `data`, in chunks no larger than the pipe buffer, before
/// the budget runs out.
///
/// # Errors
/// `TimedOut` when the deadline passes, `Interrupted` when the server is
/// shutting down, otherwise the OS error from a dead connection.
pub fn write_all_until<W: Write>(writer: &mut W, data: &[u8], budget: &Deadline) -> io::Result<()> {
    let mut sent = 0usize;
    while sent < data.len() {
        if budget.stopped() {
            return Err(interrupted_error());
        }
        let span = &data[sent..(sent + WRITE_CHUNK).min(data.len())];
        match writer.write(span) {
            // A zero-length write means the buffer is momentarily full, the same
            // case `ERROR_NO_DATA` reports; a dead peer fails the call instead.
            Ok(0) => {
                if budget.expired() {
                    return Err(budget.overrun());
                }
                std::thread::sleep(POLL_INTERVAL);
            }
            Ok(n) => sent += n,
            Err(err) if err.kind() == io::ErrorKind::Interrupted => {}
            Err(err) if would_block(&err) => {
                if budget.expired() {
                    return Err(budget.overrun());
                }
                std::thread::sleep(POLL_INTERVAL);
            }
            Err(err) => return Err(err),
        }
    }
    Ok(())
}
