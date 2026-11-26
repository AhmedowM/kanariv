//! The transport's persisted half: the engine-state sidecar, loaded when the daemon
//! attaches a library and written at the points `engine_persistence.cpp` writes.
//!
//! The record is the C++ engine's, not the database's: cursor, shuffle permutation and
//! volume live in the engine and survive a restart only through this file. A Rust
//! daemon and a C++ daemon take turns on the same file during an A/B window, so both the
//! bytes (`kanariv_db::state_payload`) and the load-time normalization here are pinned to
//! `Engine::Impl::loadState` / `saveStateLocked`.

use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use kanariv_db::{EngineState, Store};
use kanariv_ipc::model::RepeatMode;

use crate::state::Playback;

/// `queueLockWait`-independent part of `setVolume`'s throttle (M-3): a volume drag
/// persists at most once a second, because every save rewrites the whole sidecar.
pub const VOLUME_SAVE_INTERVAL_MS: u64 = 1000;

/// `nowMs`, for the persistence throttle.
#[must_use]
pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |elapsed| {
            u64::try_from(elapsed.as_millis()).unwrap_or(u64::MAX)
        })
}

/// Claims the throttle window: exactly one caller per interval wins, as the C++'s CAS
/// does, so two concurrent drags cannot both rewrite the file.
#[must_use]
pub fn claim_volume_save(last: &AtomicU64, now: u64) -> bool {
    let previous = last.load(Ordering::Acquire);
    now.saturating_sub(previous) >= VOLUME_SAVE_INTERVAL_MS
        && last
            .compare_exchange(previous, now, Ordering::AcqRel, Ordering::Acquire)
            .is_ok()
}

/// `Engine::Impl::loadState`, applied to the transport record.
///
/// The sidecar names its queue instead of storing a row id, so a rebuilt database finds
/// it again; a permutation that no longer matches the queue length is dropped rather than
/// trusted, because it holds positions in *that* queue.
pub(crate) fn apply_loaded(loaded: &EngineState, store: &Store, playback: &mut Playback) {
    playback.shuffle = loaded.shuffle_enabled;
    playback.repeat = match loaded.repeat_mode {
        2 => RepeatMode::One,
        1 => RepeatMode::All,
        _ => RepeatMode::Off,
    };
    playback.cursor = loaded.cursor_pos.max(0);
    playback.volume = loaded.volume;
    playback.pre_mute_volume = loaded.pre_mute_volume;
    playback.offset = loaded.position_ms as f64 / 1000.0;
    playback.shuffle_perm.clone_from(&loaded.shuffle_perm);

    // The queue the record names, or the default when the name is unknown or the row is
    // gone.
    let mut queue_id = 1;
    if let Ok(queues) = store.list_queues() {
        if let Some(found) = queues.iter().find(|queue| queue.name == loaded.queue_name) {
            queue_id = found.id;
        }
    }
    if store.get_queue(queue_id).is_err() {
        queue_id = 1;
    }
    let queue_len = store.queue_count(queue_id).unwrap_or(0);
    playback.queue_id = queue_id;

    if !playback.shuffle {
        playback.shuffle_perm.clear();
    } else if playback.shuffle_perm.len() != queue_len {
        playback.shuffle_perm.clear();
        playback.cursor = 0;
    }
    let span = if playback.shuffle_perm.is_empty() {
        queue_len
    } else {
        playback.shuffle_perm.len()
    };
    if usize::try_from(playback.cursor).unwrap_or(usize::MAX) >= span {
        playback.cursor = 0;
    }

    // The id is a hint; the path is the identity.
    playback.track_id = 0;
    playback.current_path.clone_from(&loaded.current_path);
    if let Some(id) = loaded.current_track_id {
        if let Ok(track) = store.get_track(id) {
            playback.track_id = track.id;
            playback.current_path = track.path;
            playback.duration = track.duration;
        }
    }
    if playback.track_id <= 0 && !playback.current_path.is_empty() {
        if let Ok(track) = store.find_by_path(&playback.current_path) {
            playback.track_id = track.id;
            playback.current_path.clone_from(&track.path);
            playback.duration = track.duration;
        }
    }
}

/// `saveStateLocked`'s snapshot of the live transport.
///
/// `queue_name` comes from the row, not from the daemon: the record identifies its queue
/// by name so a rebuild still resolves it.
pub(crate) fn snapshot(
    playback: &Playback,
    store: Option<&Store>,
    position_ms: i64,
) -> EngineState {
    let queue_name = store
        .and_then(|store| store.get_queue(playback.queue_id).ok())
        .filter(|queue| !queue.name.is_empty())
        .map_or_else(|| "default".to_string(), |queue| queue.name);
    EngineState {
        queue_name,
        cursor_pos: playback.cursor,
        current_path: playback.current_path.clone(),
        current_track_id: (playback.track_id > 0).then_some(playback.track_id),
        shuffle_perm: playback.shuffle_perm.clone(),
        // `repeatName` answers "off" for anything it does not recognise, so an
        // unmodelled wire value persists as off rather than as a name of its own.
        repeat_mode: match playback.repeat {
            RepeatMode::One => 2,
            RepeatMode::All => 1,
            _ => 0,
        },
        shuffle_enabled: playback.shuffle,
        volume: playback.volume,
        pre_mute_volume: playback.pre_mute_volume,
        position_ms: position_ms.max(0),
    }
}

/// The sidecar's `position_ms` for a save that happens now: the frozen offset in
/// milliseconds, which is what the C++ records when no decoder is running.
#[must_use]
pub fn frozen_position_ms(playback: &Playback) -> i64 {
    (playback.offset * 1000.0) as i64
}

/// The live clock in milliseconds, which is what the shutdown save passes.
#[must_use]
pub fn live_position_ms(playback: &Playback) -> i64 {
    (playback.position() * 1000.0) as i64
}

#[cfg(test)]
// Every float here is a literal compared against a value that only moved through
// assignments and one exact division (1500 ms / 1000), so tolerance would hide a real
// regression rather than excuse one.
#[allow(clippy::float_cmp)]
mod tests {
    use super::*;
    use kanariv_db::{Store, TrackRow};

    fn store_with_tracks() -> Store {
        let store = Store::open_in_memory().expect("open");
        for path in ["music/a.flac", "music/b.flac"] {
            let mut fingerprint = [0_u8; 32];
            for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
                *slot = byte;
            }
            store
                .insert_track(&TrackRow {
                    path: path.to_string(),
                    title: path.to_string(),
                    duration: 10.0,
                    fingerprint,
                    ..TrackRow::default()
                })
                .expect("track");
        }
        store
    }

    fn track_id(store: &Store, path: &str) -> i64 {
        store.find_by_path(path).expect("track").id
    }

    #[test]
    fn a_record_names_its_queue_and_its_volume_wins() {
        let store = store_with_tracks();
        let mix = store.create_queue("mix", 1).expect("queue");
        let first = track_id(&store, "music/a.flac");
        for id in [first, track_id(&store, "music/b.flac")] {
            store.enqueue(mix, id, -1).expect("enqueue");
        }
        let loaded = EngineState {
            queue_name: "mix".to_string(),
            cursor_pos: 1,
            current_track_id: Some(first),
            shuffle_perm: vec![1, 0],
            repeat_mode: 2,
            shuffle_enabled: true,
            volume: 0.4,
            pre_mute_volume: 0.6,
            position_ms: 1_500,
            ..EngineState::default()
        };
        let mut playback = Playback::default();
        apply_loaded(&loaded, &store, &mut playback);
        assert_eq!(playback.queue_id, mix, "the record resolves by name");
        assert_eq!(
            playback.volume, 0.4,
            "the record outranks the configured volume"
        );
        assert_eq!(playback.pre_mute_volume, 0.6);
        assert_eq!(playback.cursor, 1);
        assert_eq!(
            playback.shuffle_perm,
            vec![1, 0],
            "a matching perm survives"
        );
        assert!(playback.shuffle);
        assert_eq!(playback.repeat, RepeatMode::One);
        assert_eq!(playback.offset, 1.5, "position_ms is the resume offset");
        assert_eq!(playback.track_id, first);
        assert_eq!(playback.duration, 10.0);
    }

    /// A permutation holds positions in the queue it was written for, so a queue that
    /// changed size since then invalidates it -- and the cursor with it.
    #[test]
    fn a_stale_permutation_is_dropped_and_the_cursor_restarts() {
        let store = store_with_tracks();
        let mix = store.create_queue("mix", 1).expect("queue");
        store
            .enqueue(mix, track_id(&store, "music/a.flac"), -1)
            .expect("enqueue");
        let loaded = EngineState {
            queue_name: "mix".to_string(),
            cursor_pos: 4,
            shuffle_perm: vec![2, 0, 1],
            shuffle_enabled: true,
            ..EngineState::default()
        };
        let mut playback = Playback::default();
        apply_loaded(&loaded, &store, &mut playback);
        assert!(playback.shuffle_perm.is_empty(), "three entries, one row");
        assert_eq!(playback.cursor, 0);
    }

    #[test]
    fn a_record_with_shuffle_off_keeps_no_permutation() {
        let store = store_with_tracks();
        for path in ["music/a.flac", "music/b.flac"] {
            store
                .enqueue(1, track_id(&store, path), -1)
                .expect("enqueue");
        }
        let loaded = EngineState {
            shuffle_perm: vec![1, 0],
            shuffle_enabled: false,
            cursor_pos: 1,
            ..EngineState::default()
        };
        let mut playback = Playback::default();
        apply_loaded(&loaded, &store, &mut playback);
        assert!(
            playback.shuffle_perm.is_empty(),
            "shuffle off means no perm"
        );
        assert_eq!(
            playback.cursor, 1,
            "the cursor survives because the queue still has two rows"
        );

        // The C++ clamps the cursor against the queue length as well, so a record from a
        // longer queue restarts rather than pointing past the end.
        let beyond = EngineState {
            cursor_pos: 5,
            ..EngineState::default()
        };
        let mut clamped = Playback::default();
        apply_loaded(&beyond, &store, &mut clamped);
        assert_eq!(clamped.cursor, 0);
    }

    #[test]
    fn an_unknown_or_vanished_queue_falls_back_to_the_default() {
        let store = store_with_tracks();
        let mut playback = Playback::default();
        apply_loaded(
            &EngineState {
                queue_name: "gone".to_string(),
                ..EngineState::default()
            },
            &store,
            &mut playback,
        );
        assert_eq!(playback.queue_id, 1);

        let mix = store.create_queue("mix", 1).expect("queue");
        let mut named = Playback::default();
        apply_loaded(
            &EngineState {
                queue_name: "mix".to_string(),
                ..EngineState::default()
            },
            &store,
            &mut named,
        );
        assert_eq!(named.queue_id, mix);
        store.delete_queue(mix).expect("delete");
        let mut after = Playback::default();
        apply_loaded(
            &EngineState {
                queue_name: "mix".to_string(),
                ..EngineState::default()
            },
            &store,
            &mut after,
        );
        assert_eq!(after.queue_id, 1, "the name no longer has a row");
    }

    /// The id is only a hint: a rebuilt library keeps the path and loses the row id.
    #[test]
    fn the_track_resolves_by_id_first_and_then_by_path() {
        let store = store_with_tracks();
        let id = track_id(&store, "music/b.flac");
        let mut by_hint = Playback::default();
        apply_loaded(
            &EngineState {
                current_track_id: Some(id),
                current_path: "music/a.flac".to_string(),
                ..EngineState::default()
            },
            &store,
            &mut by_hint,
        );
        assert_eq!(by_hint.track_id, id);
        assert_eq!(by_hint.current_path, "music/b.flac", "the row wins");

        let mut by_path = Playback::default();
        apply_loaded(
            &EngineState {
                current_track_id: Some(9_999),
                current_path: "music/a.flac".to_string(),
                ..EngineState::default()
            },
            &store,
            &mut by_path,
        );
        assert_eq!(by_path.track_id, track_id(&store, "music/a.flac"));

        let mut gone = Playback::default();
        apply_loaded(
            &EngineState {
                current_path: "music/nothing.flac".to_string(),
                ..EngineState::default()
            },
            &store,
            &mut gone,
        );
        assert_eq!(gone.track_id, 0);
        assert_eq!(
            gone.current_path, "music/nothing.flac",
            "an unresolvable path stays as the record left it"
        );
    }

    #[test]
    fn the_throttle_admits_one_save_per_window() {
        let last = AtomicU64::new(0);
        assert!(
            claim_volume_save(&last, 5_000),
            "the first save always lands"
        );
        assert!(
            !claim_volume_save(&last, 5_500),
            "a drag inside the window is skipped"
        );
        assert!(
            claim_volume_save(&last, 6_000),
            "exactly the interval re-admits"
        );
    }

    #[test]
    fn a_snapshot_round_trips_the_transport_fields() {
        let playback = Playback {
            queue_id: 1,
            volume: 0.4,
            pre_mute_volume: 0.4,
            shuffle: true,
            repeat: RepeatMode::One,
            cursor: 2,
            shuffle_perm: vec![1, 0, 2],
            current_path: "music/a.flac".to_string(),
            track_id: 7,
            offset: 3.5,
            ..Playback::default()
        };
        let state = snapshot(&playback, None, frozen_position_ms(&playback));
        assert_eq!(state.volume, 0.4);
        assert_eq!(state.repeat_mode, 2);
        assert!(state.shuffle_enabled);
        assert_eq!(state.cursor_pos, 2);
        assert_eq!(state.shuffle_perm, vec![1, 0, 2]);
        assert_eq!(state.current_track_id, Some(7));
        assert_eq!(state.position_ms, 3_500);
        assert_eq!(state.queue_name, "default", "no store means no row to name");
    }

    #[test]
    fn a_stopped_transport_persists_no_track() {
        let playback = Playback::default();
        let state = snapshot(&playback, None, 0);
        assert_eq!(state.current_track_id, None);
        assert!(state.current_path.is_empty());
        assert!(!state.shuffle_enabled);
        assert_eq!(state.volume, 1.0);
        assert_eq!(state.pre_mute_volume, 0.5);
    }
}
