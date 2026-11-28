//! Connection setup for Unix domain sockets and Windows named pipes.

use std::io::{self, Read, Write};

#[cfg(unix)]
mod imp {
    use std::io;

    pub type Raw = std::os::unix::net::UnixStream;

    pub fn connect(path: &str) -> io::Result<Raw> {
        std::os::unix::net::UnixStream::connect(path)
    }
}

#[cfg(windows)]
mod imp {
    use std::fs::OpenOptions;
    use std::io;
    use std::time::{Duration, Instant};

    pub type Raw = std::fs::File;

    // ERROR_PIPE_BUSY: a live listener whose instances are all momentarily taken
    // (a burst of clients, or the daemon between consuming one instance and
    // creating the next). `IpcClient::connect` waits in slices rather than
    // giving up, because one fixed wait can outlast the caller's deadline. A
    // dead daemon answers ERROR_FILE_NOT_FOUND, so waiting never slows the
    // "not running" case.
    const ERROR_PIPE_BUSY: i32 = 231;
    const BUSY_SLICE: Duration = Duration::from_millis(50);
    // Bounded by the daemon's own request timeout: past it, the reply this
    // connection would carry is already doomed.
    const BUSY_BUDGET: Duration = Duration::from_millis(5000);

    pub fn connect(path: &str) -> io::Result<Raw> {
        let until = Instant::now() + BUSY_BUDGET;
        loop {
            match open(path) {
                Ok(file) => return Ok(file),
                Err(err) if err.raw_os_error() == Some(ERROR_PIPE_BUSY) => {
                    if Instant::now() >= until {
                        return Err(err);
                    }
                    std::thread::sleep(BUSY_SLICE);
                }
                Err(err) => return Err(err),
            }
        }
    }

    fn open(path: &str) -> io::Result<Raw> {
        OpenOptions::new().read(true).write(true).open(path)
    }
}

/// A durably connected IPC endpoint.
pub struct Connection {
    stream: imp::Raw,
}

impl Connection {
    /// Connects to a named pipe (`\\.\pipe\...`) or Unix socket path.
    ///
    /// # Errors
    /// Propagates the platform connect error.
    pub fn connect(path: &str) -> io::Result<Self> {
        Ok(Self {
            stream: imp::connect(path)?,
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
