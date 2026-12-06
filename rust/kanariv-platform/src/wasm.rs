//! Unsupported/stub IPC listener and file lock for WebAssembly targets.

use std::io::{self, Read, Write};
use std::path::Path;
use std::time::Duration;

use crate::Endpoint;

/// Stub IPC listener (OS sockets/pipes are unavailable on WebAssembly).
pub struct Listener {
    path: String,
}

/// Stub IPC stream (OS sockets/pipes are unavailable on WebAssembly).
pub struct Stream;

/// Stub daemon lock file for WebAssembly.
pub struct FileLock;

fn unsupported() -> io::Error {
    io::Error::new(
        io::ErrorKind::Unsupported,
        "IPC sockets/pipes are not supported on WebAssembly",
    )
}

impl Listener {
    /// Always returns `io::ErrorKind::Unsupported` on WebAssembly.
    ///
    /// # Errors
    /// Always returns `Unsupported`.
    pub fn bind(_endpoint: &Endpoint) -> io::Result<Self> {
        Err(unsupported())
    }

    /// Returns the endpoint path.
    #[must_use]
    pub fn path(&self) -> &str {
        &self.path
    }

    /// Always returns `io::ErrorKind::Unsupported` on WebAssembly.
    ///
    /// # Errors
    /// Always returns `Unsupported`.
    pub fn accept(&self) -> io::Result<Stream> {
        Err(unsupported())
    }

    /// No-op on WebAssembly.
    pub fn close(&self) {}
}

impl Stream {
    /// Always returns `io::ErrorKind::Unsupported` on WebAssembly.
    ///
    /// # Errors
    /// Always returns `Unsupported`.
    pub fn connect(_endpoint: &Endpoint, _budget: Duration) -> io::Result<Self> {
        Err(unsupported())
    }

    /// Always returns `io::ErrorKind::Unsupported` on WebAssembly.
    ///
    /// # Errors
    /// Always returns `Unsupported`.
    pub fn set_nonblocking(&mut self) -> io::Result<()> {
        Err(unsupported())
    }
}

impl Read for Stream {
    fn read(&mut self, _buf: &mut [u8]) -> io::Result<usize> {
        Err(unsupported())
    }
}

impl Write for Stream {
    fn write(&mut self, _buf: &[u8]) -> io::Result<usize> {
        Err(unsupported())
    }

    fn flush(&mut self) -> io::Result<()> {
        Err(unsupported())
    }
}

impl FileLock {
    /// Acquires a no-op lock handle on WebAssembly.
    ///
    /// # Errors
    /// Never fails on WebAssembly.
    pub fn acquire(_path: &Path) -> io::Result<Self> {
        Ok(Self)
    }
}

/// Returns `false` on WebAssembly (no OS process table).
#[must_use]
pub fn pid_alive(_pid: u32) -> bool {
    false
}

/// Process spawning is unsupported on WebAssembly.
///
/// # Errors
/// Always returns `Unsupported`.
pub fn spawn_detached(_exe: &Path, _args: &[&str]) -> io::Result<()> {
    Err(unsupported())
}
