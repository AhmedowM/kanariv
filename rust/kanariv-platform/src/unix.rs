//! Unix domain socket listener.
//!
//! Mirrors the `#else` branch of `IpcServer::Impl::start`: create the parent
//! directory owner-only, unlink a stale socket, bind, and restrict the socket
//! file. The directory gate is the part Linux actually enforces.

use std::fs;
use std::io::{self, Read, Write};
use std::os::unix::fs::PermissionsExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};

/// `IpcServer::shutdown`'s wake budget, mirrored so both platforms bound the
/// same way.
const WAKE_ATTEMPTS: usize = 40;
const WAKE_PAUSE: std::time::Duration = std::time::Duration::from_millis(5);

use crate::Endpoint;

/// A listening Unix socket.
pub struct Listener {
    path: String,
    inner: UnixListener,
    closed: AtomicBool,
}

/// One accepted client connection.
pub struct Stream {
    inner: UnixStream,
}

impl Listener {
    /// Binds `endpoint`, replacing a stale socket file.
    ///
    /// # Errors
    /// The OS error from `create_dir_all`, `bind` or the permission setting; a
    /// stale socket file is removed first, so `AddrInUse` means another daemon
    /// really is listening.
    pub fn bind(endpoint: &Endpoint) -> io::Result<Self> {
        let path = Path::new(endpoint.path());
        if let Some(parent) = path
            .parent()
            .filter(|parent| !parent.as_os_str().is_empty())
        {
            fs::create_dir_all(parent)?;
            // Best-effort, like the C++: XDG_RUNTIME_DIR is already 0700 and the
            // /tmp fallback is the case this actually protects.
            let _ = fs::set_permissions(parent, fs::Permissions::from_mode(0o700));
        }
        // A previous crash leaves a socket file that bind() refuses to reuse.
        let _ = fs::remove_file(path);
        let inner = UnixListener::bind(path)?;
        let _ = fs::set_permissions(path, fs::Permissions::from_mode(0o700));
        Ok(Self {
            path: endpoint.path().to_string(),
            inner,
            closed: AtomicBool::new(false),
        })
    }

    /// The path this listener is bound to, for connecting a client.
    #[must_use]
    pub fn path(&self) -> &str {
        &self.path
    }

    /// Blocks until a client connects or `close` is called.
    ///
    /// # Errors
    /// `Interrupted` when the listener has been closed, otherwise the accept
    /// error from the OS.
    pub fn accept(&self) -> io::Result<Stream> {
        loop {
            if self.closed.load(Ordering::Acquire) {
                return Err(crate::interrupted_error());
            }
            match self.inner.accept() {
                Ok((stream, _)) => {
                    // Same as Windows: a connection that woke us because of
                    // `close` is the probe, so drop it and report interruption.
                    if self.closed.load(Ordering::Acquire) {
                        return Err(crate::interrupted_error());
                    }
                    return Ok(Stream { inner: stream });
                }
                Err(ref err) if err.kind() == io::ErrorKind::WouldBlock => {
                    return Err(crate::interrupted_error())
                }
                Err(ref err) if err.kind() == io::ErrorKind::Interrupted => {
                    if self.closed.load(Ordering::Relaxed) {
                        return Err(crate::interrupted_error());
                    }
                }
                Err(err) => return Err(err),
            }
        }
    }

    /// Makes a blocked `accept` return an error. The socket file is left in
    /// place; the daemon removes it on a clean exit, as `IpcServer` does.
    pub fn close(&self) {
        self.closed.store(true, Ordering::Relaxed);
        // A thread parked in `accept` is not woken by a flag, so connect to the
        // socket ourselves; the accept loop discards this connection and
        // returns. Bounded retries, as on Windows.
        for _ in 0..WAKE_ATTEMPTS {
            if UnixStream::connect(&self.path).is_ok() {
                break;
            }
            std::thread::sleep(WAKE_PAUSE);
        }
    }
}

impl Stream {
    /// Mirrors `detail::setNonBlocking`: the daemon refuses a connection it
    /// cannot poll, so no transfer ever parks a thread past its deadline.
    ///
    /// # Errors
    /// The `fcntl` error from the OS.
    pub fn set_nonblocking(&mut self) -> io::Result<()> {
        self.inner.set_nonblocking(true)
    }
}

impl Read for Stream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        self.inner.read(buf)
    }
}

impl Write for Stream {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        self.inner.write(buf)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

impl Drop for Listener {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.path);
    }
}
