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

use kanariv_ipc::{
    model::{PlaybackState, RepeatMode},
    WireError,
};

use crate::Options;

/// What the engine reports that the mirror cannot compute for itself.
pub(crate) struct Snapshot {
    pub state: PlaybackState,
    /// Seconds into the track.
    pub position: f64,
    pub duration: f64,
    pub volume: f32,
    pub track_id: i64,
    /// What the engine is reading and how it orders it. The queue commands drive these
    /// through the engine in core mode, so the mirror adopts rather than decides.
    pub queue_id: i64,
    pub shuffle: bool,
    pub repeat: RepeatMode,
}

/// One transport call's shape: the engine's verdict, or `None` for no engine.
pub(crate) type Call = std::result::Result<(), WireError>;

/// Loudness measurement of one decoded file, decoupled from bridge types.
pub(crate) struct LoudnessMeasurement {
    pub true_peak_dbtp: f64,
    pub gain_db: f64,
    pub block_energies: Vec<f64>,
}

/// The attached core, or the reason there is not one.
pub(crate) struct Core {
    #[cfg(feature = "core")]
    inner: std::sync::Mutex<Holder>,
    #[cfg(feature = "core")]
    ready: std::sync::Condvar,
}

#[cfg(feature = "core")]
enum Holder {
    /// `CoreMode::Off`: the transport commands answer as they did before the bridge.
    Absent,
    /// Configured to attach, deferred off the daemon listen path.
    Pending {
        db_path: String,
        simulated: bool,
    },
    /// Currently attaching on the background warmup thread.
    Attaching,
    Live(kanariv_core_bridge::CoreHost),
    /// The attach failed. Every transport call reports that, because a daemon that
    /// pretends to have an engine is worse than one that says it does not.
    Failed(WireError),
}

#[cfg(feature = "core")]
struct WarmGuard<'a> {
    core: &'a Core,
    done: bool,
}

#[cfg(feature = "core")]
impl Drop for WarmGuard<'_> {
    fn drop(&mut self) {
        if !self.done {
            let mut guard = self.core.lock_mut();
            if matches!(&*guard, Holder::Attaching) {
                *guard = Holder::Failed(WireError::new(
                    kanariv_ipc::StatusCode::Internal,
                    "core warmup panicked",
                ));
            }
            drop(guard);
            self.core.ready.notify_all();
        }
    }
}

#[cfg(feature = "core")]
impl Core {
    pub(crate) fn start(options: &Options) -> Self {
        if matches!(options.core, crate::CoreMode::Off) {
            return Self::holding(Holder::Absent);
        }
        Self::holding(Holder::Pending {
            db_path: options.db_path.to_string_lossy().into_owned(),
            simulated: matches!(options.core, crate::CoreMode::Simulated),
        })
    }

    /// Attaches the C++ engine if still `Pending`, without holding `inner` during
    /// `CoreHost::attach` so `snapshot()` never blocks behind engine startup.
    pub(crate) fn warm(&self) {
        let target = {
            let mut guard = self.lock_mut();
            match &*guard {
                Holder::Pending { db_path, simulated } => {
                    let taken = (db_path.clone(), *simulated);
                    *guard = Holder::Attaching;
                    Some(taken)
                }
                _ => None,
            }
        };
        let Some((db_path, simulated)) = target else {
            return;
        };
        let mut guard_exit = WarmGuard {
            core: self,
            done: false,
        };
        let mut host = kanariv_core_bridge::CoreHost::create();
        let next = match host.attach(&db_path, simulated) {
            Ok(()) => Holder::Live(host),
            Err(error) => Holder::Failed(wire(error)),
        };
        *self.lock_mut() = next;
        guard_exit.done = true;
        self.ready.notify_all();
    }

    /// True when the engine owns the playback state, which is also the case in which
    /// it persists the engine-state sidecar itself.
    pub(crate) fn owns_state(&self) -> bool {
        matches!(
            &*self.lock(),
            Holder::Live(_) | Holder::Pending { .. } | Holder::Attaching
        )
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
            queue_id: status.queue_id,
            shuffle: status.shuffle,
            repeat: RepeatMode::from_value(i64::from(status.repeat)),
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

    /// `EngineAccess::noteEnqueued`: the daemon appended rows, so the engine's
    /// permutation grows. Best-effort, as it is in the C++ service.
    pub(crate) fn note_enqueued(&self, queue_id: i64, count: usize) {
        self.synced(|host| host.note_enqueued(queue_id, count));
    }

    /// `EngineAccess::noteQueueMoved`: one position moved, so the permutation remaps.
    pub(crate) fn note_queue_moved(&self, queue_id: i64, from: usize, to: usize) {
        self.synced(|host| host.note_queue_moved(queue_id, from, to));
    }

    /// `EngineAccess::shufflePermFor`, which is what the C++ service orders
    /// `queue list --order playback` by. `None` is no core: the mirror's own permutation
    /// then decides, which is what it did before the bridge.
    pub(crate) fn shuffle_perm(&self, queue_id: i64) -> Option<Vec<i64>> {
        self.synced(|host| host.shuffle_perm(queue_id))
    }

    /// Real-time FFT spectrum bands from the active audio tap, or `None` when
    /// running without a core.
    pub(crate) fn spectrum_bands(&self, bands: u16) -> Option<Result<(bool, Vec<u8>), String>> {
        self.synced(|host| host.spectrum_bands(bands).map_err(|e| e.to_string()))
    }

    /// The unmute restore level, so the record the engine persists carries the daemon's.
    pub(crate) fn set_pre_mute_volume(&self, gain: f32) -> Option<Call> {
        self.transport(move |host| host.set_pre_mute_volume(gain))
    }

    /// `Engine::setShuffle` / `toggleShuffle` / `setRepeat` / `switchQueue`. The C++
    /// service delegates all four instead of mirroring them: the mode is engine state, and
    /// each one persists the engine record, so a daemon that only moved its mirror would
    /// disagree with what plays next.
    pub(crate) fn set_shuffle(&self, on: bool) -> Option<Call> {
        self.transport(move |host| host.set_shuffle(on))
    }

    pub(crate) fn toggle_shuffle(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::toggle_shuffle)
    }

    pub(crate) fn set_repeat(&self, mode: RepeatMode) -> Option<Call> {
        #[allow(clippy::cast_possible_truncation)] // a mode number, never past 3
        let wire = mode.as_value() as i32;
        self.transport(move |host| host.set_repeat(wire))
    }

    pub(crate) fn switch_queue(&self, queue_id: i64) -> Option<Call> {
        self.transport(move |host| host.switch_queue(queue_id))
    }

    pub(crate) fn tick(&self) -> Option<Call> {
        self.transport(kanariv_core_bridge::CoreHost::tick)
    }

    pub(crate) fn register_memory_source(&self, key: &str, bytes: &[u8]) -> Option<Call> {
        self.transport(move |host| host.register_memory_source(key, bytes))
    }

    /// The re-measurement of a file the daemon rewrote with `kanariv-tag`: the BLAKE3
    /// pass, the stat, and the `FFmpeg` probe behind `reregisterTrackRow`. `None` is no
    /// core to ask, which is the tag family's `Unsupported` answer.
    pub(crate) fn probe_row(
        &self,
        request: &crate::tags::Request,
    ) -> Option<Result<crate::tags::Measured, WireError>> {
        let measure = kanariv_core_bridge::RowMeasure {
            path: request.path.clone(),
            full_hash: false,
            size: request.size,
            mtime: request.mtime,
            duration: request.duration,
            sample_rate: request.sample_rate,
            channels: request.channels,
            bitrate: request.bitrate,
            fingerprint: request.fingerprint,
        };
        self.measure(&measure)
    }

    /// A scan measurement, with the same C++ probe selected for full or sampled hashing.
    pub(crate) fn scan_probe(
        &self,
        path: &str,
        full_hash: bool,
    ) -> Option<Result<crate::tags::Measured, WireError>> {
        self.measure(&kanariv_core_bridge::RowMeasure {
            path: path.to_string(),
            full_hash,
            ..kanariv_core_bridge::RowMeasure::default()
        })
    }

    fn measure(
        &self,
        measure: &kanariv_core_bridge::RowMeasure,
    ) -> Option<Result<crate::tags::Measured, WireError>> {
        self.synced(|host| {
            host.probe_row(measure)
                .map(|measured| crate::tags::Measured {
                    metadata_ok: measured.metadata_ok,
                    size: measured.size,
                    mtime: measured.mtime,
                    duration: measured.duration,
                    sample_rate: measured.sample_rate,
                    channels: measured.channels,
                    bitrate: measured.bitrate,
                    fingerprint: measured.fingerprint,
                })
                .map_err(wire)
        })
    }

    /// Releases the decoder's hold on the track it is playing, reporting where it was.
    pub(crate) fn suspend_current_track(&self) -> Option<Result<f64, WireError>> {
        self.synced(|host| host.suspend_current_track().map_err(wire))
    }

    /// Device enumeration is a facade call, not an engine transport call. It still
    /// requires a host, so `CoreMode::Off` and the unbuilt bridge answer `Unsupported`.
    pub(crate) fn list_devices(&self) -> Option<Result<Vec<kanariv_ipc::DeviceInfo>, WireError>> {
        self.device_call(|host| {
            host.list_devices().map(|devices| {
                devices
                    .into_iter()
                    .map(|device| kanariv_ipc::DeviceInfo {
                        id: device.id,
                        name: device.name,
                        is_default: device.is_default,
                    })
                    .collect()
            })
        })
    }

    /// The C++ legacy-index rule, consulted only after enumeration has succeeded.
    pub(crate) fn legacy_device_index(&self, key: &str) -> Option<u32> {
        self.synced(|host| host.legacy_device_index(key)).flatten()
    }

    /// The C++-owned output check and optional tone, as one control-plane call.
    pub(crate) fn test_device(&self, id: &str, tone: bool) -> Option<Call> {
        let id = id.to_string();
        self.device_call(move |host| host.test_device(&id, tone))
    }

    /// Decodes one file and measures its `ReplayGain` 2.0 loudness without holding `self.inner`
    /// or `CoreHost::mutex_` across the decode.
    pub(crate) fn analyze_loudness(
        &self,
        path: &str,
    ) -> Option<Result<LoudnessMeasurement, WireError>> {
        let check = {
            let guard = self.wait_ready();
            match &*guard {
                Holder::Absent => return None,
                Holder::Failed(error) => return Some(Err(same(error))),
                Holder::Live(host) => host.check_realtime("analyze_loudness").map_err(wire),
                Holder::Pending { .. } | Holder::Attaching => unreachable!("wait_ready settled"),
            }
        };
        if let Err(error) = check {
            return Some(Err(error));
        }
        Some(
            kanariv_core_bridge::analyze_loudness_file(path)
                .map(|measured| LoudnessMeasurement {
                    true_peak_dbtp: measured.true_peak_dbtp,
                    gain_db: measured.gain_db,
                    block_energies: measured.block_energies,
                })
                .map_err(wire),
        )
    }

    /// Reopens a track after its file was rewritten. Best-effort on the failure paths,
    /// which is how the C++ treats it there too, so the answer is discarded.
    pub(crate) fn resume_after_tag_write(
        &self,
        track_id: i64,
        position: f64,
        was_paused: bool,
    ) -> Option<Call> {
        self.transport(move |host| host.resume_after_tag_write(track_id, position, was_paused))
    }

    /// Runs a call against an attached core that reports nothing back. A daemon whose
    /// attach failed has no permutation to keep in step, and its transport calls already
    /// say why.
    fn synced<F, R>(&self, call: F) -> Option<R>
    where
        F: FnOnce(&mut kanariv_core_bridge::CoreHost) -> R,
    {
        let mut guard = self.wait_ready();
        match &mut *guard {
            Holder::Absent | Holder::Failed(_) => None,
            Holder::Live(host) => Some(call(host)),
            Holder::Pending { .. } | Holder::Attaching => unreachable!("wait_ready settled"),
        }
    }

    /// `Engine::shutdown` through the facade: freeze the clock, persist the engine
    /// record, stop the decoder. `run`'s teardown calls it so that write lands before the
    /// daemon reports itself gone; dropping the handle runs it too, but on a join the
    /// caller cannot order against it.
    pub(crate) fn shutdown(&self) {
        let mut guard = self.wait_ready();
        if let Holder::Live(host) = &mut *guard {
            host.shutdown();
        }
    }

    /// Runs a facade call that returns a value. `None` means no bridge host exists;
    /// `Some(Err)` is the host's own refusal, including a failed attach.
    fn device_call<F, R>(&self, call: F) -> Option<Result<R, WireError>>
    where
        F: FnOnce(
            &mut kanariv_core_bridge::CoreHost,
        ) -> Result<R, kanariv_core_bridge::BridgeError>,
    {
        let mut guard = self.wait_ready();
        match &mut *guard {
            Holder::Absent => None,
            Holder::Failed(error) => Some(Err(same(error))),
            Holder::Live(host) => Some(call(host).map_err(wire)),
            Holder::Pending { .. } | Holder::Attaching => unreachable!("wait_ready settled"),
        }
    }

    /// Runs one transport call. `None` means there is no core, which is the
    /// `Unsupported` answer the unported commands give; `Some(Err)` is the engine's own
    /// refusal.
    fn transport<F>(&self, call: F) -> Option<Call>
    where
        F: FnOnce(&mut kanariv_core_bridge::CoreHost) -> kanariv_core_bridge::Verdict,
    {
        let mut guard = self.wait_ready();
        match &mut *guard {
            Holder::Absent => None,
            Holder::Failed(error) => Some(Err(same(error))),
            Holder::Live(host) => Some(call(host).map_err(wire)),
            Holder::Pending { .. } | Holder::Attaching => unreachable!("wait_ready settled"),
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
            ready: std::sync::Condvar::new(),
        }
    }

    fn wait_ready(&self) -> std::sync::MutexGuard<'_, Holder> {
        loop {
            let guard = self.lock_mut();
            match &*guard {
                Holder::Pending { .. } => {
                    drop(guard);
                    self.warm();
                }
                Holder::Attaching => {
                    drop(
                        self.ready
                            .wait(guard)
                            .unwrap_or_else(std::sync::PoisonError::into_inner),
                    );
                }
                Holder::Absent | Holder::Live(_) | Holder::Failed(_) => return guard,
            }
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

    pub(crate) fn warm(&self) {}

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

    pub(crate) fn note_enqueued(&self, _queue_id: i64, _count: usize) {}

    pub(crate) fn note_queue_moved(&self, _queue_id: i64, _from: usize, _to: usize) {}

    pub(crate) fn shuffle_perm(&self, _queue_id: i64) -> Option<Vec<i64>> {
        None
    }

    pub(crate) fn spectrum_bands(&self, _bands: u16) -> Option<Result<(bool, Vec<u8>), String>> {
        None
    }

    pub(crate) fn set_pre_mute_volume(&self, _gain: f32) -> Option<Call> {
        None
    }

    pub(crate) fn set_shuffle(&self, _on: bool) -> Option<Call> {
        None
    }

    pub(crate) fn toggle_shuffle(&self) -> Option<Call> {
        None
    }

    pub(crate) fn set_repeat(&self, _mode: RepeatMode) -> Option<Call> {
        None
    }

    pub(crate) fn switch_queue(&self, _queue_id: i64) -> Option<Call> {
        None
    }

    pub(crate) fn probe_row(
        &self,
        _request: &crate::tags::Request,
    ) -> Option<Result<crate::tags::Measured, WireError>> {
        None
    }

    pub(crate) fn scan_probe(
        &self,
        _path: &str,
        _full_hash: bool,
    ) -> Option<Result<crate::tags::Measured, WireError>> {
        None
    }

    pub(crate) fn suspend_current_track(&self) -> Option<Result<f64, WireError>> {
        None
    }

    pub(crate) fn list_devices(&self) -> Option<Result<Vec<kanariv_ipc::DeviceInfo>, WireError>> {
        None
    }

    pub(crate) fn legacy_device_index(&self, _key: &str) -> Option<u32> {
        None
    }

    pub(crate) fn test_device(&self, _id: &str, _tone: bool) -> Option<Call> {
        None
    }

    pub(crate) fn analyze_loudness(
        &self,
        _path: &str,
    ) -> Option<Result<LoudnessMeasurement, WireError>> {
        None
    }

    pub(crate) fn resume_after_tag_write(
        &self,
        _track_id: i64,
        _position: f64,
        _was_paused: bool,
    ) -> Option<Call> {
        None
    }

    pub(crate) fn shutdown(&self) {}

    pub(crate) fn tick(&self) -> Option<Call> {
        None
    }

    pub(crate) fn register_memory_source(&self, _key: &str, _bytes: &[u8]) -> Option<Call> {
        None
    }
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
            Holder::Pending { .. } | Holder::Attaching => "attaching",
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
