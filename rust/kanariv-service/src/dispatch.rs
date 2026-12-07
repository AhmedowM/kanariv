//! `Service::Impl::dispatch` for the subset that is ported so far.
//!
//! The C++ checks in this order, and the order is the contract:
//! 1. `shuttingDown_` first -- every command then answers `State` with
//!    "service is shutting down", including one that arrived before the shutdown
//!    but was not dispatched yet.
//! 2. `StatusWait` parks outside the dispatch lock, then snapshots under it.
//! 3. `dispatchMtx_` (S2) serializes every handler: one writer into the engine and
//!    the database at a time, which is what makes the status sequence a single
//!    ordered stream for waiters.
//! 4. `!storage_.complete() && !commandRunsWithoutDatabase(cmd)` -- with no
//!    database attached, anything outside that list answers `State` with
//!    "database unavailable: command requires a database".
//! 5. the handler itself.
//!
//! The daemon runs with a store whenever the CLI opened one, which is the normal
//! path (`host.cpp` treats a failed database open as a start failure). The
//! storage-less branch stays reachable because the C++ one is: an embedded host can
//! build a `Daemon` without one, and then the library commands answer `S4`.

use std::ops::Deref;
use std::sync::atomic::AtomicU64;
use std::sync::{Mutex, MutexGuard};
use std::time::Instant;

use kanariv_db::{StateStore, Store};
use kanariv_ipc::{Command, DeviceInfo, Dispatch, Status, StatusCode, WireError};

use crate::config;
use crate::state::{Playback, State, RESUME_EPSILON};
use crate::Options;
use kanariv_ipc::model::{PlaybackState, RepeatMode};

/// A typed result to the reply's `result` object. Every kind this daemon answers
/// is fully modelled, so a `None` here is a codec bug rather than bad input.
pub(crate) fn reply(value: &kanariv_ipc::Reply) -> Dispatch {
    serialize_reply(value)
        .ok_or_else(|| WireError::new(StatusCode::Internal, "result did not serialize"))
}

use kanariv_ipc::serialize::result as serialize_reply;

/// Guard around an attached `Store` (guarantees `Some(Store)` on construction).
pub(crate) struct StoreGuard<'a>(MutexGuard<'a, Option<Store>>);

impl Deref for StoreGuard<'_> {
    type Target = Store;

    fn deref(&self) -> &Self::Target {
        self.0
            .as_ref()
            .expect("StoreGuard constructed only when store is Some")
    }
}

/// The daemon: resolved paths, the transport state every reply is built from, and
/// the library it reads.
#[derive(Debug)]
pub struct Daemon {
    options: Options,
    state: State,
    /// `storage_`: `None` is the C++'s incomplete-storage mode. Behind a lock
    /// because `rusqlite::Connection` is not `Sync`, which is also the C++
    /// `dbMutex_` in all but name.
    store: Mutex<Option<Store>>,
    /// `<db path>.state.json`: the engine record the C++ daemon also reads and writes.
    sidecar: StateStore,
    /// The C++ audio core, when this daemon was started with one. See `crate::core`.
    core: crate::core::Core,
    /// `logger_`: the rotating `kanariv.log` beside the database, whose level
    /// `config set logLevel` changes on the running daemon.
    log: crate::log::Log,
    /// `lastVolSaveMs_`, so a volume drag persists at most once a second.
    last_volume_save: AtomicU64,
}

impl Daemon {
    /// Creates a new [`Daemon`] with the given resolved options and optional database store.
    #[must_use]
    pub fn new(options: Options, store: Option<Store>) -> Self {
        let sidecar = StateStore::for_db(&options.db_path);
        // `EngineConfig` carries no volume, so a fresh daemon starts at the default
        // record's 1.0 and `attachStorage`'s load is the only thing that changes it: a
        // daemon restarted after `kanariv volume 40` comes back at 40%.
        let mut playback = Playback::default();
        if let Some(store) = store.as_ref() {
            crate::engine_state::apply_loaded(&sidecar.load(), store, &mut playback);
        }
        let core = crate::core::Core::start(&options);
        let log = crate::log::Log::for_db(
            &options.db_path,
            crate::log::Level::from_number(options.log_level),
            false,
        );
        Self {
            options,
            state: State::new(playback),
            store: Mutex::new(store),
            sidecar,
            core,
            log,
            last_volume_save: AtomicU64::new(0),
        }
    }

    /// The daemon's log file, so a caller outside `run` can write the same lines.
    #[must_use]
    pub fn log(&self) -> &crate::log::Log {
        &self.log
    }

    /// Advances one synchronous decode-pump + monitor tick when running single-threaded.
    ///
    /// # Errors
    /// Returns a [`WireError`] if the attached core reports an error.
    pub fn tick(&self) -> std::result::Result<(), WireError> {
        if let Some(res) = self.core.tick() {
            res?;
        }
        Ok(())
    }

    /// Registers an in-memory audio buffer with the attached core's `SourceResolver`.
    ///
    /// # Errors
    /// Returns a [`WireError`] if no core is attached or registration fails.
    pub fn register_memory_source(
        &self,
        key: &str,
        bytes: &[u8],
    ) -> std::result::Result<(), WireError> {
        match self.core.register_memory_source(key, bytes) {
            Some(res) => res,
            None => Err(WireError::new(
                StatusCode::Unsupported,
                "register_memory_source requires core feature",
            )),
        }
    }

    /// Adopts what the engine reports, so a reply built from the mirror is the
    /// engine's answer rather than the daemon's guess. The mirror keeps what the daemon
    /// drives and the engine has no accessor for: the queue cursor, its own copy of the
    /// shuffle permutation, and the persisted path.
    ///
    /// Without a core this is the whole playback story, and `Playback::position` is the
    /// clock the daemon runs.
    pub(crate) fn sync_playback(&self) {
        let Some(snapshot) = self.core.snapshot() else {
            return;
        };
        let mut playback = self
            .state
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let running = snapshot.state == kanariv_ipc::model::PlaybackState::Playing;
        playback.state = snapshot.state;
        playback.duration = snapshot.duration;
        playback.track_id = snapshot.track_id;
        playback.volume = snapshot.volume;
        playback.offset = snapshot.position;
        playback.running_since = running.then(Instant::now);
        // `buildStatus` reports the engine's shuffle and repeat too, and its active queue is
        // what the next `play` reads, so those come from the engine as well.
        playback.queue_id = snapshot.queue_id;
        playback.shuffle = snapshot.shuffle;
        playback.repeat = snapshot.repeat;
    }

    /// `dispatch_playback.cpp`'s shape: the engine answered, so adopt its state, bump
    /// the status sequence so `StatusWait` waiters wake (S5), and answer the status
    /// with the word the C++ attaches. `None` means there is no core, which is the
    /// answer the command gave before the bridge existed.
    fn transported(&self, note: &str, answer: Option<crate::core::Call>) -> Dispatch {
        match answer {
            None => Err(unsupported_engine()),
            Some(Err(error)) => Err(error),
            Some(Ok(())) => {
                self.sync_playback();
                self.state.note_changed();
                self.status(note)
            }
        }
    }

    /// The tail `statusAfterChange` is: adopt the engine, wake the `StatusWait`
    /// parkers (S5), and answer the fresh status.
    fn after_transport(&self, note: &str) -> Dispatch {
        self.sync_playback();
        self.state.note_changed();
        self.status(note)
    }

    /// `handle(Play)`, including the word it attaches. A pause resumes in place; a
    /// stopped session is a resume only when it replays mid-track at the persisted
    /// position, because a resumed reply from the head reads as `Resuming X from 00:00`.
    fn play(&self) -> Dispatch {
        self.sync_playback();
        let before = self.state.snapshot();
        let before_pos = before.position();
        answered(self.core.play(before.queue_id))?;
        self.sync_playback();
        let after = self.state.snapshot();
        let resumed = before.state == PlaybackState::Paused
            || (before.state == PlaybackState::Stopped
                && before.track_id != 0
                && after.track_id == before.track_id
                && after.position() >= RESUME_EPSILON
                && (after.position() - before_pos).abs() < RESUME_EPSILON);
        self.state.note_changed();
        self.status(if resumed { "resumed" } else { "started" })
    }

    /// `handle(Resume)`: the forgiving form, resolved here rather than by the client.
    /// Playing is a no-op success and Stopped replays the queue instead of failing.
    fn resume(&self) -> Dispatch {
        self.sync_playback();
        let before = self.state.snapshot();
        if before.state == PlaybackState::Playing {
            return self.after_transport("already_playing");
        }
        let was_paused = before.state == PlaybackState::Paused;
        let answer = if was_paused {
            self.core.resume()
        } else {
            self.core.play(before.queue_id)
        };
        answered(answer)?;
        self.after_transport(if was_paused { "resumed" } else { "started" })
    }

    /// `handle(Restart)`: always the head of the current track. Stopped is the one
    /// state with nothing loaded, so it starts the active queue; every other failure is
    /// reported rather than read as "no track", which used to replay the queue and hide
    /// the error.
    fn restart(&self) -> Dispatch {
        self.sync_playback();
        let before = self.state.snapshot();
        if before.state == PlaybackState::Stopped {
            answered(self.core.play(before.queue_id))?;
            return self.after_transport("");
        }
        answered(self.core.seek(0.0))?;
        if self.state.snapshot().state == PlaybackState::Paused {
            answered(self.core.resume())?;
        }
        self.after_transport("")
    }

    /// `handle(Seek)`.
    fn seek(&self, seconds: f64) -> Dispatch {
        if !seconds.is_finite() || seconds < 0.0 {
            return Err(WireError::new(
                StatusCode::InvalidArg,
                "seek: invalid seconds",
            ));
        }
        self.transported("", self.core.seek(seconds))
    }

    /// `handle(SeekBy)`: the base and the clamp resolve under the dispatch lock, so a
    /// relative seek cannot race another client's transport command between roundtrips.
    fn seek_by(&self, delta: f64) -> Dispatch {
        if !delta.is_finite() {
            return Err(WireError::new(
                StatusCode::InvalidArg,
                "seek: invalid delta",
            ));
        }
        self.sync_playback();
        let target = (self.state.snapshot().position() + delta).max(0.0);
        self.transported("", self.core.seek(target))
    }

    /// `handle(BookmarkGoto)`: storage resolves the bookmark, then the engine plays that
    /// track and moves to the saved position.
    fn bookmark_goto(&self, id: i64) -> Dispatch {
        let bookmark = {
            let store = self.store()?;
            store.bookmark_get(id).map_err(crate::reads::missing)?
        };
        answered(self.core.play_track(bookmark.track_id))?;
        #[allow(clippy::cast_precision_loss)] // a position in ms is far inside f64 range
        let seconds = bookmark.position_ms as f64 / 1000.0;
        if let Err(err) = answered(self.core.seek(seconds)) {
            self.sync_playback();
            self.state.note_changed();
            return Err(err);
        }
        self.after_transport("")
    }

    /// `Service`'s `engine_->shutdown()` at teardown: with a core attached this is the
    /// write that persists the engine record, because the engine owns that file.
    pub(crate) fn shutdown_core(&self) {
        self.core.shutdown();
    }

    pub(crate) fn warm_core(&self) {
        self.core.warm();
    }

    /// The permutation `queue list --order playback` orders by. With a core it is the
    /// engine's -- `EngineAccess::shufflePermFor`, which is what the C++ service orders by
    /// and what will actually play -- and an empty one from the engine means shuffle does
    /// not apply, exactly as `shufflePermFor` spells it. Without a core the mirror's own
    /// permutation decides, which is what it did before the bridge.
    pub(crate) fn playback_perm(&self, playback: &Playback) -> Option<Vec<i64>> {
        self.core.shuffle_perm(playback.queue_id)
    }

    /// `EngineAccess::noteEnqueued` / `noteQueueMoved`, for the handlers that edit the
    /// queue through storage: the engine's permutation addresses queue positions, so an
    /// append or a move is engine state and not only a row change.
    pub(crate) fn note_engine_enqueued(&self, queue_id: i64, count: usize) {
        self.core.note_enqueued(queue_id, count);
    }

    pub(crate) fn note_engine_queue_moved(&self, queue_id: i64, from: usize, to: usize) {
        self.core.note_queue_moved(queue_id, from, to);
    }

    /// Pushes one of the engine-owned queue settings and adopts the answer. Without a core
    /// there is nothing to push, and the mirror update the caller makes next is the whole
    /// change; with one, a refusal leaves both sides untouched.
    pub(crate) fn engine_set_shuffle(&self, on: bool) -> Result<(), WireError> {
        self.pushed(self.core.set_shuffle(on))
    }

    pub(crate) fn engine_toggle_shuffle(&self) -> Result<(), WireError> {
        self.pushed(self.core.toggle_shuffle())
    }

    pub(crate) fn engine_set_repeat(&self, mode: RepeatMode) -> Result<(), WireError> {
        self.pushed(self.core.set_repeat(mode))
    }

    pub(crate) fn engine_switch_queue(&self, queue_id: i64) -> Result<(), WireError> {
        self.pushed(self.core.switch_queue(queue_id))
    }

    /// `Engine::play` for a caller that has already chosen the queue, with no transition
    /// word: `handle(PlaylistLoad)` answers `buildStatus`, which is the unclassified one.
    pub(crate) fn engine_play(&self, queue_id: i64) -> Result<(), WireError> {
        answered(self.core.play(queue_id))?;
        self.sync_playback();
        Ok(())
    }

    /// `Engine::stop` for callers that need to halt the active track before switching queues
    /// (`handle(PlayFiles)`).
    pub(crate) fn engine_stop(&self) -> Result<(), WireError> {
        answered(self.core.stop())?;
        self.sync_playback();
        Ok(())
    }

    /// Whether a command that *needs* the engine can have it. A handler uses this to refuse
    /// up front rather than half-apply a storage change for a start that will never come.
    pub(crate) fn has_engine(&self) -> bool {
        self.core.owns_state()
    }

    /// Whether this daemon can carry a tag write to its end. Writing the file is Rust's own
    /// (`kanariv-tag`), but the re-measurement is an `FFmpeg` probe and a BLAKE3 pass, and a
    /// playing track has to be released and reopened by the engine, so a daemon with no core
    /// refuses the family instead of half-serving it from the database.
    pub(crate) fn has_probe(&self) -> bool {
        self.core.owns_state()
    }

    /// What the rewritten file measures back, which is the row the daemon persists. `None`
    /// means there is no core to ask, which [`Daemon::has_probe`] rules out beforehand.
    pub(crate) fn tag_probe(&self, request: &crate::tags::Request) -> Option<crate::tags::Write> {
        self.core.probe_row(request)
    }

    /// A scan measurement, including the full-file BLAKE3 mode. `None` means there is no
    /// core to ask, which [`Daemon::has_probe`] rules out beforehand.
    pub(crate) fn scan_probe(&self, path: &str, full_hash: bool) -> Option<crate::tags::Write> {
        self.core.scan_probe(path, full_hash)
    }

    /// Decodes one file and measures its `ReplayGain` 2.0 loudness without holding the core lock.
    pub(crate) fn analyze_loudness(
        &self,
        path: &str,
    ) -> Result<crate::core::LoudnessMeasurement, WireError> {
        self.core.analyze_loudness(path).unwrap_or_else(|| {
            Err(WireError::new(
                StatusCode::Unsupported,
                "audio engine unavailable: loudness analysis requires the media layer",
            ))
        })
    }

    /// Releases the file handles the engine holds on its loaded track, reporting the
    /// position to reopen at.
    pub(crate) fn tag_suspend(&self) -> Option<Result<f64, WireError>> {
        self.core.suspend_current_track()
    }

    /// Reopens a track after its file was rewritten. Its answer is discarded on the paths
    /// that call it, which is the C++'s `(void)` on the same calls.
    pub(crate) fn tag_resume(
        &self,
        track_id: i64,
        position: f64,
        was_paused: bool,
    ) -> Option<crate::core::Call> {
        self.core
            .resume_after_tag_write(track_id, position, was_paused)
    }

    /// Whether the engine holds `id` right now, and where it would resume: the C++ handler
    /// asks `state()` and `currentTrackId()` the same three questions.
    pub(crate) fn holder(&self, id: i64) -> (bool, f64, bool) {
        let Some(snapshot) = self.core.snapshot() else {
            return (false, 0.0, false);
        };
        let loaded = matches!(
            snapshot.state,
            kanariv_ipc::model::PlaybackState::Playing | kanariv_ipc::model::PlaybackState::Paused
        ) && snapshot.track_id == id;
        (
            loaded,
            snapshot.position,
            snapshot.state == kanariv_ipc::model::PlaybackState::Paused,
        )
    }

    fn pushed(&self, answer: Option<crate::core::Call>) -> Result<(), WireError> {
        applied(answer)?;
        self.sync_playback();
        Ok(())
    }

    /// `saveStateBestEffort`: the sidecar write nothing else depends on. A failure is
    /// swallowed here exactly as the C++ swallows it behind a log line.
    ///
    /// An attached engine loads and saves that record through its own storage port, so
    /// the daemon stays out of the file rather than racing it.
    pub(crate) fn persist_engine_state(&self, position_ms: i64) {
        if self.core.owns_state() {
            return;
        }
        let playback = self.state.snapshot();
        let guard = self
            .store
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let state = crate::engine_state::snapshot(&playback, guard.as_ref(), position_ms);
        let _ = self.sidecar.save(&state);
    }

    /// `saveStateLocked`: the same write, for a handler that treats a failure as its own error
    /// and rolls its in-memory change back. `store` and `playback` are the caller's already
    /// resolved ones -- these handlers validate a queue and mutate the transport before they
    /// persist, and re-locking either here would deadlock against them.
    ///
    /// # Errors
    /// `Io` when the record cannot be written, with the db layer's message.
    pub(crate) fn save_engine_state(
        &self,
        store: &Store,
        playback: &Playback,
        position_ms: i64,
    ) -> std::result::Result<(), WireError> {
        if self.core.owns_state() {
            // The engine owns the record while it is attached; see
            // `persist_engine_state`. The in-memory mirror still updates, which is what
            // the daemon's own queue replies read.
            return Ok(());
        }
        let state = crate::engine_state::snapshot(playback, Some(store), position_ms);
        self.sidecar.save(&state).map_err(crate::reads::db_error)
    }

    /// Returns the daemon's shared transport state and shutdown flags.
    #[must_use]
    pub fn state(&self) -> &State {
        &self.state
    }

    /// Returns the resolved daemon startup options.
    #[must_use]
    pub fn options(&self) -> &Options {
        &self.options
    }

    /// The attached store, or the C++'s storage-less `S4` answer.
    pub(crate) fn store(&self) -> Result<StoreGuard<'_>, WireError> {
        let guard = self
            .store
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if guard.is_none() {
            return Err(WireError::new(
                StatusCode::State,
                "database unavailable: command requires a database",
            ));
        }
        Ok(StoreGuard(guard))
    }

    /// `buildStatus`, with the transition word the producing command attaches.
    pub(crate) fn status(&self, transition: &str) -> Dispatch {
        let status = self.status_record(transition);
        reply(&kanariv_ipc::Reply::Status(status))
    }

    /// `detail::buildStatus` as the record, for a reply that embeds it rather than answering as
    /// `Status` (`PlaylistLoaded`).
    pub(crate) fn status_record(&self, transition: &str) -> Status {
        let playback = self.state.snapshot();
        let mut status = Status {
            state: playback.state,
            pos: playback.position(),
            dur: playback.duration,
            vol: playback.volume,
            muted: playback.muted(),
            shuffle: playback.shuffle,
            repeat: playback.repeat,
            track_id: playback.track_id,
            // Every field below is storage-derived, and a storage-less service
            // (`S4`) still reports usable playback state.
            title: String::new(),
            artist: String::new(),
            path: String::new(),
            q_size: 0,
            q_idx: 0,
            version: self.options.version.clone(),
            transition: transition.to_string(),
        };
        if let Ok(guard) = self.store.lock() {
            if let Some(store) = guard.as_ref() {
                crate::reads::fill_status(store, &playback, &mut status);
            }
        }
        status
    }
}

impl kanariv_ipc::Service for Daemon {
    fn dispatch(&self, command: &Command) -> Dispatch {
        if self
            .state
            .shutting_down
            .load(std::sync::atomic::Ordering::Acquire)
        {
            return Err(WireError::new(
                StatusCode::State,
                "service is shutting down",
            ));
        }
        // StatusWait is the one command that parks: `waitForStatusChange` runs
        // outside `dispatchMtx_` so a long poll cannot serialize every other client
        // behind it, and the snapshot is then taken under the lock (S2, S5).
        if let Command::StatusWait { timeout_ms } = command {
            const MAX_STATUS_WAIT_MS: i32 = 60_000;
            let clamped = (*timeout_ms).clamp(0, MAX_STATUS_WAIT_MS);
            let budget = std::time::Duration::from_millis(u64::try_from(clamped).unwrap_or(0));
            // A wake and an expiry answer identically; the C++ does not tell the
            // client which one happened.
            let _ = self.state.wait_for_change(budget);
            let _serial = self.serialized();
            return self.status("");
        }
        let _serial = self.serialized();
        if !self.has_store() && !runs_without_database(command) {
            return Err(WireError::new(
                StatusCode::State,
                "database unavailable: command requires a database",
            ));
        }
        self.handle(command)
    }
}

impl Daemon {
    /// Takes `dispatchMtx_`: one handler at a time, which is what makes the status
    /// sequence a single ordered stream for `StatusWait`.
    fn serialized(&self) -> MutexGuard<'_, ()> {
        self.state
            .dispatch
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    #[must_use]
    pub(crate) fn has_store(&self) -> bool {
        self.store
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .is_some()
    }
}

impl Daemon {
    fn spectrum(&self, bands: u16, backend: Option<&str>) -> Dispatch {
        let count = usize::from(bands.clamp(1, 128));
        match self.core.spectrum_bands(bands, backend.unwrap_or("")) {
            Some(Ok((active, data))) => reply(&kanariv_ipc::Reply::Spectrum {
                active,
                bands: data,
            }),
            Some(Err(msg)) => Err(WireError::new(StatusCode::Internal, msg)),
            None => reply(&kanariv_ipc::Reply::Spectrum {
                active: false,
                bands: vec![0; count],
            }),
        }
    }

    // The routing catch-all below is deliberate: `StatusWait` is served before this match, so
    // every wire command has a home, and a command added later must surface as a fall-through
    // rather than borrow one of the `Unsupported` messages.
    #[allow(clippy::match_wildcard_for_single_variants)]
    fn handle(&self, command: &Command) -> Dispatch {
        match command {
            Command::StatusReq => self.status(""),
            Command::SpectrumReq { bands, backend } => {
                self.spectrum(*bands, backend.as_deref())
            }
            Command::Shutdown => {
                // Teardown happens in the run loop, which observes this flag; notify its
                // condvar so IPC shutdown wakes without waiting for the poll slice.
                self.state
                    .shutdown_requested
                    .store(true, std::sync::atomic::Ordering::Release);
                self.state.shutdown_cv.notify_all();
                reply(&kanariv_ipc::Reply::Empty)
            }
            Command::ConfigGet { .. }
            | Command::ConfigList
            | Command::ConfigSet { .. }
            | Command::ConfigReset { .. }
            | Command::ConfigExport { .. }
            | Command::ConfigImport { .. } => self.config(command),
            Command::VolumeSet {
                level,
                mute,
                delta_pct,
            } => self.volume(*level, *mute, *delta_pct),
            Command::QueueCreate { .. }
            | Command::QueueDelete { .. }
            | Command::QueueSwitch { .. }
            | Command::QueueAdd { .. }
            | Command::QueueAddBatch { .. }
            | Command::QueueRemove { .. }
            | Command::QueueRemoveBatch { .. }
            | Command::QueueMove { .. }
            | Command::QueueClear
            | Command::QueueShuffle { .. }
            | Command::QueueRepeat { .. }
            | Command::PlayFiles { .. } => crate::queues::dispatch(self, command),
            Command::QueueList { .. }
            | Command::QueueQueues
            | Command::LibraryList { .. }
            | Command::LibrarySearch { .. }
            | Command::LibraryStats { .. }
            | Command::PlaylistList
            | Command::PlaylistTracks { .. }
            | Command::HistoryList { .. }
            | Command::BookmarkList { .. }
            | Command::LyricsGet { .. }
            | Command::TagGet { .. }
            | Command::Info => crate::reads::dispatch(self, command),
            Command::HistoryClear
            | Command::BookmarkAdd { .. }
            | Command::BookmarkRemove { .. }
            | Command::LyricsSet { .. }
            | Command::LyricsRemove { .. }
            | Command::TrackRate { .. }
            | Command::LibraryRemove { .. }
            | Command::LibraryMaintenance { .. }
            | Command::Preview { .. } => crate::writes::dispatch(self, command),
            Command::PlaylistCreate { .. }
            | Command::PlaylistAdd { .. }
            | Command::PlaylistDelete { .. }
            | Command::PlaylistRename { .. }
            | Command::PlaylistSave { .. }
            | Command::PlaylistExport { .. }
            | Command::PlaylistImport { .. }
            | Command::PlaylistLoad { .. } => crate::playlists::dispatch(self, command),
            // The transport commands reach the engine when the daemon was started with
            // one; without it they answer the way they did before the bridge existed.
            Command::Play => self.play(),
            Command::Pause => self.transported("", self.core.pause()),
            Command::Resume => self.resume(),
            Command::Restart => self.restart(),
            Command::Stop => self.transported("", self.core.stop()),
            Command::Next => self.transported("", self.core.next()),
            Command::Prev => self.transported("", self.core.prev()),
            Command::QueueJump { track_id } => {
                self.transported("started", self.core.play_track(*track_id))
            }
            Command::Seek { seconds } => self.seek(*seconds),
            Command::SeekBy { delta } => self.seek_by(*delta),
            Command::DeviceList | Command::DeviceSet { .. } | Command::DeviceTest { .. } => {
                self.devices(command)
            }
            // Named rather than left to the fall-through, so a client can tell "this daemon does
            // not do that yet" from a routing bug.
            Command::LibraryScan { .. }
            | Command::LibraryAdd { .. }
            | Command::LibraryAnalyze { .. } => crate::media::dispatch(self, command),
            // The tag writes reach the C++ writer through the bridge, and say so when the
            // daemon was started without one: there is no Rust mirror of TagLib to fall
            // back to, which is exactly what Phase E's `lofty` swap removes.
            Command::TagEdit { .. } | Command::TagBatchEdit { .. } => {
                crate::tags::dispatch(self, command)
            }
            Command::BookmarkGoto { id } => self.bookmark_goto(*id),
            // The catch-all stays even though every current variant is routed above: a command
            // added to the wire must show up as a fall-through rather than silently borrow one of
            // the `Unsupported` messages.
            other => Err(WireError::new(
                StatusCode::Internal,
                format!("dispatch fell through: {other:?}"),
            )),
        }
    }

    /// `dispatch_config.cpp` in full. `logLevel` is canonicalized on write and echoed back, so a
    /// client can tell a change from a no-op; the live logger applies it to its own level too,
    /// which the Rust logger does not have yet.
    fn config(&self, command: &Command) -> Dispatch {
        match command {
            Command::ConfigGet { key } => {
                let value = config::get(&self.config_target(), key)?;
                reply(&kanariv_ipc::Reply::ConfigValue(kanariv_ipc::ConfigValue {
                    key: key.clone(),
                    value,
                }))
            }
            Command::ConfigList => {
                let values = config::list(&self.config_target())?
                    .into_iter()
                    .map(|(key, value)| kanariv_ipc::ConfigValue { key, value })
                    .collect();
                reply(&kanariv_ipc::Reply::ConfigValues(values))
            }
            Command::ConfigSet { key, value } => {
                let is_level = key == "logLevel" || key == "log_level";
                let mut applied = None;
                let stored = if is_level {
                    let Some(level) = config::log_level_value(value) else {
                        return Err(WireError::new(
                            StatusCode::InvalidArg,
                            format!(
                                "invalid logLevel '{value}' (expected trace|debug|info|warn|error or 0-4)"
                            ),
                        ));
                    };
                    applied = Some(level);
                    level.to_string()
                } else {
                    value.clone()
                };
                config::set(&self.config_target(), key, &stored)?;
                // `logLevel` applies live, and the confirmation line is itself subject to
                // the new filter -- at Warn an `info` no longer reaches the file.
                if let Some(level) = applied {
                    let level = crate::log::Level::from_number(level);
                    self.log.set_level(level);
                    self.log.info(&format!("log level set to {}", level.name()));
                }
                reply(&kanariv_ipc::Reply::ConfigValue(kanariv_ipc::ConfigValue {
                    key: key.clone(),
                    value: stored,
                }))
            }
            Command::ConfigReset { key } => {
                let path = self.config_target();
                match key.as_deref() {
                    // The handler rejects an empty key before the store sees it, so `config reset
                    // --key ""` never touches the file. `config::delete` checks it too, because
                    // `configDeleteRaw` does.
                    Some("") => Err(WireError::new(StatusCode::InvalidArg, "empty key")),
                    Some(key) => {
                        config::delete(&path, key)?;
                        reply(&kanariv_ipc::Reply::Empty)
                    }
                    // No key at all is the whole file: removed, not emptied, so the next read
                    // falls back to the compiled defaults the way an absent file does.
                    None => {
                        config::reset_all(&path)?;
                        reply(&kanariv_ipc::Reply::Empty)
                    }
                }
            }
            Command::ConfigExport { path } => {
                let src = self.config_target();
                if !src.try_exists().unwrap_or(false) {
                    return Err(WireError::new(StatusCode::NotFound, "config not found"));
                }
                std::fs::copy(&src, path)
                    .map_err(|err| WireError::new(StatusCode::Io, err.to_string()))?;
                reply(&kanariv_ipc::Reply::Empty)
            }
            Command::ConfigImport { path } => {
                let dst = self.config_target();
                let src = std::path::Path::new(path);
                if !src.try_exists().unwrap_or(false) {
                    return Err(WireError::new(
                        StatusCode::NotFound,
                        "import path not found",
                    ));
                }
                let bytes = std::fs::read(src)
                    .map_err(|_| WireError::new(StatusCode::Io, "import file unreadable"))?;
                // Invalid UTF-8 is a corrupt import, not a lossy one: the C++ hands the raw bytes
                // to the parser, which rejects them.
                let text = String::from_utf8(bytes)
                    .map_err(|_| WireError::new(StatusCode::Corrupt, "import is not valid JSON"))?;
                validate_import(&text)?;
                if let Some(parent) = dst.parent().filter(|parent| !parent.as_os_str().is_empty()) {
                    let _ = std::fs::create_dir_all(parent);
                }
                std::fs::copy(src, &dst)
                    .map_err(|err| WireError::new(StatusCode::Io, err.to_string()))?;
                reply(&kanariv_ipc::Reply::Empty)
            }
            other => Err(WireError::new(
                StatusCode::Unsupported,
                format!("unsupported command: {other:?}"),
            )),
        }
    }

    /// `dispatch_config.cpp`'s device family: enumeration and output stay behind the
    /// bridge, while reference matching and the two persisted keys stay here.
    fn devices(&self, command: &Command) -> Dispatch {
        match command {
            Command::DeviceList => {
                let devices = self.core.list_devices().ok_or_else(unsupported_device)??;
                reply(&kanariv_ipc::Reply::Devices(devices))
            }
            Command::DeviceSet { id } => {
                let devices = self.core.list_devices().ok_or_else(unsupported_device)??;
                let index = self.core.legacy_device_index(id);
                let Some(device) = match_device(&devices, id, index) else {
                    return Err(WireError::new(
                        StatusCode::NotFound,
                        format!("device not found: {id}"),
                    ));
                };
                let path = self.config_target();
                config::set(&path, "device", &device.id)?;
                config::set(&path, "deviceName", &device.name)?;
                reply(&kanariv_ipc::Reply::Empty)
            }
            Command::DeviceTest { id, tone } => {
                let test_id = match id {
                    Some(id) => id.clone(),
                    None => config::get(&self.config_target(), "device")
                        .unwrap_or_else(|_| "auto".to_string()),
                };
                let devices = self.core.list_devices().ok_or_else(unsupported_device)??;
                let index = self.core.legacy_device_index(&test_id);
                if test_id != "auto" && match_device(&devices, &test_id, index).is_none() {
                    return Err(WireError::new(
                        StatusCode::NotFound,
                        format!("device not found: {test_id}"),
                    ));
                }
                if *tone {
                    self.core
                        .test_device(&test_id, true)
                        .ok_or_else(unsupported_device)??;
                }
                reply(&kanariv_ipc::Reply::Empty)
            }
            other => unreachable!("device dispatch got an unowned command: {other:?}"),
        }
    }

    /// `service_paths.cpp`'s `resolveConfigPath`, which every config handler calls before it
    /// touches a file: an unset path lands next to the database, and a database with no directory
    /// of its own falls back to the temp directory.
    fn config_target(&self) -> std::path::PathBuf {
        if !self.options.config_path.as_os_str().is_empty() {
            return self.options.config_path.clone();
        }
        if !self.options.db_path.as_os_str().is_empty() {
            if let Some(parent) = self
                .options
                .db_path
                .parent()
                .filter(|parent| !parent.as_os_str().is_empty())
            {
                return parent.join("config.json");
            }
        }
        std::env::temp_dir().join("kanariv").join("config.json")
    }

    /// `dispatch_playback.cpp`'s volume handler. `level` arrives as a percent on the
    /// wire (`kanariv volume 40` sends `40.0`) and is clamped, not rejected; only a
    /// non-finite level is an argument error. Absolute zero mutes and remembers the
    /// restore level, any other target *becomes* the restore level, and an un-mute
    /// restores it only when the engine is actually at zero and nothing else set a
    /// target. `cur` is read once, as in the C++, so a combined command applies its
    /// delta against the same starting point. A command that carries no target at
    /// all (`kanariv volume` with no argument) is a read: it answers the current
    /// volume and does not bump the status sequence.
    /// The arithmetic stays in `f32` because the C++ engine's volume is a float and
    /// the wire widens it to a double; doing it in `f64` would answer `0.4` where the
    /// C++ answers `0.4000000059604645`.
    fn volume(&self, level: Option<f32>, mute: Option<bool>, delta_pct: Option<i32>) -> Dispatch {
        let (cur, mut pre_mute) = {
            let playback = self
                .state
                .playback
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            (playback.volume, playback.pre_mute_volume)
        };
        let mut target = cur;
        let mut has_target = false;
        if let Some(percent) = level {
            if !percent.is_finite() {
                return Err(WireError::new(
                    StatusCode::InvalidArg,
                    "volume: invalid level",
                ));
            }
            let fraction = percent.clamp(0.0, 100.0) / 100.0;
            target = Self::next_mute_bookkeeping(&mut pre_mute, cur, fraction);
            has_target = true;
        }
        if let Some(delta) = delta_pct {
            // The engine's percent is a float, exactly as `static_cast<float>(d)`
            // makes it in the C++; a delta of 100 is the whole range, so the loss is
            // unreachable for anything the CLI accepts.
            #[allow(clippy::cast_precision_loss)]
            let percent = (cur * 100.0 + delta as f32).clamp(0.0, 100.0) / 100.0;
            target = Self::next_mute_bookkeeping(&mut pre_mute, cur, percent);
            has_target = true;
        }
        if let Some(muted) = mute {
            if muted {
                target = Self::next_mute_bookkeeping(&mut pre_mute, cur, 0.0);
                has_target = true;
            } else if cur == 0.0 && !has_target {
                target = pre_mute;
                has_target = true;
            }
        }
        if has_target {
            // Apply core updates before committing the mirror so engine failures never
            // leave the in-memory `Playback` mirror out of sync.
            applied(self.core.set_volume(target))?;
            applied(self.core.set_pre_mute_volume(pre_mute))?;
            {
                let mut playback = self
                    .state
                    .playback
                    .lock()
                    .unwrap_or_else(std::sync::PoisonError::into_inner);
                playback.volume = target;
                playback.pre_mute_volume = pre_mute;
            }
            self.sync_playback();
            self.state.note_changed();
        }
        // `setVolume`'s M-3 throttle: a drag emits dozens of sets a second and each one
        // would rewrite the sidecar, so at most one per interval claims the window. The
        // volume is already current in memory, so a skipped save is simply picked up by
        // the next one -- and by the shutdown save, which always writes.
        if has_target
            && self.has_store()
            && crate::engine_state::claim_volume_save(
                &self.last_volume_save,
                crate::engine_state::now_ms(),
            )
        {
            let frozen = self.state.snapshot();
            self.persist_engine_state(crate::engine_state::frozen_position_ms(&frozen));
        }
        let snapshot = self.state.snapshot();
        reply(&kanariv_ipc::Reply::VolumeInfo {
            vol: snapshot.volume,
            muted: snapshot.muted(),
        })
    }

    /// The C++'s restore-level rule for one candidate target: zero mutes and keeps
    /// the level it displaced, anything else is worth restoring later.
    fn next_mute_bookkeeping(pre_mute_volume: &mut f32, cur: f32, target: f32) -> f32 {
        if target <= 0.0 {
            if cur > 0.0 {
                *pre_mute_volume = cur;
            }
            return 0.0;
        }
        *pre_mute_volume = target;
        target
    }
}

/// The engine's answer to one transport call, or the reason there is no engine.
fn answered(answer: Option<crate::core::Call>) -> Result<(), WireError> {
    match answer {
        None => Err(unsupported_engine()),
        Some(result) => result,
    }
}

/// The same for a command the mirror can answer on its own. Volume was ported before the
/// bridge existed, so a daemon without a core keeps applying it locally rather than
/// borrowing the transport's `Unsupported`; with a core the engine's verdict is the one
/// that counts.
fn applied(answer: Option<crate::core::Call>) -> Result<(), WireError> {
    match answer {
        None | Some(Ok(())) => Ok(()),
        Some(Err(error)) => Err(error),
    }
}

/// Opaque id first, then a nonempty exact display name, then the bridged legacy index.
fn match_device<'a>(
    devices: &'a [DeviceInfo],
    key: &str,
    legacy_index: Option<u32>,
) -> Option<&'a DeviceInfo> {
    if let Some(device) = devices.iter().find(|device| device.id == key) {
        return Some(device);
    }
    if !key.is_empty() {
        if let Some(device) = devices.iter().find(|device| device.name == key) {
            return Some(device);
        }
    }
    legacy_index.and_then(|index| devices.get(usize::try_from(index).ok()?))
}

/// The answer the device family gives when no bridge host was built or attached.
pub(crate) fn unsupported_device() -> WireError {
    WireError::new(
        StatusCode::Unsupported,
        "audio engine unavailable: device control requires the core bridge",
    )
}

/// The answer a transport command gives when the daemon runs without an attached
/// core. Kept as one message so a client can tell "no engine here" from a routing
/// bug, which is the fall-through's job.
pub(crate) fn unsupported_engine() -> WireError {
    WireError::new(
        StatusCode::Unsupported,
        "audio engine unavailable: daemon started without the engine",
    )
}

/// `dispatch_config.cpp`'s import gate, which runs on the file's *contents* before the live
/// config is touched: syntax, object shape, then the type of each key the loader reads. Unknown
/// keys pass, which is what lets a newer build's config import here, and a `logLevel` name is
/// tolerated because `loadConfig` canonicalizes it -- garbage is not.
fn validate_import(text: &str) -> Result<(), WireError> {
    let Ok(parsed) = serde_json::from_str::<serde_json::Value>(text) else {
        return Err(WireError::new(
            StatusCode::Corrupt,
            "import is not valid JSON",
        ));
    };
    let Some(object) = parsed.as_object() else {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "import must be a JSON object",
        ));
    };
    for key in ["dbPath", "device", "deviceName", "socketPath", "db_path"] {
        if matches!(object.get(key), Some(value) if !value.is_string()) {
            return Err(WireError::new(
                StatusCode::InvalidArg,
                format!("import key '{key}' must be a string"),
            ));
        }
    }
    for key in ["logLevel", "log_level"] {
        let Some(value) = object.get(key) else {
            continue;
        };
        if value.is_null() || value.is_number() {
            continue;
        }
        if value
            .as_str()
            .is_some_and(|name| config::log_level_value(name).is_some())
        {
            continue;
        }
        return Err(WireError::new(
            StatusCode::InvalidArg,
            format!("import key '{key}' must be a number or level name"),
        ));
    }
    Ok(())
}

/// `commandRunsWithoutDatabase`, spelled out so a Rust-only match arm cannot
/// quietly widen the set.
#[must_use]
pub fn runs_without_database(command: &Command) -> bool {
    matches!(
        command,
        Command::Play
            | Command::Pause
            | Command::Resume
            | Command::Restart
            | Command::Stop
            | Command::Next
            | Command::Prev
            | Command::Seek { .. }
            | Command::SeekBy { .. }
            | Command::VolumeSet { .. }
            | Command::StatusReq
            | Command::StatusWait { .. }
            | Command::Shutdown
            | Command::ConfigGet { .. }
            | Command::ConfigList
            | Command::ConfigSet { .. }
            | Command::ConfigExport { .. }
            | Command::ConfigImport { .. }
            | Command::ConfigReset { .. }
            | Command::DeviceList
            | Command::DeviceSet { .. }
            | Command::DeviceTest { .. }
    )
}

#[cfg(test)]
mod tests {
    use std::fs;

    use crate::Options;
    use kanariv_ipc::{Payload, PlaybackState, Reply, Service};

    use super::*;

    fn decode(value: &serde_json::Value) -> Reply {
        Payload::from_json(value).expect("payload").reply
    }

    /// Float volumes round-trip through `f32` division, so compare with the width of
    /// a percent rather than bit-exactly.
    fn near(vol: f32, want: f32) -> bool {
        (f64::from(vol) - f64::from(want)).abs() < 1e-6
    }

    /// Each test gets its own root: the runners share a process, and a root two tests
    /// clear at once races on Windows (`create_dir_all` returning `AlreadyExists`).
    fn temp_root(tag: &str) -> std::path::PathBuf {
        static SERIAL: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let serial = SERIAL.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let root = std::env::temp_dir().join(format!(
            "kanariv-dispatch-{tag}-{}-{serial}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root).expect("root");
        root
    }

    fn options_at(root: &std::path::Path) -> Options {
        Options {
            db_path: root.join("library.db"),
            socket_path: String::new(),
            pid_path: root.join("kanariv.pid"),
            lock_path: root.join("kanariv.lock"),
            config_path: root.join("config.json"),
            version: "2.0.0".to_string(),
            repeat_default: kanariv_ipc::model::RepeatMode::Off,
            log_level: 2,
        }
    }

    fn daemon() -> Daemon {
        Daemon::new(options_at(&temp_root("state")), None)
    }

    /// A daemon with a library attached, which is the only mode that persists the
    /// engine record. Returns its root so a test can read the sidecar back or restart
    /// the daemon on it.
    fn stored_daemon(tag: &str) -> (std::path::PathBuf, Daemon) {
        let root = temp_root(tag);
        let daemon = Daemon::new(
            options_at(&root),
            Some(Store::open_in_memory().expect("store")),
        );
        (root, daemon)
    }

    fn sidecar(root: &std::path::Path) -> std::path::PathBuf {
        // Spelled out rather than asked of the store, so a suffix rule that drifts from
        // the C++ (`dbPath + ".state.json"`) fails here instead of matching itself.
        root.join("library.db.state.json")
    }

    #[test]
    fn a_volume_change_persists_the_engine_record() {
        let (root, daemon) = stored_daemon("sidecar");
        volume_of(&daemon, Some(40.0), None, None);
        let text = fs::read_to_string(sidecar(&root)).expect("the sidecar is written");
        assert!(
            text.starts_with("{\n  \"version\": 1,\n  \"queue_name\": \"default\","),
            "{text}"
        );
        assert!(
            text.contains("\"volume\": 0.4000000059604645,")
                && text.contains("\"pre_mute_volume\":"),
            "an f32 volume widens exactly as the C++ writes it: {text}"
        );
        assert!(text.contains("\"shuffle_perm\": [],"), "{text}");
        assert!(text.ends_with("  \"position_ms\": 0\n}\n"), "{text}");
    }

    #[test]
    fn a_volume_drag_persists_at_most_once_a_second() {
        let (root, daemon) = stored_daemon("throttle");
        volume_of(&daemon, Some(40.0), None, None);
        let first = fs::read_to_string(sidecar(&root)).expect("first save");
        volume_of(&daemon, Some(60.0), None, None);
        assert_eq!(
            fs::read_to_string(sidecar(&root)).expect("second save"),
            first,
            "inside the window the file is left alone"
        );
        let (vol, _, _) = volume_of(&daemon, None, None, None);
        assert!(near(vol, 0.6), "only the write is throttled, not the state");
    }

    #[test]
    fn a_restarted_daemon_reads_its_volume_from_the_record() {
        let (root, first) = stored_daemon("restart");
        volume_of(&first, Some(40.0), None, None);
        drop(first);
        let second = Daemon::new(
            options_at(&root),
            Some(Store::open_in_memory().expect("store")),
        );
        let (vol, muted, _) = volume_of(&second, None, None, None);
        assert!(
            near(vol, 0.4),
            "the record outranks the configured initial volume"
        );
        assert!(!muted);
    }

    #[test]
    fn a_storage_less_daemon_persists_nothing() {
        let root = temp_root("nostore");
        let mut opts = options_at(&root);
        opts.db_path = std::path::PathBuf::new();
        let daemon = Daemon::new(opts, None);
        let err = daemon
            .dispatch(&Command::VolumeSet {
                level: Some(40.0),
                mute: None,
                delta_pct: None,
            })
            .expect_err("attach requires a database path");
        assert_eq!(err.code, kanariv_ipc::StatusCode::InvalidArg);
        assert!(
            !sidecar(&root).exists(),
            "loadState needs a database, so the C++ writes no record without one"
        );
    }

    fn volume_of(
        daemon: &Daemon,
        level: Option<f32>,
        mute: Option<bool>,
        delta: Option<i32>,
    ) -> (f32, bool, u64) {
        let before = daemon
            .state()
            .sequence
            .load(std::sync::atomic::Ordering::Acquire);
        let reply = daemon
            .dispatch(&Command::VolumeSet {
                level,
                mute,
                delta_pct: delta,
            })
            .expect("volume answers");
        match decode(&reply) {
            Reply::VolumeInfo { vol, muted } => {
                let after = daemon
                    .state()
                    .sequence
                    .load(std::sync::atomic::Ordering::Acquire);
                (vol, muted, after - before)
            }
            other => panic!("expected a volume, got {other:?}"),
        }
    }

    /// A bare `volume` is the read the CLI's no-argument form sends: it answers the
    /// current level and leaves the change counter alone, so a poller does not wake
    /// every `StatusWait` on the pipe.
    #[test]
    fn a_volume_command_with_no_target_is_a_read() {
        let daemon = daemon();
        let (vol, muted, bumped) = volume_of(&daemon, None, None, None);
        assert!(near(vol, 1.0));
        assert!(!muted);
        assert_eq!(bumped, 0, "a read must not bump the status sequence");
    }

    /// `level` is a percent on the wire, so 40 becomes 0.4, and a level out of the
    /// CLI's range is clamped rather than refused.
    #[test]
    fn a_level_is_a_percent_and_clamps() {
        let daemon = daemon();
        let (vol, _, bumped) = volume_of(&daemon, Some(40.0), None, None);
        assert!(near(vol, 0.4));
        assert_eq!(bumped, 1);
        let (vol, muted, _) = volume_of(&daemon, Some(400.0), None, None);
        assert!(near(vol, 1.0));
        assert!(!muted);
        let (vol, muted, _) = volume_of(&daemon, Some(0.0), None, None);
        assert!(muted, "absolute zero is mute");
        assert!(near(vol, 0.0));
    }

    /// Every non-zero target becomes the restore level, so an unmute returns to the
    /// level the mute displaced -- the last one, not the first.
    #[test]
    fn a_mute_round_trips_through_the_restore_level() {
        let daemon = daemon();
        volume_of(&daemon, Some(40.0), None, None);
        volume_of(&daemon, Some(60.0), None, None);
        let (vol, muted, _) = volume_of(&daemon, None, Some(true), None);
        assert!(near(vol, 0.0) && muted);
        let (vol, muted, bumped) = volume_of(&daemon, None, Some(false), None);
        assert!(near(vol, 0.6) && !muted);
        assert_eq!(bumped, 1, "a restore is a change");
    }

    #[test]
    fn a_delta_is_a_percentage_of_full_scale() {
        let daemon = daemon();
        volume_of(&daemon, Some(40.0), None, None);
        let (vol, _, _) = volume_of(&daemon, None, None, Some(10));
        assert!(near(vol, 0.5));
        let (vol, muted, _) = volume_of(&daemon, None, None, Some(-60));
        assert!(near(vol, 0.0) && muted, "the floor is mute");
        let (vol, _, _) = volume_of(&daemon, None, Some(false), None);
        assert!(near(vol, 0.5), "50% was the last non-zero target");
    }

    /// An un-mute at a non-zero level is a no-op that still answers, exactly as the
    /// C++'s `cur == 0.0f` gate does.
    #[test]
    fn unmuting_an_unmuted_engine_changes_nothing() {
        let daemon = daemon();
        let (vol, muted, bumped) = volume_of(&daemon, None, Some(false), None);
        assert!(near(vol, 1.0));
        assert!(!muted);
        assert_eq!(bumped, 0);
    }

    #[test]
    fn a_non_finite_level_is_rejected() {
        let daemon = daemon();
        let err = daemon
            .dispatch(&Command::VolumeSet {
                level: Some(f32::NAN),
                mute: None,
                delta_pct: None,
            })
            .expect_err("nan is not a level");
        assert_eq!(err.code, StatusCode::InvalidArg);
        assert_eq!(err.message, "volume: invalid level");
    }

    #[test]
    fn the_shutting_down_gate_precedes_everything() {
        let daemon = daemon();
        daemon
            .state()
            .shutting_down
            .store(true, std::sync::atomic::Ordering::Release);
        let err = daemon
            .dispatch(&Command::StatusReq)
            .expect_err("shutdown answers state");
        assert_eq!(err.code, StatusCode::State);
        assert_eq!(err.message, "service is shutting down");
    }

    /// `S5`'s read side: `status` carries the snapshot without moving the counter,
    /// and a `Stopped` daemon carries no transition word.
    #[test]
    fn a_status_read_leaves_the_sequence_alone() {
        let daemon = daemon();
        let reply = daemon.dispatch(&Command::StatusReq).expect("status");
        let status = match decode(&reply) {
            Reply::Status(status) => status,
            other => panic!("expected a status, got {other:?}"),
        };
        assert_eq!(status.state, PlaybackState::Stopped);
        assert_eq!(status.transition, "");
        assert_eq!(
            daemon
                .state()
                .sequence
                .load(std::sync::atomic::Ordering::Acquire),
            0
        );
    }

    /// `ConfigReset` has three shapes: one key out of the file, the file gone, and an empty key
    /// rejected before either.
    #[test]
    fn reset_takes_one_key_the_whole_file_or_nothing_at_all() {
        let root = temp_root("config-reset");
        let daemon = Daemon::new(options_at(&root), None);
        fs::write(
            root.join("config.json"),
            "{\n  \"theme\": \"dark\",\n  \"volume\": 0.8,\n  \"device\": \"speakers\"\n}",
        )
        .expect("seed");

        daemon
            .dispatch(&Command::ConfigReset {
                key: Some("volume".to_string()),
            })
            .expect("reset one");
        // The C++'s `erase` plus `dump(2)`: the survivors keep their order, and there is no
        // trailing newline.
        assert_eq!(
            fs::read_to_string(root.join("config.json")).expect("read"),
            "{\n  \"theme\": \"dark\",\n  \"device\": \"speakers\"\n}"
        );

        let err = daemon
            .dispatch(&Command::ConfigReset {
                key: Some("volume".to_string()),
            })
            .expect_err("gone already");
        assert_eq!(err.code, StatusCode::NotFound);
        assert_eq!(err.message, "key not found: volume");

        let err = daemon
            .dispatch(&Command::ConfigReset {
                key: Some(String::new()),
            })
            .expect_err("empty key");
        assert_eq!(err.code, StatusCode::InvalidArg);
        assert_eq!(err.message, "empty key");
        assert!(
            root.join("config.json").exists(),
            "rejected before the file"
        );

        daemon
            .dispatch(&Command::ConfigReset { key: None })
            .expect("reset all");
        assert!(
            !root.join("config.json").exists(),
            "removed, not emptied: an empty file is a corrupt read, a missing one is defaults"
        );
        daemon
            .dispatch(&Command::ConfigReset { key: None })
            .expect("resetting nothing succeeds");
    }

    /// `ConfigExport` and `ConfigImport` are file moves around the same resolved path, and the
    /// import gate runs on the contents before the live config is touched.
    #[test]
    fn export_and_import_round_trip_and_import_validates_before_it_copies() {
        let root = temp_root("config-transfer");
        let daemon = Daemon::new(options_at(&root), None);
        fs::write(root.join("config.json"), "{\n  \"theme\": \"dark\"\n}").expect("seed");

        let err = daemon
            .dispatch(&Command::ConfigExport {
                path: String::new(),
            })
            .expect_err("nowhere to write");
        assert_eq!(err.code, StatusCode::Io);

        let exported = root.join("out.json");
        daemon
            .dispatch(&Command::ConfigExport {
                path: exported.to_string_lossy().into_owned(),
            })
            .expect("export");
        assert_eq!(
            fs::read_to_string(&exported).expect("exported"),
            "{\n  \"theme\": \"dark\"\n}"
        );

        for (body, message) in [
            ("{not json", "import is not valid JSON"),
            ("[1,2]", "import must be a JSON object"),
            (r#"{"dbPath": 5}"#, "import key 'dbPath' must be a string"),
            (
                r#"{"socketPath": null}"#,
                "import key 'socketPath' must be a string",
            ),
            (
                r#"{"logLevel": true}"#,
                "import key 'logLevel' must be a number or level name",
            ),
            (
                r#"{"log_level": "loud"}"#,
                "import key 'log_level' must be a number or level name",
            ),
        ] {
            let bad = root.join("bad.json");
            fs::write(&bad, body).expect("bad import");
            let err = daemon
                .dispatch(&Command::ConfigImport {
                    path: bad.to_string_lossy().into_owned(),
                })
                .expect_err(body);
            assert_eq!(err.message, message, "{body}");
            assert_eq!(
                fs::read_to_string(root.join("config.json")).expect("untouched"),
                "{\n  \"theme\": \"dark\"\n}",
                "a rejected import leaves the live config alone"
            );
        }

        // A number, a null or a level name all pass, and an unknown key is ignored.
        let good = root.join("good.json");
        fs::write(
            &good,
            r#"{"logLevel":"warn","dbPath":"library.db","theme":"light","newer":"ignored"}"#,
        )
        .expect("good import");
        daemon
            .dispatch(&Command::ConfigImport {
                path: good.to_string_lossy().into_owned(),
            })
            .expect("import");
        let imported = daemon
            .dispatch(&Command::ConfigGet {
                key: "theme".to_string(),
            })
            .expect("get");
        assert!(
            matches!(decode(&imported), Reply::ConfigValue(kanariv_ipc::ConfigValue {
                ref key,
                ref value,
            }) if key == "theme" && value == "light"),
            "the live config is the imported file, and the unknown key rode along"
        );
        let path_value = daemon
            .dispatch(&Command::ConfigGet {
                key: "dbPath".to_string(),
            })
            .expect("number");
        assert!(matches!(
            decode(&path_value),
            Reply::ConfigValue(kanariv_ipc::ConfigValue { ref value, .. })
                if value == "library.db"
        ));
    }

    #[test]
    fn device_matching_prefers_id_then_name_then_the_bridged_index() {
        let devices = vec![
            DeviceInfo {
                id: "0".to_string(),
                name: "Named".to_string(),
                is_default: false,
            },
            DeviceInfo {
                id: "opaque".to_string(),
                name: "0".to_string(),
                is_default: true,
            },
            DeviceInfo {
                id: "named-one".to_string(),
                name: "1".to_string(),
                is_default: false,
            },
        ];
        let by_id = match_device(&devices, "0", Some(0)).expect("id wins over index");
        assert_eq!(by_id.id, "0");
        let by_name = match_device(&devices, "Named", Some(1)).expect("exact name");
        assert_eq!(by_name.id, "0");
        let numeric_name = match_device(&devices, "1", Some(0)).expect("name wins over index");
        assert_eq!(numeric_name.id, "named-one");
        let by_index = match_device(&devices, "2", Some(1)).expect("legacy index");
        assert_eq!(by_index.id, "opaque");
        assert!(match_device(&devices, "", None).is_none());
        assert!(match_device(&devices, "3", Some(3)).is_none());

        let empty_id = [DeviceInfo {
            id: String::new(),
            name: "not-the-key".to_string(),
            is_default: false,
        }];
        assert_eq!(
            match_device(&empty_id, "", None)
                .expect("an empty id still matches")
                .id,
            ""
        );
    }

    /// `resolveConfigPath`: an unset config path follows the database, and a database with no
    /// directory of its own falls back to the temp directory.
    #[test]
    fn an_unset_config_path_resolves_the_way_the_service_does() {
        let root = temp_root("config-resolve");
        let mut options = options_at(&root);
        options.config_path = std::path::PathBuf::new();
        options.db_path = root.join("library.db");
        let daemon = Daemon::new(options, None);
        assert_eq!(
            daemon.config_target(),
            root.join("config.json"),
            "next to the database"
        );

        let mut options = options_at(&root);
        options.config_path = std::path::PathBuf::new();
        options.db_path = std::path::PathBuf::from("library.db");
        let daemon = Daemon::new(options, None);
        assert_eq!(
            daemon.config_target(),
            std::env::temp_dir().join("kanariv").join("config.json"),
            "a bare file name has no parent to sit beside"
        );
    }
}
