//! Windows named-pipe listener.
//!
//! Mirrors the `#ifdef _WIN32` branches of `IpcServer::Impl::start`, its accept
//! loop and `IpcServer::shutdown`: duplex byte pipe, unlimited instances, 16 KiB
//! buffers, and an owner-only DACL so another local user cannot reach the
//! daemon's shutdown and queue control. Each accepted client consumes a pipe
//! instance, so the replacement instance is created after the connected handle
//! is taken and before the caller spawns its thread; if that create fails, the
//! loop re-creates rather than staying deaf (the C++ calls this D-10).

use std::fs::OpenOptions;
use std::io::{self, Read, Write};
use std::os::windows::io::{AsRawHandle, FromRawHandle};
use std::sync::atomic::{AtomicBool, AtomicIsize, Ordering};
use std::sync::Arc;
use std::time::Duration;

use crate::Endpoint;

use windows_sys::Win32::Foundation::{
    CloseHandle, GetLastError, LocalFree, ERROR_BROKEN_PIPE, ERROR_IO_PENDING, ERROR_PIPE_BUSY,
    ERROR_PIPE_CONNECTED, ERROR_PIPE_NOT_CONNECTED, GENERIC_READ, GENERIC_WRITE, HANDLE,
    INVALID_HANDLE_VALUE, WAIT_OBJECT_0, WAIT_TIMEOUT,
};
use windows_sys::Win32::Security::Authorization::ConvertStringSecurityDescriptorToSecurityDescriptorW;
use windows_sys::Win32::Security::{PSECURITY_DESCRIPTOR, SECURITY_ATTRIBUTES};
use windows_sys::Win32::Storage::FileSystem::{
    CreateFileW, ReadFile, WriteFile, FILE_ATTRIBUTE_NORMAL, FILE_FLAG_OVERLAPPED, OPEN_ALWAYS,
    OPEN_EXISTING, PIPE_ACCESS_DUPLEX, SYNCHRONIZE,
};
use windows_sys::Win32::System::Pipes::{
    ConnectNamedPipe, CreateNamedPipeW, DisconnectNamedPipe, PeekNamedPipe,
    SetNamedPipeHandleState, NAMED_PIPE_MODE, PIPE_NOWAIT, PIPE_READMODE_BYTE, PIPE_TYPE_BYTE,
    PIPE_UNLIMITED_INSTANCES, PIPE_WAIT,
};
use windows_sys::Win32::System::Threading::{
    CreateEventW, CreateProcessW, OpenProcess, ResetEvent, WaitForSingleObject, DETACHED_PROCESS,
    PROCESS_INFORMATION, STARTUPINFOW,
};
use windows_sys::Win32::System::IO::{CancelIoEx, GetOverlappedResult, OVERLAPPED};

/// `pipeSddl`: owner, built-in administrators and system get `GENERIC_ALL`; the
/// implicit terminator denies everyone else.
const PIPE_SDDL: &str = "D:(A;;GA;;;OW)(A;;GA;;;BA)(A;;GA;;;SY)";
/// `sddlRevision1`
const SDDL_REVISION_1: u32 = 1;
/// The C++ passes 16384 for both pipe buffers and 0 for the default time-out.
const BUFFER_SIZE: u32 = 16384;
/// Win32 `ERROR_NO_DATA` ("The pipe is being closed"): a client connected and
/// vanished before `ConnectNamedPipe`.
const ERROR_NO_DATA_CODE: u32 = 232;
/// The accept loop's retry pause for an unexpected `ConnectNamedPipe` failure.
const LISTEN_RETRY: Duration = Duration::from_millis(50);
/// `shutdown`'s wake budget: up to 40 attempts of 5 ms each.
const WAKE_ATTEMPTS: usize = 40;
const WAKE_PAUSE: Duration = Duration::from_millis(5);

/// A security descriptor on the local heap, freed on drop.
///
/// `Send`/`Sync` are asserted rather than derived: a descriptor built by
/// `ConvertStringSecurityDescriptorToSecurityDescriptorW` is read-only from then
/// on, and `CreateNamedPipeW` only reads it. Windows documents sharing a
/// security descriptor this way; nothing here mutates it after construction.
struct PipeSecurity {
    descriptor: Option<PSECURITY_DESCRIPTOR>,
}

unsafe impl Send for PipeSecurity {}
unsafe impl Sync for PipeSecurity {}

impl PipeSecurity {
    /// Converts the SDDL once for the listener's lifetime. A failure yields
    /// `None`, so the pipe is created with default attributes: like the C++, an
    /// available daemon beats a secure-but-unstarted one, and it is documented.
    fn new() -> Self {
        let sddl = wide(PIPE_SDDL);
        let mut descriptor: PSECURITY_DESCRIPTOR = std::ptr::null_mut();
        let ok = unsafe {
            ConvertStringSecurityDescriptorToSecurityDescriptorW(
                sddl.as_ptr(),
                SDDL_REVISION_1,
                &raw mut descriptor,
                std::ptr::null_mut(),
            )
        };
        if ok == 0 || descriptor.is_null() {
            return Self { descriptor: None };
        }
        Self {
            descriptor: Some(descriptor),
        }
    }

    /// `PipeDacl::attributes`: the `SECURITY_ATTRIBUTES` a create call wants. A
    /// null descriptor inside the struct is what asks for the default DACL.
    fn attributes(&self) -> SECURITY_ATTRIBUTES {
        SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: self.descriptor.unwrap_or(std::ptr::null_mut()),
            bInheritHandle: 0,
        }
    }
}

impl Drop for PipeSecurity {
    fn drop(&mut self) {
        if let Some(descriptor) = self.descriptor {
            unsafe {
                LocalFree(descriptor);
            }
        }
    }
}

/// A listening named pipe.
pub struct Listener {
    path: String,
    /// The current listening instance, `-1` when none is live. Same encoding as
    /// the C++ `pipeHandle_`: the slot is exchanged, so exactly one thread ever
    /// closes a given handle.
    handle: AtomicIsize,
    closed: AtomicBool,
    security: Arc<PipeSecurity>,
}

/// One accepted client connection. The pipe handle is owned by the inner `File`,
/// so closing the stream is what disconnects the client.
pub struct Stream {
    file: std::fs::File,
    /// Set once the instance is in `PIPE_NOWAIT` mode, where a read has to be
    /// peeked before it is issued.
    polled: bool,
    /// Manual-reset event handle for `FILE_FLAG_OVERLAPPED` client pipes (`0` if synchronous).
    io_event: isize,
}

impl Drop for Stream {
    fn drop(&mut self) {
        if self.io_event != 0 {
            unsafe {
                CloseHandle(self.io_event as HANDLE);
            }
        }
    }
}

impl Listener {
    /// Creates the first pipe instance.
    ///
    /// # Errors
    /// `InvalidData` if the endpoint string is not valid UTF-16-encodable (it
    /// always is) or, more likely, the OS error from `CreateNamedPipeW`: an
    /// already-listening daemon owns the name, or the SDDL fallback was refused.
    pub fn bind(endpoint: &Endpoint) -> io::Result<Self> {
        let security = Arc::new(PipeSecurity::new());
        let handle = create_instance(endpoint.path(), &security)?;
        Ok(Self {
            path: endpoint.path().to_string(),
            handle: AtomicIsize::new(handle as isize),
            closed: AtomicBool::new(false),
            security,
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
    /// `Interrupted` when the listener has been closed. A defective pipe
    /// instance is recycled internally instead of surfacing.
    pub fn accept(&self) -> io::Result<Stream> {
        loop {
            if self.closed.load(Ordering::Acquire) {
                return Err(crate::interrupted_error());
            }
            let listening = self.handle.load(Ordering::Acquire);
            if listening == -1 {
                // Deaf listener: re-create and keep going instead of staying
                // unavailable with no listener.
                if let Ok(handle) = create_instance(&self.path, &self.security) {
                    self.install_handle(handle);
                } else {
                    std::thread::sleep(LISTEN_RETRY);
                }
                continue;
            }
            let connected = unsafe { ConnectNamedPipe(listening as HANDLE, std::ptr::null_mut()) };
            // In blocking mode the call fails with ERROR_PIPE_CONNECTED when the
            // client arrived between the handle swap and the call. That is a
            // connection, not an error.
            if connected == 0 {
                let err = unsafe { GetLastError() };
                match err {
                    ERROR_PIPE_CONNECTED => {}
                    // Broken or absent peers: drop the instance cleanly and
                    // listen again on a fresh one. `ERROR_NO_DATA` is the case
                    // the C++ calls D-10: a client connected and vanished
                    // before this call, so the instance reads as "being closed"
                    // for as long as it is retried -- a live but deaf daemon.
                    ERROR_BROKEN_PIPE
                    | ERROR_PIPE_NOT_CONNECTED
                    | ERROR_PIPE_BUSY
                    | ERROR_NO_DATA_CODE => {
                        if self.closed.load(Ordering::Acquire) {
                            return Err(crate::interrupted_error());
                        }
                        self.recycle(listening);
                        continue;
                    }
                    other => {
                        if self.closed.load(Ordering::Acquire) {
                            return Err(crate::interrupted_error());
                        }
                        std::thread::sleep(LISTEN_RETRY);
                        let _ = other;
                        continue;
                    }
                }
            }
            // Atomically claim the connected instance out of the slot so neither
            // a concurrent `accept` nor `close` can double-own or close a handle
            // the new stream owns, then queue the replacement instance.
            if self
                .handle
                .compare_exchange(listening, -1, Ordering::AcqRel, Ordering::Acquire)
                .is_err()
            {
                continue;
            }
            let stream = Stream {
                // SAFETY: this handle came from `create_instance` and was owned
                // only by the listener; the CAS above uniquely transferred ownership.
                file: unsafe { std::fs::File::from_raw_handle(listening as *mut _) },
                polled: false,
                io_event: 0,
            };
            if let Ok(handle) = create_instance(&self.path, &self.security) {
                self.install_handle(handle);
            }
            // A connection that arrived because of `close` is the wake probe,
            // not a client: drop it and report the interruption, as the C++
            // accept loop does when it wakes on a stop request.
            if self.closed.load(Ordering::Acquire) {
                drop(stream);
                return Err(crate::interrupted_error());
            }
            return Ok(stream);
        }
    }

    /// Makes a blocked `accept` return. `ConnectNamedPipe` has no cancel, so the
    /// waiting thread is woken by connecting to the pipe ourselves, exactly as
    /// `IpcServer::shutdown` does: that is the race that used to hang shutdown.
    pub fn close(&self) {
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        for _ in 0..WAKE_ATTEMPTS {
            match OpenOptions::new().read(true).write(true).open(&self.path) {
                // The accept loop sees the connection, reads the wake attempt as
                // a client, and then observes the flag. Either way it unblocks.
                Ok(_wake) => break,
                Err(_) => std::thread::sleep(WAKE_PAUSE),
            }
        }
    }

    fn install_handle(&self, handle: HANDLE) {
        if self.closed.load(Ordering::Acquire)
            || self
                .handle
                .compare_exchange(-1, handle as isize, Ordering::AcqRel, Ordering::Acquire)
                .is_err()
        {
            // SAFETY: `handle` came from `create_instance` and was never exposed.
            unsafe { CloseHandle(handle) };
        }
    }

    /// Closes a defective instance and, if the listener is still open, replaces
    /// it. The exchange guarantees only one thread closes the handle.
    fn recycle(&self, stale: isize) {
        if self
            .handle
            .compare_exchange(stale, -1, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return;
        }
        unsafe {
            DisconnectNamedPipe(stale as HANDLE);
            CloseHandle(stale as HANDLE);
        }
        if !self.closed.load(Ordering::Acquire) {
            if let Ok(handle) = create_instance(&self.path, &self.security) {
                self.install_handle(handle);
            }
        }
    }
}

/// Wait step while `ERROR_PIPE_BUSY` drains during client connect.
const CONNECT_BUSY_SLICE: Duration = Duration::from_millis(50);
const ERROR_PIPE_BUSY_I32: i32 = ERROR_PIPE_BUSY as i32;

impl Stream {
    /// Connects a client stream to `endpoint`, retrying `ERROR_PIPE_BUSY` until `budget`.
    ///
    /// # Errors
    /// Propagates the OS open error once `budget` elapses or a non-busy error occurs.
    pub fn connect(endpoint: &Endpoint, budget: Duration) -> io::Result<Self> {
        let name = wide(endpoint.path());
        let deadline = std::time::Instant::now() + budget;
        loop {
            let handle = unsafe {
                CreateFileW(
                    name.as_ptr(),
                    GENERIC_READ | GENERIC_WRITE,
                    0,
                    std::ptr::null(),
                    OPEN_EXISTING,
                    FILE_FLAG_OVERLAPPED,
                    std::ptr::null_mut(),
                )
            };
            if handle != INVALID_HANDLE_VALUE {
                let evt = unsafe { CreateEventW(std::ptr::null(), 1, 0, std::ptr::null()) };
                if evt.is_null() {
                    let err = io::Error::last_os_error();
                    unsafe {
                        CloseHandle(handle);
                    }
                    return Err(err);
                }
                let file = unsafe { std::fs::File::from_raw_handle(handle.cast()) };
                return Ok(Self {
                    file,
                    polled: false,
                    io_event: evt as isize,
                });
            }
            let err = io::Error::last_os_error();
            if err.raw_os_error() == Some(ERROR_PIPE_BUSY_I32) {
                if std::time::Instant::now() >= deadline {
                    return Err(err);
                }
                std::thread::sleep(CONNECT_BUSY_SLICE);
            } else {
                return Err(err);
            }
        }
    }

    /// Mirrors `detail::setNonBlocking`: byte read mode plus `PIPE_NOWAIT`, so a
    /// stalled peer can never park a connection thread. Overlapped client pipes
    /// already support bounded non-polling waits and stay in `PIPE_WAIT` mode.
    ///
    /// # Errors
    /// The `SetNamedPipeHandleState` error from the OS.
    pub fn set_nonblocking(&mut self) -> io::Result<()> {
        if self.io_event != 0 {
            self.polled = true;
            return Ok(());
        }
        let mode: NAMED_PIPE_MODE = PIPE_READMODE_BYTE | PIPE_NOWAIT;
        // SAFETY: the handle is the connected pipe instance this `Stream` owns
        // and stays alive for the call; `mode` outlives the call and the two
        // null arguments are documented as "leave alone".
        let ok = unsafe {
            SetNamedPipeHandleState(
                self.file.as_raw_handle() as HANDLE,
                &raw const mode,
                std::ptr::null(),
                std::ptr::null(),
            )
        };
        if ok == 0 {
            return Err(io::Error::last_os_error());
        }
        self.polled = true;
        Ok(())
    }

    /// Whether a read would transfer at least one byte.
    ///
    /// `PeekNamedPipe` succeeds with nothing available on an empty-but-open pipe
    /// and fails once the peer is gone, which is the distinction a NOWAIT
    /// `ReadFile` cannot make: it answers both with a zero-length success.
    fn poll_readable(&self) -> io::Result<bool> {
        let mut available = 0u32;
        // SAFETY: the handle is this `Stream`'s connected pipe, and the three
        // null outputs are documented as "not requested".
        let ok = unsafe {
            PeekNamedPipe(
                self.file.as_raw_handle() as HANDLE,
                std::ptr::null_mut(),
                0,
                std::ptr::null_mut(),
                &raw mut available,
                std::ptr::null_mut(),
            )
        };
        if ok == 0 {
            return Err(io::Error::new(io::ErrorKind::UnexpectedEof, "peer closed"));
        }
        Ok(available > 0)
    }
}

impl Stream {
    fn overlapped_io(&self, is_read: bool, buf: &mut [u8]) -> io::Result<usize> {
        let evt = self.io_event as HANDLE;
        let handle = self.file.as_raw_handle() as HANDLE;
        unsafe {
            ResetEvent(evt);
        }
        let mut ov: OVERLAPPED = unsafe { std::mem::zeroed() };
        ov.hEvent = evt;
        let mut transferred = 0u32;
        let ok = unsafe {
            if is_read {
                ReadFile(
                    handle,
                    buf.as_mut_ptr(),
                    buf.len() as u32,
                    &raw mut transferred,
                    &raw mut ov,
                )
            } else {
                WriteFile(
                    handle,
                    buf.as_ptr(),
                    buf.len() as u32,
                    &raw mut transferred,
                    &raw mut ov,
                )
            }
        };
        if ok != 0 {
            return Ok(transferred as usize);
        }
        let err = unsafe { GetLastError() };
        if err != ERROR_IO_PENDING {
            return Err(io::Error::from_raw_os_error(err as i32));
        }
        // Blocking callers (`polled == false`, e.g. `std::io::Read::read_exact`)
        // cannot handle `WouldBlock`, so wait until I/O completes or fails;
        // `set_nonblocking` callers (`polled == true`) use 50ms slices so
        // `Deadline` cancellation can run.
        let slice_ms = if self.polled { 50 } else { u32::MAX };
        let wait = unsafe { WaitForSingleObject(evt, slice_ms) };
        if wait == WAIT_OBJECT_0 {
            let gok = unsafe { GetOverlappedResult(handle, &raw mut ov, &raw mut transferred, 0) };
            if gok == 0 {
                return Err(io::Error::last_os_error());
            }
            return Ok(transferred as usize);
        }
        unsafe {
            CancelIoEx(handle, &raw const ov);
            let mut ignored = 0u32;
            let _ = GetOverlappedResult(handle, &raw mut ov, &raw mut ignored, 1);
        }
        if wait == WAIT_TIMEOUT {
            return Err(io::ErrorKind::WouldBlock.into());
        }
        Err(io::Error::last_os_error())
    }
}

impl Read for Stream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.io_event != 0 {
            return self.overlapped_io(true, buf);
        }
        if self.polled && !self.poll_readable()? {
            return Err(io::ErrorKind::WouldBlock.into());
        }
        self.file.read(buf).map_err(|err| {
            if self.polled && err.raw_os_error() == Some(232) {
                io::ErrorKind::WouldBlock.into()
            } else {
                err
            }
        })
    }
}

impl Write for Stream {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if self.io_event != 0 {
            let slice =
                unsafe { std::slice::from_raw_parts_mut(buf.as_ptr().cast_mut(), buf.len()) };
            return self.overlapped_io(false, slice);
        }
        self.file.write(buf).map_err(|err| {
            if self.polled && err.raw_os_error() == Some(232) {
                io::ErrorKind::WouldBlock.into()
            } else {
                err
            }
        })
    }

    fn flush(&mut self) -> io::Result<()> {
        self.file.flush()
    }
}

impl Drop for Listener {
    fn drop(&mut self) {
        let handle = self.handle.swap(-1, Ordering::AcqRel);
        if handle != -1 && handle != 0 {
            unsafe {
                CloseHandle(handle as HANDLE);
            }
        }
    }
}

/// `CreateNamedPipeW` with the daemon's fixed arguments.
fn create_instance(path: &str, security: &PipeSecurity) -> io::Result<HANDLE> {
    let name = wide(path);
    let mut attributes = security.attributes();
    let handle = unsafe {
        CreateNamedPipeW(
            name.as_ptr(),
            PIPE_ACCESS_DUPLEX,
            PIPE_TYPE_BYTE | PIPE_WAIT,
            PIPE_UNLIMITED_INSTANCES,
            BUFFER_SIZE,
            BUFFER_SIZE,
            0,
            std::ptr::addr_of_mut!(attributes),
        )
    };
    if handle == INVALID_HANDLE_VALUE {
        return Err(io::Error::from_raw_os_error(
            unsafe { GetLastError() } as i32
        ));
    }
    Ok(handle)
}

/// UTF-16 with a trailing NUL, the spelling the Win32 pipe APIs want. Pipe names
/// here are ASCII, so this matches the C++ byte-for-byte widening.
fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain(std::iter::once(0)).collect()
}

/// The daemon's single-instance lock: a file opened with no sharing at all, which
/// is what `IpcServer` achieves with its Win32 handle.
///
/// The name is not the lock -- a second daemon fails to open it while the handle
/// is alive -- and the C++ observes that removing the file while holding it leaves
/// an empty name behind, which is harmless and mirrored by the daemon's teardown.
pub struct FileLock {
    handle: isize,
}

impl FileLock {
    /// Takes the exclusive lock.
    ///
    /// # Errors
    /// The OS error when another process holds the file; `std` cannot express
    /// "no sharing" on `File`, hence the direct call.
    pub fn acquire(path: &std::path::Path) -> io::Result<Self> {
        use std::os::windows::ffi::OsStrExt;

        let wide: Vec<u16> = path
            .as_os_str()
            .encode_wide()
            .chain(std::iter::once(0))
            .collect();
        // SAFETY: `wide` outlives the call and is a valid null-UTF-16 path; the
        // null security attributes mean "default", and share mode 0 is the whole
        // point of the call.
        let handle = unsafe {
            CreateFileW(
                wide.as_ptr(),
                GENERIC_READ | GENERIC_WRITE,
                0,
                std::ptr::null(),
                OPEN_ALWAYS,
                FILE_ATTRIBUTE_NORMAL,
                std::ptr::null_mut(),
            )
        };
        if handle == INVALID_HANDLE_VALUE {
            return Err(io::Error::last_os_error());
        }
        Ok(Self {
            handle: handle as isize,
        })
    }
}

impl Drop for FileLock {
    fn drop(&mut self) {
        // SAFETY: the handle came from `CreateFileW` above and is closed once, by
        // the `Drop` that owns it.
        unsafe { CloseHandle(self.handle as HANDLE) };
    }
}

/// `checkPidAlive`: a process the daemon cannot open, or one whose handle is
/// already signalled, counts as gone -- the C++ treats an unopenable pid as stale
/// and removes the pid file.
#[must_use]
pub fn pid_alive(pid: u32) -> bool {
    // SAFETY: `OpenProcess` takes only a pid, and the handle is closed on every
    // return path below.
    unsafe {
        let handle = OpenProcess(SYNCHRONIZE, 0, pid);
        if handle.is_null() {
            return false;
        }
        let state = WaitForSingleObject(handle, 0);
        CloseHandle(handle);
        state == WAIT_TIMEOUT
    }
}

/// Spawns a detached child process without inheriting parent stdio/pipe handles.
///
/// Mirrors `App::Impl::spawnDaemon` (`bInheritHandles = FALSE`, `DETACHED_PROCESS`).
///
/// # Errors
/// Returns an OS error if `CreateProcessW` fails.
pub fn spawn_detached(exe: &std::path::Path, args: &[&str]) -> io::Result<()> {
    let quote = |s: &str| -> String {
        if s.contains(' ') || s.contains('\t') || s.is_empty() {
            format!("\"{s}\"")
        } else {
            s.to_string()
        }
    };
    let mut cmdline = quote(&exe.to_string_lossy());
    for arg in args {
        cmdline.push(' ');
        cmdline.push_str(&quote(arg));
    }
    let mut wcmd = wide(&cmdline);
    let mut si: STARTUPINFOW = unsafe { std::mem::zeroed() };
    si.cb = std::mem::size_of::<STARTUPINFOW>() as u32;
    let mut pi: PROCESS_INFORMATION = unsafe { std::mem::zeroed() };
    // SAFETY: `wcmd` is NUL-terminated mutable UTF-16; `si` and `pi` are valid stack structs.
    let ok = unsafe {
        CreateProcessW(
            std::ptr::null(),
            wcmd.as_mut_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            0,
            DETACHED_PROCESS,
            std::ptr::null(),
            std::ptr::null(),
            &raw const si,
            &raw mut pi,
        )
    };
    if ok == 0 {
        return Err(io::Error::last_os_error());
    }
    unsafe {
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_owner_only_sddl_converts() {
        // A None here means every pipe silently falls back to default
        // attributes, which is the availability-over-security path the C++
        // documents. Fail loudly instead.
        assert!(PipeSecurity::new().descriptor.is_some());
    }
}
