//! Safe Rust surface over the C++ audio core (plan §15.1).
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
//! [`CoreHost::attach`] is what turns the core on: it opens the daemon's SQLite
//! file through `kanariv::db::Database`, creates an engine, and hands it the
//! storage ports. Until then every control call reports [`Code::State`] with
//! the milestone named, so the daemon's `Unsupported` answers stay honest.

mod bridge;
mod storage;

use std::fmt;

use bridge::ffi;
use cxx::UniquePtr;
pub use storage::RustStorage;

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

/// A control call that carries no value: the core's verdict and nothing else, which is
/// the shape every transport entry has — `Engine::pause` and friends return `Expected<void>`.
pub type Verdict = Result<(), BridgeError>;

/// One playback device reported by the C++ audio layer.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Device {
    /// Platform-specific audio device identifier.
    pub id: String,
    /// Human-readable device name.
    pub name: String,
    /// Whether this device is the system default output.
    pub is_default: bool,
}

/// Loudness measurement of one decoded file (`kanariv::media::analyzeLoudness`).
#[derive(Debug, Clone, PartialEq)]
pub struct LoudnessMeasurement {
    /// Integrated loudness in LUFS.
    pub integrated_lufs: f64,
    /// Maximum true peak in dBTP.
    pub true_peak_dbtp: f64,
    /// Recommended `ReplayGain` adjustment in dB.
    pub gain_db: f64,
    /// Per-block short-term loudness energies for album-gain aggregation.
    pub block_energies: Vec<f64>,
}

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
    /// Track the core is rendering; 0 when stopped.
    pub track_id: i64,
    /// Queue the core is reading; 0 when nothing is attached.
    pub queue_id: i64,
    /// Whether the core is playing its queue in shuffled order.
    pub shuffle: bool,
    /// The core's repeat mode, as `kanariv::types::RepeatMode`'s wire number.
    pub repeat: i32,
    /// Hashed id of the audio callback thread; 0 until the core reports it.
    pub audio_thread_id: u64,
}

/// A row's measured half: what the C++ probe is asked to re-read, and the values it keeps
/// when the file tells it nothing. `reregisterTrackRow` decides both; the tag text is not
/// part of it because writing tags is [`kanariv-tag`]'s job, not the core's.
///
/// [`kanariv-tag`]: ../kanariv_tag/index.html
#[derive(Debug, Clone, PartialEq, Default)]
pub struct RowMeasure {
    /// Absolute path, UTF-8, as the daemon's store holds it.
    pub path: String,
    /// Hash the whole file rather than the sampled head/tail digest.
    pub full_hash: bool,
    /// Prior file size in bytes (kept if re-probe omits it).
    pub size: i64,
    /// Prior modification timestamp (Unix seconds).
    pub mtime: i64,
    /// Prior duration in seconds.
    pub duration: f64,
    /// Prior sample rate in Hz.
    pub sample_rate: u32,
    /// Prior channel count.
    pub channels: u32,
    /// Prior bitrate in kbps.
    pub bitrate: i32,
    /// Prior 32-byte BLAKE3 fingerprint.
    pub fingerprint: [u8; 32],
}

/// What the file measures once its tags are written — the row's re-registered half.
#[derive(Debug, Clone, PartialEq)]
pub struct Reregistered {
    /// Whether the C++ `FFmpeg` metadata extraction succeeded.
    pub metadata_ok: bool,
    /// Updated file size in bytes.
    pub size: i64,
    /// Updated modification timestamp (Unix seconds).
    pub mtime: i64,
    /// Probed duration in seconds.
    pub duration: f64,
    /// Probed sample rate in Hz.
    pub sample_rate: u32,
    /// Probed channel count.
    pub channels: u32,
    /// Probed bitrate in kbps.
    pub bitrate: i32,
    /// Recomputed 32-byte BLAKE3 fingerprint.
    pub fingerprint: [u8; 32],
}

/// Handle on the C++ core, owned by the daemon's control thread.
///
/// Deliberately not `Debug`: the C++ type is opaque, so the only honest way to
/// describe it is [`CoreHost::status`].
pub struct CoreHost {
    inner: UniquePtr<ffi::CoreHost>,
}

// The handle may move between the daemon's dispatch threads, which is what lets a
// `Mutex<CoreHost>` live inside a daemon served from a connection pool. It is
// sound because every facade entry takes the facade's own lock, and because
// `Mutex` still gives one caller at a time. The property that matters to §15.1 is
// not `Send` but the one the facade enforces: no realtime thread may enter.
//
// Not `Sync`, on purpose — sharing `&CoreHost` across threads would allow two
// callers inside one engine transition.
#[allow(unsafe_code)] // The one hand-written unsafe in this crate; see above.
unsafe impl Send for CoreHost {}

impl CoreHost {
    /// Builds the host; the calling thread becomes the control thread.
    #[must_use]
    pub fn create() -> Self {
        Self {
            inner: ffi::create_host(),
        }
    }

    /// Opens `db_path` and attaches an engine that reads the same queue the
    /// daemon serves.
    ///
    /// `simulated` selects the engine's timer-only playback, which is how a
    /// host without an audio device — CI included — still exercises the whole
    /// control path.
    ///
    /// # Errors
    ///
    /// [`Code::InvalidArg`] for an empty path, [`Code::AlreadyExists`] when a
    /// core is already attached, and whatever the database or engine reports.
    pub fn attach(&mut self, db_path: &str, simulated: bool) -> Verdict {
        if db_path.is_empty() {
            return Err(BridgeError {
                code: Code::InvalidArg,
                message: "attach: a database path is required".to_string(),
            });
        }
        let storage = RustStorage::open(db_path).map_err(|(code, message)| BridgeError {
            code: Code::from_wire(code),
            message,
        })?;
        let outcome = self.inner.pin_mut().attach(Box::new(storage), simulated);
        check(outcome.code, &outcome.message)
    }

    /// Stops the engine's threads, leaving the host able to re-attach.
    pub fn shutdown(&mut self) {
        self.inner.pin_mut().shutdown();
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
            track_id: raw.current_track_id,
            queue_id: raw.queue_id,
            shuffle: raw.shuffle,
            repeat: raw.repeat,
            audio_thread_id: raw.audio_thread_id,
        })
    }

    /// Computes real-time FFT spectrum bands from the active audio tap.
    ///
    /// # Errors
    /// [`BridgeError`] if called from the realtime audio thread or if FFT setup fails.
    ///
    /// # Panics
    /// Panics if the internal C++ host pointer is null.
    pub fn spectrum_bands(&self, bands: u16) -> Result<(bool, Vec<u8>), BridgeError> {
        let host = self
            .inner
            .as_ref()
            .expect("create_host always returns a host");
        let raw = host.spectrum_bands(bands);
        check(raw.code, &raw.message)?;
        Ok((raw.active, raw.bands))
    }

    /// Starts the queue, resuming a persisted position when the core is
    /// configured to.
    ///
    /// # Errors
    ///
    /// [`Code::State`] while no engine is attached, then the engine's own:
    /// `NotFound` for an empty queue, `Device` for a missing output, `Busy` for
    /// a contended queue lock.
    pub fn play(&mut self, queue_id: i64) -> Verdict {
        let outcome = self.inner.pin_mut().play(queue_id);
        check(outcome.code, &outcome.message)
    }

    /// Plays one track by id, which is what `bookmark goto` resolves to.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn play_track(&mut self, track_id: i64) -> Verdict {
        let outcome = self.inner.pin_mut().play_track(track_id);
        check(outcome.code, &outcome.message)
    }

    /// Suspends output, keeping the position.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn pause(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().pause();
        check(outcome.code, &outcome.message)
    }

    /// Resumes a paused track.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn resume(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().resume();
        check(outcome.code, &outcome.message)
    }

    /// Stops output and resets the position.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn stop(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().stop();
        check(outcome.code, &outcome.message)
    }

    /// Advances one synchronous decode-pump and monitor tick (`kanariv::engine::Engine::tick`).
    ///
    /// # Errors
    /// Returns [`BridgeError`] when the engine or calling thread rejects the tick.
    pub fn tick(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().tick();
        check(outcome.code, &outcome.message)
    }

    /// Registers an in-memory audio buffer for `SourceResolver` playback.
    ///
    /// # Errors
    /// Returns [`BridgeError`] when `key` is empty or registration fails.
    pub fn register_memory_source(&mut self, key: &str, bytes: &[u8]) -> Verdict {
        let outcome = self.inner.pin_mut().register_memory_source(key, bytes);
        check(outcome.code, &outcome.message)
    }

    /// Removes a previously registered in-memory audio buffer.
    pub fn unregister_memory_source(&mut self, key: &str) {
        self.inner.pin_mut().unregister_memory_source(key);
    }

    /// Advances to the next queue item (`kanariv::engine::Engine::next`).
    ///
    /// Named away from `Iterator::next`, which this is not.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn next_track(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().next();
        check(outcome.code, &outcome.message)
    }

    /// Returns to the previous queue item (`kanariv::engine::Engine::prev`).
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn prev_track(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().prev();
        check(outcome.code, &outcome.message)
    }

    /// Seeks within the current track, in seconds.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn seek(&mut self, seconds: f64) -> Verdict {
        let outcome = self.inner.pin_mut().seek(seconds);
        check(outcome.code, &outcome.message)
    }

    /// Sets the master volume, 0.0 to 1.0.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn set_volume(&mut self, gain: f32) -> Verdict {
        let outcome = self.inner.pin_mut().set_volume(gain);
        check(outcome.code, &outcome.message)
    }

    /// Extends the core's shuffle permutation after `count` rows were appended to a queue.
    ///
    /// Best-effort like the C++ service's own call: with no engine attached there is
    /// nothing to extend, and that is not an error the daemon can act on.
    pub fn note_enqueued(&mut self, queue_id: i64, count: usize) {
        self.inner.pin_mut().note_enqueued(queue_id, count);
    }

    /// Remaps that permutation after the item at `from` moved to `to`.
    pub fn note_queue_moved(&mut self, queue_id: i64, from: usize, to: usize) {
        self.inner.pin_mut().note_queue_moved(queue_id, from, to);
    }

    /// The core's permutation for a queue -- empty when shuffle does not apply to it,
    /// which is also what an unattached core reports.
    #[must_use]
    pub fn shuffle_perm(&mut self, queue_id: i64) -> Vec<i64> {
        self.inner.pin_mut().shuffle_perm(queue_id)
    }

    /// Sets the unmute restore level, so the record the core persists carries it.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn set_pre_mute_volume(&mut self, gain: f32) -> Verdict {
        let outcome = self.inner.pin_mut().set_pre_mute_volume(gain);
        check(outcome.code, &outcome.message)
    }

    /// Turns the core's shuffle mode on or off.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn set_shuffle(&mut self, on: bool) -> Verdict {
        let outcome = self.inner.pin_mut().set_shuffle(on);
        check(outcome.code, &outcome.message)
    }

    /// Flips the shuffle mode, which is `queue shuffle` with no argument.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn toggle_shuffle(&mut self) -> Verdict {
        let outcome = self.inner.pin_mut().toggle_shuffle();
        check(outcome.code, &outcome.message)
    }

    /// Sets the repeat mode from its wire number, refusing one the core has no case for.
    ///
    /// # Errors
    ///
    /// [`Code::InvalidArg`] for a number outside `Off|All|One`, otherwise any code the
    /// core reports; see [`CoreHost::play`].
    pub fn set_repeat(&mut self, mode: i32) -> Verdict {
        let outcome = self.inner.pin_mut().set_repeat(mode);
        check(outcome.code, &outcome.message)
    }

    /// Makes another queue the active one.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn switch_queue(&mut self, queue_id: i64) -> Verdict {
        let outcome = self.inner.pin_mut().switch_queue(queue_id);
        check(outcome.code, &outcome.message)
    }

    /// Names the calling thread through `kanariv::utils::setThreadName`.
    ///
    /// # Errors
    ///
    /// [`BridgeError`] when the platform refuses the name, or with
    /// [`Code::State`] when the call comes from a realtime thread.
    pub fn name_control_thread(&mut self, name: &str) -> Verdict {
        let outcome = self.inner.pin_mut().name_control_thread(name);
        check(outcome.code, &outcome.message)
    }

    /// Marks the calling thread realtime.
    pub fn forbid_current_thread(&mut self) {
        self.inner.pin_mut().forbid_current_thread();
    }

    /// Enumerates playback devices through the C++ audio layer.
    ///
    /// # Errors
    ///
    /// [`BridgeError`] with [`Code::State`] when the call comes from a realtime thread.
    pub fn list_devices(&self) -> Result<Vec<Device>, BridgeError> {
        let raw = self.host().list_devices();
        check(raw.code, &raw.message)?;
        Ok(raw
            .devices
            .into_iter()
            .map(|device| Device {
                id: device.id,
                name: device.name,
                is_default: device.is_default,
            })
            .collect())
    }

    /// Interprets a legacy numeric device reference with the C++ rule.
    #[must_use]
    pub fn legacy_device_index(&self, key: &str) -> Option<u32> {
        u32::try_from(self.host().legacy_device_index(key)).ok()
    }

    /// Checks an output and, when `tone` is true, plays the C++-owned fixture tone.
    ///
    /// # Errors
    ///
    /// [`Code::State`] on a realtime thread, or the output factory's own error.
    pub fn test_device(&self, id: &str, tone: bool) -> Verdict {
        let outcome = self.host().test_device(id, tone);
        check(outcome.code, &outcome.message)
    }

    /// Re-measures a file the daemon rewrote: the BLAKE3 pass, the stat, and the `FFmpeg`
    /// probe behind `reregisterTrackRow`.
    ///
    /// Returns the row's technical values as the C++ would have persisted them and whether
    /// `FFmpeg` metadata extraction succeeded; the tag text never crosses, since `kanariv-tag`
    /// owns writing it.
    ///
    /// # Errors
    ///
    /// [`Code::Io`] when the file cannot be read, and whatever the fingerprint pass
    /// reports — which, as in the service, is the only failure the probe propagates.
    pub fn probe_row(&self, measure: &RowMeasure) -> Result<Reregistered, BridgeError> {
        let raw = self.host().probe_row(ffi::RowMeasure {
            path: measure.path.clone(),
            full_hash: measure.full_hash,
            size: measure.size,
            mtime: measure.mtime,
            duration: measure.duration,
            sample_rate: measure.sample_rate,
            channels: measure.channels,
            bitrate: measure.bitrate,
            fingerprint: measure.fingerprint.to_vec(),
        });
        check(raw.code, &raw.message)?;
        Ok(Reregistered {
            metadata_ok: raw.metadata_ok,
            size: raw.size,
            mtime: raw.mtime,
            duration: raw.duration,
            sample_rate: raw.sample_rate,
            channels: raw.channels,
            bitrate: raw.bitrate,
            fingerprint: to_array(&raw.fingerprint),
        })
    }

    /// Releases the decoder's hold on the loaded track so its file can be rewritten.
    ///
    /// Returns the position the engine held when it let go, which is what
    /// [`CoreHost::resume_after_tag_write`] should return to.
    ///
    /// # Errors
    ///
    /// [`Code::State`] with no track loaded or no engine attached, [`Code::Busy`] when
    /// the queue lock refused, and any other code the engine reports.
    pub fn suspend_current_track(&mut self) -> Result<f64, BridgeError> {
        let point = self.inner.pin_mut().suspend_current_track();
        check(point.code, &point.message)?;
        Ok(point.position)
    }

    /// Reopens a track after its file was rewritten, at `position`, restoring a pause.
    ///
    /// The row is read back through the host's own database, so the daemon persists
    /// [`CoreHost::probe_row`]'s answer before calling this. A track the listener moved
    /// away from while suspended is a success, as it is in the C++.
    ///
    /// # Errors
    ///
    /// Any code the core reports; see [`CoreHost::play`].
    pub fn resume_after_tag_write(
        &mut self,
        track_id: i64,
        position: f64,
        was_paused: bool,
    ) -> Verdict {
        let outcome = self
            .inner
            .pin_mut()
            .resume_after_tag_write(track_id, position, was_paused);
        check(outcome.code, &outcome.message)
    }

    /// Checks whether the calling thread is marked realtime on this host without holding
    /// the host lock across subsequent work.
    ///
    /// # Errors
    ///
    /// [`Code::State`] when called from a thread marked realtime.
    pub fn check_realtime(&self, entry: &str) -> Verdict {
        let outcome = self.host().check_realtime(entry);
        check(outcome.code, &outcome.message)
    }

    /// Decodes one file and measures its `ReplayGain` 2.0 loudness without holding the host
    /// lock across the decode.
    ///
    /// # Errors
    ///
    /// [`Code::State`] on a realtime thread, [`Code::Io`] when decoding fails,
    /// [`Code::Unsupported`] when the stream format is unsupported, or [`Code::Internal`].
    pub fn analyze_loudness(&self, path: &str) -> Result<LoudnessMeasurement, BridgeError> {
        let raw = self.host().analyze_loudness(path);
        loudness_from_raw(raw)
    }

    /// The C++ host behind the handle, which `create` always built.
    fn host(&self) -> &ffi::CoreHost {
        self.inner
            .as_ref()
            .expect("create_host always returns a host")
    }
}

/// Decodes one file and measures its `ReplayGain` 2.0 loudness after the caller has
/// already verified [`CoreHost::check_realtime`], so no host mutex is held during decode.
///
/// # Errors
///
/// [`Code::Io`] when decoding fails, [`Code::Unsupported`] when the stream format is
/// unsupported, or [`Code::Internal`].
pub fn analyze_loudness_file(path: &str) -> Result<LoudnessMeasurement, BridgeError> {
    loudness_from_raw(ffi::analyze_loudness_file(path))
}

/// Standalone ephemeral audio preview player (`kanariv::player::Player`).
pub struct PreviewPlayer {
    inner: UniquePtr<ffi::PreviewHost>,
}

impl PreviewPlayer {
    /// Opens `path` and starts local audio playback immediately.
    ///
    /// # Errors
    /// Returns a [`BridgeError`] if audio device initialization, demuxing, or playback start fails.
    pub fn open(path: &str) -> Result<Self, BridgeError> {
        let mut inner = ffi::create_preview();
        let outcome = inner.pin_mut().open_and_play(path);
        check(outcome.code, &outcome.message)?;
        Ok(Self { inner })
    }

    /// True while the player is actively rendering audio.
    #[must_use]
    pub fn is_playing(&self) -> bool {
        self.inner
            .as_ref()
            .is_some_and(ffi::PreviewHost::is_playing)
    }

    /// Stops preview playback.
    pub fn stop(&mut self) {
        if let Some(host) = self.inner.as_mut() {
            host.stop();
        }
    }
}

fn loudness_from_raw(raw: ffi::LoudnessMeasurement) -> Result<LoudnessMeasurement, BridgeError> {
    check(raw.code, &raw.message)?;
    Ok(LoudnessMeasurement {
        integrated_lufs: raw.integrated_lufs,
        true_peak_dbtp: raw.true_peak_dbtp,
        gain_db: raw.gain_db,
        block_energies: raw.block_energies,
    })
}

/// A bridge `Vec` back into the array length the wire guarantees; a short one is a core
/// that measured nothing, and zero-filling is what its row would have held.
fn to_array(bytes: &[u8]) -> [u8; 32] {
    let mut out = [0_u8; 32];
    for (slot, byte) in out.iter_mut().zip(bytes) {
        *slot = *byte;
    }
    out
}

fn check(code: i32, message: &str) -> Verdict {
    if code == 0 {
        return Ok(());
    }
    Err(BridgeError {
        code: Code::from_wire(code),
        message: message.to_string(),
    })
}
