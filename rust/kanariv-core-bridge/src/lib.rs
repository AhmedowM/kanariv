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

/// A control call that carries no value: the core's verdict and nothing else, which is
/// the shape every transport entry has — `Engine::pause` and friends return `Expected<void>`.
pub type Verdict = Result<(), BridgeError>;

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

/// A track row's writable half: the eight fields the C++ writer persists, plus the values
/// a re-registration may leave alone, which it hands back unchanged when it has nothing
/// newer. `service::detail::writeFileTags` and `reregisterTrackRow` decide both.
#[derive(Debug, Clone, PartialEq, Default)]
pub struct TagFields {
    /// Absolute path, UTF-8, as the daemon's store holds it.
    pub path: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub album_artist: String,
    pub genre: String,
    pub year: i32,
    pub track_number: i32,
    pub disc_number: i32,
    pub size: i64,
    pub mtime: i64,
    pub duration: f64,
    pub sample_rate: u32,
    pub channels: u32,
    pub bitrate: i32,
    pub fingerprint: [u8; 32],
}

/// What the file measures once its tags are written — the row's re-registered half.
#[derive(Debug, Clone, PartialEq)]
pub struct Reregistered {
    pub size: i64,
    pub mtime: i64,
    pub duration: f64,
    pub sample_rate: u32,
    pub channels: u32,
    pub bitrate: i32,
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
        let outcome = self.inner.pin_mut().attach(db_path, simulated);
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

    /// Whether the C++ writer accepts this path's format (`canWriteFileTags`).
    ///
    /// The list is the C++'s, because a second copy here could drift from the writer
    /// the daemon is about to call — and the refusal text names the format either way.
    #[must_use]
    pub fn can_write_tags(&self, path: &str) -> bool {
        self.host().can_write_tags(path)
    }

    /// Writes a row's tags into its file and re-measures it, returning the row's new
    /// technical values for the daemon to persist.
    ///
    /// # Errors
    ///
    /// [`Code::InvalidArg`] for a format the writer refuses, [`Code::Io`] when `TagLib`
    /// cannot open or save the file, and whatever the fingerprint pass reports.
    pub fn write_tags(&self, fields: &TagFields) -> Result<Reregistered, BridgeError> {
        let raw = self.host().write_tags(ffi::TagFields {
            path: fields.path.clone(),
            title: fields.title.clone(),
            artist: fields.artist.clone(),
            album: fields.album.clone(),
            album_artist: fields.album_artist.clone(),
            genre: fields.genre.clone(),
            year: fields.year,
            track_number: fields.track_number,
            disc_number: fields.disc_number,
            size: fields.size,
            mtime: fields.mtime,
            duration: fields.duration,
            sample_rate: fields.sample_rate,
            channels: fields.channels,
            bitrate: fields.bitrate,
            fingerprint: fields.fingerprint.to_vec(),
        });
        check(raw.code, &raw.message)?;
        Ok(Reregistered {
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
    /// `write_tags`' answer before calling this. A track the listener moved away from
    /// while suspended is a success, as it is in the C++.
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

    /// The C++ host behind the handle, which `create` always built.
    fn host(&self) -> &ffi::CoreHost {
        self.inner
            .as_ref()
            .expect("create_host always returns a host")
    }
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
