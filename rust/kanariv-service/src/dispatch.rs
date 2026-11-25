//! `Service::Impl::dispatch` for the subset that is ported so far.
//!
//! The C++ checks in this order, and the order is the contract:
//! 1. `shuttingDown_` first -- every command then answers `State` with
//!    "service is shutting down", including one that arrived before the shutdown
//!    but was not dispatched yet.
//! 2. `commandRunsWithoutDatabase` -- anything outside that list answers `State`
//!    with "database unavailable: command requires a database".
//! 3. the handler itself.
//!
//! This daemon has no database attached yet, so rule 2 is what a client hears for
//! every queue, library, playlist, tag, history, bookmark and lyrics command. That
//! is the same reply the C++ gives in its storage-less mode (`S4`), which keeps the
//! transcript honest while the read commands are still being ported.

use kanariv_ipc::{Command, Dispatch, Status, StatusCode, WireError};

use crate::config;
use crate::state::{Playback, State};
use crate::Options;

/// A typed result to the reply's `result` object. Every kind this daemon answers
/// is fully modelled, so a `None` here is a codec bug rather than bad input.
fn reply(value: &kanariv_ipc::Reply) -> Dispatch {
    serialize_reply(value)
        .ok_or_else(|| WireError::new(StatusCode::Internal, "result did not serialize"))
}

use kanariv_ipc::serialize::result as serialize_reply;

/// The daemon: resolved paths plus the transport state every reply is built from.
#[derive(Debug)]
pub struct Daemon {
    options: Options,
    state: State,
}

impl Daemon {
    #[must_use]
    pub fn new(options: Options) -> Self {
        let playback = Playback {
            volume: options.initial_volume,
            pre_mute_volume: options.initial_volume.max(0.0),
            ..Playback::default()
        };
        Self {
            options,
            state: State::new(playback),
        }
    }

    #[must_use]
    pub fn state(&self) -> &State {
        &self.state
    }

    #[must_use]
    pub fn options(&self) -> &Options {
        &self.options
    }

    /// `buildStatus`, with the transition word the producing command attaches.
    fn status(&self, transition: &str) -> Dispatch {
        let playback = self.state.snapshot();
        let status = Status {
            state: playback.state,
            pos: playback.position(),
            dur: playback.duration,
            vol: playback.volume,
            muted: playback.muted(),
            shuffle: playback.shuffle,
            repeat: playback.repeat,
            track_id: playback.track_id,
            // `storage.tracks->getTrack()` only runs when a track is loaded, and a
            // daemon with no database has none.
            title: String::new(),
            artist: String::new(),
            path: String::new(),
            q_size: playback.queue_size,
            q_idx: playback.queue_index,
            version: self.options.version.clone(),
            transition: transition.to_string(),
        };
        reply(&kanariv_ipc::Reply::Status(status))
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
        if !runs_without_database(command) {
            return Err(WireError::new(
                StatusCode::State,
                "database unavailable: command requires a database",
            ));
        }
        self.handle(command)
    }
}

impl Daemon {
    fn handle(&self, command: &Command) -> Dispatch {
        match command {
            Command::StatusReq => self.status(""),
            Command::StatusWait { timeout_ms } => {
                // The C++ parks outside the dispatch lock, so a slow poller never
                // blocks another client, then answers with the plain snapshot. A
                // wake and a timeout are deliberately indistinguishable.
                let budget =
                    std::time::Duration::from_millis(u64::try_from(*timeout_ms).unwrap_or(0));
                // A wake and an expiry answer identically; the C++ does not tell the
                // client which one happened.
                let _ = self.state.wait_for_change(budget);
                self.status("")
            }
            Command::Shutdown => {
                // Teardown happens in the run loop, which observes this flag; the
                // reply itself is a plain acknowledgement.
                self.state
                    .shutdown_requested
                    .store(true, std::sync::atomic::Ordering::Release);
                reply(&kanariv_ipc::Reply::Empty)
            }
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
                // `logLevel` is canonicalized on write and echoed back, so a client
                // can tell a change from a no-op. The live logger applies it to its
                // own level too, which the Rust logger does not have yet.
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
            Command::VolumeSet {
                level,
                mute,
                delta_pct,
            } => self.volume(*level, *mute, *delta_pct),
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
            | Command::Info
            | Command::DeviceList
            | Command::DeviceSet { .. }
            | Command::DeviceTest { .. } => Err(WireError::new(
                StatusCode::Unsupported,
                "not ported yet: this daemon answers without the engine",
            )),
            other => Err(WireError::new(
                StatusCode::Internal,
                format!("dispatch fell through: {other:?}"),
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
            | Command::Info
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

    fn daemon() -> Daemon {
        let root = std::env::temp_dir().join(format!("kanariv-dispatch-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root).expect("root");
        Daemon::new(Options {
            db_path: root.join("library.db"),
            socket_path: String::new(),
            pid_path: root.join("kanariv.pid"),
            lock_path: root.join("kanariv.lock"),
            config_path: root.join("config.json"),
            version: "2.0.0".to_string(),
            initial_volume: 1.0,
        })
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
