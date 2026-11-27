//! Safe Rust surface over the C++ audio core (plan §15.1, Phase C8 spike).
//!
//! The C++ core keeps its realtime audio thread; this crate is the control
//! plane the Rust daemon drives it from. Three rules from §15.1 shape the API:
//!
//! * Every call is a control-plane call. The host refuses entries that
//!   originate on a thread it has marked realtime, so a future Rust callback
//!   registered on the audio thread fails loudly instead of corrupting output.
//! * No C++ exception crosses into Rust. Each fallible call returns a code that
//!   carries the wire [`Code`], because cxx's `Exception` only carries text.
//! * The host is thread-bound: `UniquePtr` is `Send` only for `Send` types and
//!   the opaque C++ type is not, which matches the design — the daemon's single
//!   control thread owns it.
//!
//! ## Spike status
//!
//! Milestones 1 and 2 are here: the toolchain handshake (cxx codegen, clang++
//! against the MSVC ABI, rustc linking the C++ objects) and a call into
//! `utils_static.lib`. Milestone 3 replaces the stubbed [`CoreHost::play`] and
//! the synthetic [`CoreHost::status`] with `kanariv::engine::Engine`.

mod bridge;

use std::fmt;

use bridge::ffi;
use cxx::UniquePtr;

/// Hashed identity of the calling thread, as the C++ core computes it.
#[must_use]
pub fn current_thread_id() -> u64 {
    ffi::thread_id()
}

/// Wire `kanariv::types::StatusCode` numbers the bridge can report.
///
/// The numbering is the C++ one, so a daemon handler can map these straight
/// onto `kanariv_ipc::StatusCode` without a translation table.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Code {
    /// Caller supplied something the core rejects (1).
    InvalidArg,
    /// The named entity does not exist (2).
    NotFound,
    /// The core cannot do this yet (3).
    Unsupported,
    /// A filesystem or device failure (4).
    Io,
    /// An audio device failure (5).
    Device,
    /// The core is in a state that forbids the call (6).
    State,
    /// Allocation failed (7).
    NoMem,
    /// An invariant inside the core broke (8).
    Internal,
    /// The entity already exists (9).
    AlreadyExists,
    /// A lock or queue is saturated (10).
    Busy,
    /// Stored data failed validation (11).
    Corrupt,
    /// No space left (12).
    NoSpace,
    /// A deadline expired (13).
    Timeout,
    /// A code newer than this crate.
    Other(i32),
}

impl Code {
    fn from_wire(value: i32) -> Self {
        match value {
            1 => Self::InvalidArg,
            2 => Self::NotFound,
            3 => Self::Unsupported,
            4 => Self::Io,
            5 => Self::Device,
            6 => Self::State,
            7 => Self::NoMem,
            8 => Self::Internal,
            9 => Self::AlreadyExists,
            10 => Self::Busy,
            11 => Self::Corrupt,
            12 => Self::NoSpace,
            13 => Self::Timeout,
            other => Self::Other(other),
        }
    }
}

/// A control call the core refused.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BridgeError {
    /// Machine-readable classification, shared with the wire.
    pub code: Code,
    /// Diagnostic text from the core; empty when it supplied none.
    pub message: String,
}

impl fmt::Display for BridgeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        if self.message.is_empty() {
            write!(f, "{:?}", self.code)
        } else {
            f.write_str(&self.message)
        }
    }
}

impl std::error::Error for BridgeError {}

/// Playback state of the core, mirroring `kanariv::types::PlaybackState`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PlaybackState {
    /// Nothing is loaded.
    Stopped,
    /// Loaded and ready.
    Ready,
    /// Output is running.
    Playing,
    /// Loaded, output idle.
    Paused,
    /// The core failed and needs a reopen.
    Failed,
}

impl PlaybackState {
    fn from_wire(value: i32) -> Self {
        match value {
            1 => Self::Ready,
            2 => Self::Playing,
            3 => Self::Paused,
            4 => Self::Failed,
            _ => Self::Stopped,
        }
    }
}

/// What the daemon reads out of the core on each poll.
#[derive(Debug, Clone, PartialEq)]
pub struct Status {
    /// Playback state.
    pub state: PlaybackState,
    /// Position within the current track.
    pub position_ms: u64,
    /// Length of the current track; 0 when unknown.
    pub duration_ms: u64,
    /// Master volume.
    pub volume: f32,
    /// Path of the current track, empty when stopped.
    pub track: String,
    /// Hashed id of the audio callback thread, 0 until the engine attaches.
    pub audio_thread_id: u64,
}

/// Handle on the C++ core, owned by the daemon's control thread.
///
/// Deliberately not `Debug`: the C++ type is opaque, so the only honest way to
/// describe it is [`CoreHost::status`].
pub struct CoreHost {
    inner: UniquePtr<ffi::CoreHost>,
}

impl CoreHost {
    /// Builds the host; the calling thread becomes the control thread.
    #[must_use]
    pub fn create() -> Self {
        Self {
            inner: ffi::create_host(),
        }
    }

    /// Polls the core.
    ///
    /// # Errors
    ///
    /// [`BridgeError`] with [`Code::State`] when the call comes from a thread
    /// the host has marked realtime.
    ///
    /// # Panics
    ///
    /// Only if the C++ factory handed back a null host, which
    /// `kanariv::core::create_host` never does.
    pub fn status(&self) -> Result<Status, BridgeError> {
        let host = self
            .inner
            .as_ref()
            .expect("create_host always returns a host");
        let raw = host.status();
        check(raw.code, &raw.message)?;
        Ok(Status {
            state: PlaybackState::from_wire(raw.state),
            position_ms: u64::try_from(raw.position_ms).unwrap_or(0),
            duration_ms: u64::try_from(raw.duration_ms).unwrap_or(0),
            volume: raw.volume,
            track: raw.track.clone(),
            audio_thread_id: raw.audio_thread_id,
        })
    }

    /// Queues a path for playback.
    ///
    /// # Errors
    ///
    /// Any code the core reports; while the engine is unattached this is
    /// always [`Code::Unsupported`].
    pub fn play(&mut self, path: &str) -> Result<(), BridgeError> {
        let outcome = self.inner.pin_mut().play(path);
        check(outcome.code, &outcome.message)
    }

    /// Names the calling thread through `kanariv::utils::setThreadName`.
    ///
    /// # Errors
    ///
    /// [`BridgeError`] when the platform refuses the name, or with
    /// [`Code::State`] when the call comes from a realtime thread.
    pub fn name_control_thread(&mut self, name: &str) -> Result<(), BridgeError> {
        let outcome = self.inner.pin_mut().name_control_thread(name);
        check(outcome.code, &outcome.message)
    }

    /// Marks the calling thread realtime.
    pub fn forbid_current_thread(&mut self) {
        self.inner.pin_mut().forbid_current_thread();
    }
}

fn check(code: i32, message: &str) -> Result<(), BridgeError> {
    if code == 0 {
        return Ok(());
    }
    Err(BridgeError {
        code: Code::from_wire(code),
        message: message.to_string(),
    })
}
