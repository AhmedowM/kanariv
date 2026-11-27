//! Which transport the daemon reports: its own mirror, or the C++ engine.
//!
//! With `feature = "core"` the daemon attaches `kanariv-core-bridge`, so the
//! engine — not the `Playback` mirror — decides state, position, duration, track
//! and volume. That is §15.1's rule that the Rust layers never implement playback,
//! and it is what the `CoreMode::Off` default exists to leave untouched: the
//! crate's tests and the `kanariv_rs_check` gate run against a Debug C++ tree the
//! bridge cannot link, so they keep the mirror's answers.
//!
//! The mirror stays the owner of what the daemon drives itself — the queue cursor,
//! the shuffle permutation, repeat and the persisted path — and the engine refreshes
//! the rest before any reply reads them. This module is the only place in the crate
//! that names a bridge type.

use kanariv_ipc::{model::PlaybackState, WireError};

use crate::Options;

/// What the engine reports that the mirror cannot compute for itself.
pub(crate) struct Snapshot {
    pub state: PlaybackState,
    /// Seconds into the track.
    pub position: f64,
    pub duration: f64,
    pub volume: f32,
    pub track_id: i64,
}

/// One transport call's shape: the engine's verdict, or `None` for no engine.
pub(crate) type Call = std::result::Result<(), WireError>;

/// The attached core, or the reason there is not one.
pub(crate) struct Core {
    #[cfg(feature = "core")]
    inner: std::sync::Mutex<Holder>,
}

#[cfg(feature = "core")]
enum Holder {
    /// `CoreMode::Off`: the transport commands answer as they did before the bridge.
    Absent,
    Live(kanariv_core_bridge::CoreHost),
    /// The attach failed. Every transport call reports that, because a daemon that
    /// pretends to have an engine is worse than one that says it does not.
    Failed(WireError),
}

#[cfg(feature = "core")]
impl Core {
    pub(crate) fn start(options: &Options) -> Self {
        if matches!(options.core, crate::CoreMode::Off) {
            return Self::holding(Holder::Absent);
        }
        let mut host = kanariv_core_bridge::CoreHost::create();
        let path = options.db_path.to_string_lossy();
        let simulated = matches!(options.core, crate::CoreMode::Simulated);
        let holder = match host.attach(&path, simulated) {
            Ok(()) => Holder::Live(host),
            Err(error) => Holder::Failed(wire(error)),
        };
        Self::holding(holder)
    }

    /// True when the engine owns the playback state, which is also the case in which
    /// it persists the engine-state sidecar itself.
    pub(crate) fn owns_state(&self) -> bool {
        matches!(&*self.lock(), Holder::Live(_))
    }

    pub(crate) fn snapshot(&self) -> Option<Snapshot> {
        let guard = self.lock();
        let Holder::Live(host) = &*guard else {
            return None;
        };
        let status = host.status().ok()?;
        Some(Snapshot {
            state: state(status.state),
            position: status.position_ms as f64 / 1000.0,
            duration: status.duration_ms as f64 / 1000.0,
            volume: status.volume,
            track_id: status.track_id,
        })
    }

    /// `handle(Play)` on the engine, whose active queue is the one the daemon last
    /// switched to.
    pub(crate) fn play(&self, queue_id: i64) -> Option<Call> {
        self.transport(|host| host.play(queue_id))
    }

    /// `handle(BookmarkGoto)`'s first half; the seek is the daemon's next call.
    pub(crate) fn play_track(&self, track_id: i64) -> Option<Call> {
        self.transport(move |host| host.play_track(track_id))
    }

    pub(crate) fn pause(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::pause)
    }

    pub(crate) fn resume(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::resume)
    }

    pub(crate) fn stop(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::stop)
    }

    pub(crate) fn next(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::next_track)
    }

    pub(crate) fn prev(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::prev_track)
    }

    pub(crate) fn seek(&self, seconds: f64) -> Option<Call> {
        self.transport(move |host| host.seek(seconds))
    }

    pub(crate) fn set_volume(&self, gain: f32) -> Option<Call> {
        self.transport(move |host| host.set_volume(gain))
    }

    /// `Engine::shutdown` through the facade: freeze the clock, persist the engine
    /// record, stop the decoder. `run`'s teardown calls it so that write lands before the
    /// daemon reports itself gone; dropping the handle runs it too, but on a join the
    /// caller cannot order against it.
    pub(crate) fn shutdown(&self) {
        let mut guard = self.lock_mut();
        if let Holder::Live(host) = &mut *guard {
            host.shutdown();
        }
    }

    /// Runs one transport call. `None` means there is no core, which is the
    /// `Unsupported` answer the unported commands give; `Some(Err)` is the engine's own
    /// refusal.
    fn transport<F>(&self, call: F) -> Option<Call>
    where
        F: FnOnce(&mut kanariv_core_bridge::CoreHost) -> kanariv_core_bridge::Verdict,
    {
        let mut guard = self.lock_mut();
        match &mut *guard {
            Holder::Absent => None,
            Holder::Failed(error) => Some(Err(same(error))),
            Holder::Live(host) => Some(call(host).map_err(wire)),
        }
    }

    /// True when there is no engine at all, as opposed to one that failed to attach.
    /// A command that needs storage answers `Unsupported` before touching the
    /// database in that case, which is what the daemon did before the bridge existed.
    pub(crate) fn absent(&self) -> bool {
        matches!(&*self.lock(), Holder::Absent)
    }

    fn holding(inner: Holder) -> Self {
        Self {
            inner: std::sync::Mutex::new(inner),
        }
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, Holder> {
        self.inner
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    fn lock_mut(&self) -> std::sync::MutexGuard<'_, Holder> {
        self.inner
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }
}

/// The same API with the bridge left out. `&self` stays on every stub so a call site
/// reads identically in both builds, which is the point of the feature.
#[cfg(not(feature = "core"))]
#[allow(clippy::unused_self)]
impl Core {
    pub(crate) fn start(_options: &Options) -> Self {
        Self {}
    }

    pub(crate) fn owns_state(&self) -> bool {
        false
    }

    pub(crate) fn absent(&self) -> bool {
        true
    }

    pub(crate) fn snapshot(&self) -> Option<Snapshot> {
        None
    }

    pub(crate) fn play(&self, _queue_id: i64) -> Option<Call> {
        None
    }

    pub(crate) fn play_track(&self, _track_id: i64) -> Option<Call> {
        None
    }

    pub(crate) fn pause(&self) -> Option<Call> {
        None
    }

    pub(crate) fn resume(&self) -> Option<Call> {
        None
    }

    pub(crate) fn stop(&self) -> Option<Call> {
        None
    }

    pub(crate) fn next(&self) -> Option<Call> {
        None
    }

    pub(crate) fn prev(&self) -> Option<Call> {
        None
    }

    pub(crate) fn seek(&self, _seconds: f64) -> Option<Call> {
        None
    }

    pub(crate) fn set_volume(&self, _gain: f32) -> Option<Call> {
        None
    }

    pub(crate) fn shutdown(&self) {}
}

impl std::fmt::Debug for Core {
    /// The engine handle is opaque, so the useful part of a debug line is whether one
    /// is attached.
    #[cfg(feature = "core")]
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let kind = match &*self.lock() {
            Holder::Absent => "off",
            Holder::Live(_) => "attached",
            Holder::Failed(_) => "attach failed",
        };
        write!(f, "Core({kind})")
    }

    #[cfg(not(feature = "core"))]
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("Core(unbuilt)")
    }
}

#[cfg(feature = "core")]
fn state(value: kanariv_core_bridge::PlaybackState) -> PlaybackState {
    match value {
        kanariv_core_bridge::PlaybackState::Ready => PlaybackState::Ready,
        kanariv_core_bridge::PlaybackState::Playing => PlaybackState::Playing,
        kanariv_core_bridge::PlaybackState::Paused => PlaybackState::Paused,
        kanariv_core_bridge::PlaybackState::Failed => PlaybackState::Error,
        kanariv_core_bridge::PlaybackState::Stopped => PlaybackState::Stopped,
    }
}

/// The bridge's codes are the wire's numbers, so this is a renaming, not a
/// translation.
#[cfg(feature = "core")]
fn wire(error: kanariv_core_bridge::BridgeError) -> WireError {
    use kanariv_core_bridge::Code;
    use kanariv_ipc::StatusCode;

    let code = match error.code {
        Code::InvalidArg => StatusCode::InvalidArg,
        Code::NotFound => StatusCode::NotFound,
        Code::Unsupported => StatusCode::Unsupported,
        Code::Io => StatusCode::Io,
        Code::Device => StatusCode::Device,
        Code::State => StatusCode::State,
        Code::NoMem => StatusCode::NoMem,
        Code::AlreadyExists => StatusCode::AlreadyExists,
        Code::Busy => StatusCode::Busy,
        Code::Corrupt => StatusCode::Corrupt,
        Code::NoSpace => StatusCode::NoSpace,
        Code::Timeout => StatusCode::Timeout,
        // Anything outside the shared numbering is a core bug, which is what the
        // wire's `Internal` means.
        Code::Internal | Code::Other(_) => StatusCode::Internal,
    };
    WireError::new(code, error.message)
}

#[cfg(feature = "core")]
fn same(error: &WireError) -> WireError {
    WireError::new(error.code, error.message.clone())
}
