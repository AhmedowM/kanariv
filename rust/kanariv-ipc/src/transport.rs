//! Connection setup for Unix domain sockets and Windows named pipes.

use std::io::{self, Read, Write};
use std::sync::atomic::AtomicBool;
use std::sync::Arc;
use std::time::Duration;

use kanariv_platform::{read_exact_until, write_all_until, Deadline, Endpoint, Stream};

/// Default client connect budget when waiting for `ERROR_PIPE_BUSY` to drain.
const DEFAULT_CONNECT_BUDGET: Duration = Duration::from_millis(5000);

/// A durably connected IPC endpoint.
pub struct Connection {
    stream: Stream,
    nonblocking: bool,
}

impl Connection {
    /// Connects to a named pipe (`\\.\pipe\...`) or Unix socket path.
    ///
    /// # Errors
    /// Propagates the platform connect error.
    pub fn connect(path: &str) -> io::Result<Self> {
        Self::connect_timeout(path, DEFAULT_CONNECT_BUDGET)
    }

    /// Connects with an explicit retry budget for busy Windows pipe endpoints.
    ///
    /// # Errors
    /// Propagates the platform connect error.
    pub fn connect_timeout(path: &str, timeout: Duration) -> io::Result<Self> {
        Ok(Self {
            stream: Stream::connect(&Endpoint::new(path), timeout)?,
            nonblocking: false,
        })
    }

    /// Sends raw bytes (callers normally pass a framed payload).
    ///
    /// # Errors
    /// Propagates the platform write error.
    pub fn send_bytes(&mut self, bytes: &[u8]) -> io::Result<()> {
        self.stream.write_all(bytes)?;
        self.stream.flush()
    }

    /// Reads exactly one framed payload.
    ///
    /// # Errors
    /// Propagates read errors and refuses frames above
    /// [`crate::frame::MAX_FRAME`].
    pub fn recv_bytes(&mut self) -> io::Result<Vec<u8>> {
        super::frame::decode_from(&mut self.stream)
    }

    /// Sends a pre-framed request and reads one framed reply within `timeout`,
    /// using nonblocking I/O and [`Deadline`] without spawning a helper thread.
    ///
    /// # Errors
    /// Returns `TimedOut` when `timeout` expires, or the underlying I/O error.
    pub fn transact_until(
        &mut self,
        framed_request: &[u8],
        timeout: Duration,
    ) -> io::Result<Vec<u8>> {
        if !self.nonblocking {
            self.stream.set_nonblocking()?;
            self.nonblocking = true;
        }
        let stop = Arc::new(AtomicBool::new(false));
        let budget = Deadline::after(timeout, &stop);
        // If the server immediately answers with a Busy frame and closes the
        // socket before we finish writing (e.g. `server::refuse`), write_all_until
        // can fail with BrokenPipe / ConnectionReset while the Busy reply is
        // already buffered for reading.
        if let Err(err) = write_all_until(&mut self.stream, framed_request, &budget) {
            if !matches!(
                err.kind(),
                io::ErrorKind::BrokenPipe | io::ErrorKind::ConnectionReset
            ) {
                return Err(err);
            }
        }
        let mut header = [0u8; 4];
        read_exact_until(&mut self.stream, &mut header, &budget)?;
        let (is_binary, len) = super::frame::decode_header(header)?;
        let mut payload = vec![0u8; len];
        if !payload.is_empty() {
            read_exact_until(&mut self.stream, &mut payload, &budget)?;
        }
        if is_binary {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "unexpected binary frame in JSON transact_until",
            ));
        }
        Ok(payload)
    }

    /// Sends a pre-framed request and reads one framed reply (JSON or Binary) within `timeout`.
    ///
    /// # Errors
    /// Returns `TimedOut` when `timeout` expires, or the underlying I/O error.
    pub fn transact_frame_until(
        &mut self,
        framed_request: &[u8],
        timeout: Duration,
    ) -> io::Result<super::frame::Frame> {
        if !self.nonblocking {
            self.stream.set_nonblocking()?;
            self.nonblocking = true;
        }
        let stop = Arc::new(AtomicBool::new(false));
        let budget = Deadline::after(timeout, &stop);
        if let Err(err) = write_all_until(&mut self.stream, framed_request, &budget) {
            if !matches!(
                err.kind(),
                io::ErrorKind::BrokenPipe | io::ErrorKind::ConnectionReset
            ) {
                return Err(err);
            }
        }
        let mut header = [0u8; 4];
        read_exact_until(&mut self.stream, &mut header, &budget)?;
        let (is_binary, len) = super::frame::decode_header(header)?;
        let mut payload = vec![0u8; len];
        if !payload.is_empty() {
            read_exact_until(&mut self.stream, &mut payload, &budget)?;
        }
        Ok(if is_binary {
            super::frame::Frame::Binary(payload)
        } else {
            super::frame::Frame::Json(payload)
        })
    }

    /// Reads one framed JSON payload within `timeout` (used by streaming subscriptions).
    ///
    /// # Errors
    /// Returns `TimedOut` when `timeout` expires, or the underlying I/O error.
    pub fn recv_bytes_until(&mut self, timeout: Duration) -> io::Result<Vec<u8>> {
        if !self.nonblocking {
            self.stream.set_nonblocking()?;
            self.nonblocking = true;
        }
        let stop = Arc::new(AtomicBool::new(false));
        let budget = Deadline::after(timeout, &stop);
        let mut header = [0u8; 4];
        read_exact_until(&mut self.stream, &mut header, &budget)?;
        let (is_binary, len) = super::frame::decode_header(header)?;
        let mut payload = vec![0u8; len];
        if !payload.is_empty() {
            read_exact_until(&mut self.stream, &mut payload, &budget)?;
        }
        if is_binary {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "unexpected binary frame in recv_bytes_until",
            ));
        }
        Ok(payload)
    }
}

impl Read for Connection {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.stream.read(buf)
    }
}

impl Write for Connection {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.stream.write(buf)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.stream.flush()
    }
}
