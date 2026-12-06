//! Unix domain socket listener.
//!
//! Mirrors the `#else` branch of `IpcServer::Impl::start`: create the parent
//! directory owner-only, unlink a stale socket, bind, and restrict the socket
//! file. The directory gate is the part Linux actually enforces.

use std::fs;
use std::io::{self, Read, Write};
use std::os::fd::AsRawFd;
use std::os::unix::fs::PermissionsExt;
use std::os::unix::net::{UnixListener, UnixStream};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

/// `IpcServer::shutdown`'s wake budget, mirrored so both platforms bound the
/// same way.
const WAKE_ATTEMPTS: usize = 40;
const WAKE_PAUSE: Duration = Duration::from_millis(5);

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
    /// Connects a client stream to `endpoint`.
    ///
    /// # Errors
    /// Propagates the Unix domain socket connect error.
    pub fn connect(endpoint: &Endpoint, _budget: Duration) -> io::Result<Self> {
        Ok(Self {
            inner: UnixStream::connect(endpoint.path())?,
        })
    }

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

/// The daemon's single-instance lock: `open` plus `flock(LOCK_EX | LOCK_NB)`.
///
/// Held for the process lifetime like `IpcServer`'s file descriptor, so a crashed
/// daemon releases it with the kernel instead of leaving a stale name that would
/// block the next start.
pub struct FileLock {
    file: fs::File,
}

impl FileLock {
    /// Takes the exclusive lock.
    ///
    /// # Errors
    /// `WouldBlock` when another daemon holds it, otherwise the OS error from
    /// `open`.
    pub fn acquire(path: &Path) -> io::Result<Self> {
        let file = fs::OpenOptions::new()
            .read(true)
            .write(true)
            .create(true)
            .truncate(false)
            .open(path)?;
        // SAFETY: the descriptor belongs to `file`, which outlives the call, and
        // the nonblocking flag means `flock` returns rather than parks.
        let rc = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) };
        if rc != 0 {
            return Err(io::Error::last_os_error());
        }
        Ok(Self { file })
    }
}

impl Drop for FileLock {
    fn drop(&mut self) {
        // Closing the descriptor releases the lock; the field exists only to keep
        // it open for the daemon's lifetime, which is why the C++ removes the name
        // before it lets the handle go.
        let _ = &self.file;
    }
}

/// `checkPidAlive`: signal 0 tests existence and permission without delivering.
#[must_use]
pub fn pid_alive(pid: u32) -> bool {
    if pid == 0 {
        return false;
    }
    let Ok(raw) = libc::pid_t::try_from(pid) else {
        return false;
    };
    // SAFETY: signal 0 sends nothing; `raw > 0` targets a single process.
    let rc = unsafe { libc::kill(raw, 0) };
    rc == 0 || io::Error::last_os_error().raw_os_error() == Some(libc::EPERM)
}

/// Spawns a detached child process in its own process group with null stdio.
///
/// # Errors
/// Returns an OS error if spawning fails.
pub fn spawn_detached(exe: &Path, args: &[&str]) -> io::Result<()> {
    use std::os::unix::process::CommandExt as _;
    use std::process::{Command, Stdio};
    Command::new(exe)
        .args(args)
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .process_group(0)
        .spawn()?;
    Ok(())
}
