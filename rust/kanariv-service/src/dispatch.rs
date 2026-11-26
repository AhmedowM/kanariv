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

use std::sync::atomic::AtomicU64;
use std::sync::{Mutex, MutexGuard};

use kanariv_db::{StateStore, Store};
use kanariv_ipc::{Command, Dispatch, Status, StatusCode, WireError};

use crate::config;
use crate::state::{Playback, State};
use crate::Options;

/// A typed result to the reply's `result` object. Every kind this daemon answers
/// is fully modelled, so a `None` here is a codec bug rather than bad input.
pub(crate) fn reply(value: &kanariv_ipc::Reply) -> Dispatch {
    serialize_reply(value)
        .ok_or_else(|| WireError::new(StatusCode::Internal, "result did not serialize"))
}

use kanariv_ipc::serialize::result as serialize_reply;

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
    /// `lastVolSaveMs_`, so a volume drag persists at most once a second.
    last_volume_save: AtomicU64,
}

impl Daemon {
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
        Self {
            options,
            state: State::new(playback),
            store: Mutex::new(store),
            sidecar,
            last_volume_save: AtomicU64::new(0),
        }
    }

    /// `saveStateBestEffort`: the sidecar write nothing else depends on. A failure is
    /// swallowed here exactly as the C++ swallows it behind a log line.
    pub(crate) fn persist_engine_state(&self, position_ms: i64) {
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
        let state = crate::engine_state::snapshot(playback, Some(store), position_ms);
        self.sidecar.save(&state).map_err(crate::reads::db_error)
    }

    #[must_use]
    pub fn state(&self) -> &State {
        &self.state
    }

    #[must_use]
    pub fn options(&self) -> &Options {
        &self.options
    }

    /// The attached store, or the C++'s storage-less `S4` answer.
    pub(crate) fn store(&self) -> Result<MutexGuard<'_, Option<Store>>, WireError> {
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
        Ok(guard)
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
            let budget = std::time::Duration::from_millis(u64::try_from(*timeout_ms).unwrap_or(0));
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
    // The routing catch-all below is deliberate: `StatusWait` is served before this match, so
    // every wire command has a home, and a command added later must surface as a fall-through
    // rather than borrow one of the `Unsupported` messages.
    #[allow(clippy::match_wildcard_for_single_variants)]
    fn handle(&self, command: &Command) -> Dispatch {
        match command {
            Command::StatusReq => self.status(""),
            Command::Shutdown => {
                // Teardown happens in the run loop, which observes this flag; the
                // reply itself is a plain acknowledgement.
                self.state
                    .shutdown_requested
                    .store(true, std::sync::atomic::Ordering::Release);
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
            | Command::QueueRepeat { .. } => crate::queues::dispatch(self, command),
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
            | Command::Preview { .. } => crate::writes::dispatch(self, command),
            Command::PlaylistCreate { .. }
            | Command::PlaylistAdd { .. }
            | Command::PlaylistDelete { .. }
            | Command::PlaylistRename { .. }
            | Command::PlaylistSave { .. }
            | Command::PlaylistExport { .. }
            | Command::PlaylistImport { .. }
            | Command::PlaylistLoad { .. } => crate::playlists::dispatch(self, command),
            // In `commandRunsWithoutDatabase` but still engine-dependent.
            Command::Play
            | Command::Pause
            | Command::Resume
            | Command::Restart
            | Command::Stop
            | Command::Next
            | Command::Prev
            | Command::Seek { .. }
            | Command::SeekBy { .. }
            | Command::DeviceList
            | Command::DeviceSet { .. }
            | Command::DeviceTest { .. } => Err(WireError::new(
                StatusCode::Unsupported,
                "not ported yet: this daemon answers without the engine",
            )),
            // Named rather than left to the fall-through, so a client can tell "this daemon does
            // not do that yet" from a routing bug, and so `library add` -- which the C++ CLI sends
            // on behalf of `playlist add <path>` -- says which phase owns it.
            Command::LibraryScan { .. }
            | Command::LibraryAnalyze { .. }
            | Command::LibraryAdd { .. }
            | Command::LibraryMaintenance { .. }
            | Command::PlayFiles { .. } => Err(WireError::new(
                StatusCode::Unsupported,
                "not ported yet: this command needs the media layer",
            )),
            Command::TagEdit { .. } | Command::TagBatchEdit { .. } => Err(WireError::new(
                StatusCode::Unsupported,
                "not ported yet: this command needs the tag writer",
            )),
            Command::BookmarkGoto { .. } => Err(WireError::new(
                StatusCode::Unsupported,
                "not ported yet: bookmark goto needs the engine",
            )),
            // The catch-all stays even though every current variant is routed above: a command
            // added to the wire must show up as a fall-through rather than silently borrow one of
            // the `Unsupported` messages.
            other => Err(WireError::new(
                StatusCode::Internal,
                format!("dispatch fell through: {other:?}"),
            )),
        }
    }

    /// `dispatch_config.cpp`. `logLevel` is canonicalized on write and echoed back, so a client
    /// can tell a change from a no-op; the live logger applies it to its own level too, which the
    /// Rust logger does not have yet. Reset, export and import are raw-store work that
    /// `crate::config` can already do but these handlers do not yet wrap.
    fn config(&self, command: &Command) -> Dispatch {
        match command {
            Command::ConfigGet { key } => {
                let value = config::get(&self.options.config_path, key)?;
                reply(&kanariv_ipc::Reply::ConfigValue(kanariv_ipc::ConfigValue {
                    key: key.clone(),
                    value,
                }))
            }
            Command::ConfigList => {
                let values = config::list(&self.options.config_path)?
                    .into_iter()
                    .map(|(key, value)| kanariv_ipc::ConfigValue { key, value })
                    .collect();
                reply(&kanariv_ipc::Reply::ConfigValues(values))
            }
            Command::ConfigSet { key, value } => {
                let is_level = key == "logLevel" || key == "log_level";
                let stored = if is_level {
                    let Some(level) = config::log_level_value(value) else {
                        return Err(WireError::new(
                            StatusCode::InvalidArg,
                            format!(
                                "invalid logLevel '{value}' (expected trace|debug|info|warn|error or 0-4)"
                            ),
                        ));
                    };
                    level.to_string()
                } else {
                    value.clone()
                };
                config::set(&self.options.config_path, key, &stored)?;
                reply(&kanariv_ipc::Reply::ConfigValue(kanariv_ipc::ConfigValue {
                    key: key.clone(),
                    value: stored,
                }))
            }
            other => Err(WireError::new(
                StatusCode::Unsupported,
                format!("not ported yet: {other:?}"),
            )),
        }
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
        let mut playback = self
            .state
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        let cur = playback.volume;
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
            target = Self::apply_mute_bookkeeping(&mut playback, cur, fraction);
            has_target = true;
        }
        if let Some(delta) = delta_pct {
            // The engine's percent is a float, exactly as `static_cast<float>(d)`
            // makes it in the C++; a delta of 100 is the whole range, so the loss is
            // unreachable for anything the CLI accepts.
            #[allow(clippy::cast_precision_loss)]
            let percent = (cur * 100.0 + delta as f32).clamp(0.0, 100.0) / 100.0;
            target = Self::apply_mute_bookkeeping(&mut playback, cur, percent);
            has_target = true;
        }
        if let Some(muted) = mute {
            if muted {
                target = Self::apply_mute_bookkeeping(&mut playback, cur, 0.0);
                has_target = true;
            } else if cur == 0.0 && !has_target {
                target = playback.pre_mute_volume;
                has_target = true;
            }
        }
        if has_target {
            playback.volume = target;
        }
        drop(playback);
        if has_target {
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
    fn apply_mute_bookkeeping(playback: &mut Playback, cur: f32, target: f32) -> f32 {
        if target <= 0.0 {
            if cur > 0.0 {
                playback.pre_mute_volume = cur;
            }
            return 0.0;
        }
        playback.pre_mute_volume = target;
        target
    }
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
                && text.contains("\"pre_mute_volume\": 0.4000000059604645,"),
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
        let daemon = Daemon::new(options_at(&root), None);
        volume_of(&daemon, Some(40.0), None, None);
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
}
