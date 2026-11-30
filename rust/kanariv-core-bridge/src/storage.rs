//! Rust-owned persistence (`kanariv-db`) exposed to the C++ `Engine` over `cxx` (Phase F).
//!
//! `CoreHost::attach` opens one `kanariv_db::Store` + `StateStore` in Rust and hands C++ a
//! `Box<RustStorage>`, replacing the second `kanariv::db::Database` connection and removing
//! `db_static.lib` from the daemon link.

use std::path::Path;
use std::sync::Mutex;

use kanariv_db::{DbError, EngineState, StateStore, Store, TrackRow};

use crate::bridge::ffi;

/// Thread-safe Rust storage handle held by the C++ `contracts::Storage` adapters.
pub struct RustStorage {
    store: Mutex<Store>,
    state: StateStore,
}

impl RustStorage {
    /// Opens `db_path` through `kanariv_db::Store` and pairs it with its `.state.json` sidecar.
    pub(crate) fn open(db_path: &str) -> Result<Self, (i32, String)> {
        let path = Path::new(db_path);
        let store = Store::open(path).map_err(map_db_error)?;
        let state = StateStore::for_db(path);
        Ok(Self {
            store: Mutex::new(store),
            state,
        })
    }

    fn lock_store(&self) -> std::sync::MutexGuard<'_, Store> {
        self.store
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
    }

    pub(crate) fn get_track(&self, id: i64) -> ffi::DbTrackResult {
        let store = self.lock_store();
        match store.get_track(id) {
            Ok(row) => ok_track(row),
            Err(err) => err_track(err),
        }
    }

    pub(crate) fn find_by_path(&self, path: &[u8]) -> ffi::DbTrackResult {
        let Ok(path_str) = std::str::from_utf8(path) else {
            return err_track(DbError::invalid_arg("find_by_path: invalid UTF-8 path"));
        };
        let store = self.lock_store();
        match store.find_by_path(path_str) {
            Ok(row) => ok_track(row),
            Err(err) => err_track(err),
        }
    }

    pub(crate) fn get_queue(&self, qid: i64) -> ffi::DbQueueResult {
        let store = self.lock_store();
        match store.get_queue(qid) {
            Ok(q) => ffi::DbQueueResult {
                code: 0,
                message: String::new(),
                queue: to_ffi_queue(q),
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbQueueResult {
                    code,
                    message,
                    queue: default_queue(),
                }
            }
        }
    }

    pub(crate) fn queue_exists(&self, qid: i64) -> ffi::DbBoolResult {
        let store = self.lock_store();
        match store.queue_exists(qid) {
            Ok(value) => ffi::DbBoolResult {
                code: 0,
                message: String::new(),
                value,
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbBoolResult {
                    code,
                    message,
                    value: false,
                }
            }
        }
    }

    pub(crate) fn list_queues(&self) -> ffi::DbQueueListResult {
        let store = self.lock_store();
        match store.list_queues() {
            Ok(list) => ffi::DbQueueListResult {
                code: 0,
                message: String::new(),
                queues: list.into_iter().map(to_ffi_queue).collect(),
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbQueueListResult {
                    code,
                    message,
                    queues: Vec::new(),
                }
            }
        }
    }

    pub(crate) fn queue_count(&self, qid: i64) -> ffi::DbUsizeResult {
        let store = self.lock_store();
        match store.queue_count(qid) {
            Ok(value) => ffi::DbUsizeResult {
                code: 0,
                message: String::new(),
                value,
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbUsizeResult {
                    code,
                    message,
                    value: 0,
                }
            }
        }
    }

    pub(crate) fn queue_index_of(&self, qid: i64, track_id: i64) -> ffi::DbOptionalUsizeResult {
        let store = self.lock_store();
        match store.queue_index_of(qid, track_id) {
            Ok(Some(value)) => ffi::DbOptionalUsizeResult {
                code: 0,
                message: String::new(),
                has_value: true,
                value,
            },
            Ok(None) => ffi::DbOptionalUsizeResult {
                code: 0,
                message: String::new(),
                has_value: false,
                value: 0,
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbOptionalUsizeResult {
                    code,
                    message,
                    has_value: false,
                    value: 0,
                }
            }
        }
    }

    pub(crate) fn queue_track_at(&self, qid: i64, index: i64) -> ffi::DbTrackResult {
        let store = self.lock_store();
        match store.queue_track_at(qid, index) {
            Ok(row) => ok_track(row),
            Err(err) => err_track(err),
        }
    }

    pub(crate) fn mark_played(
        &self,
        track_id: i64,
        started_at: i64,
        completion_pct: f64,
        duration_ms: i64,
        queue_id: i64,
    ) -> ffi::Outcome {
        let store = self.lock_store();
        let completed_at = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map_or(0, |d| i64::try_from(d.as_millis()).unwrap_or(i64::MAX));
        match store.mark_played(
            track_id,
            started_at,
            completed_at,
            duration_ms,
            completion_pct,
            queue_id,
        ) {
            Ok(()) => ffi::Outcome {
                code: 0,
                message: String::new(),
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::Outcome { code, message }
            }
        }
    }

    pub(crate) fn list_history(&self, limit: i32) -> ffi::DbHistoryListResult {
        let store = self.lock_store();
        match store.history_list(i64::from(limit)) {
            Ok(entries) => ffi::DbHistoryListResult {
                code: 0,
                message: String::new(),
                entries: entries
                    .into_iter()
                    .map(|e| ffi::DbHistoryEntry {
                        id: e.id,
                        track_id: e.track_id,
                        started_at: e.started_at,
                        completed_at: e.completed_at,
                        position_ms: e.position_ms,
                        completion_pct: e.completion_pct,
                        queue_id: e.queue_id,
                        title: e.title,
                        artist: e.artist,
                        path: e.path,
                        duration: e.duration,
                    })
                    .collect(),
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbHistoryListResult {
                    code,
                    message,
                    entries: Vec::new(),
                }
            }
        }
    }

    pub(crate) fn clear_history(&self) -> ffi::Outcome {
        let store = self.lock_store();
        match store.history_clear() {
            Ok(()) => ffi::Outcome {
                code: 0,
                message: String::new(),
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::Outcome { code, message }
            }
        }
    }

    pub(crate) fn get_stats(&self) -> ffi::DbPlaybackStatsResult {
        let store = self.lock_store();
        match store.stats() {
            Ok(s) => ffi::DbPlaybackStatsResult {
                code: 0,
                message: String::new(),
                num_tracks: s.num_tracks,
                num_playlists: s.num_playlists,
                num_queue_items: s.num_queue_items,
                num_history: s.num_history,
                num_bookmarks: s.num_bookmarks,
                num_libraries: s.num_libraries,
                total_duration_ms: s.total_duration_ms,
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::DbPlaybackStatsResult {
                    code,
                    message,
                    num_tracks: 0,
                    num_playlists: 0,
                    num_queue_items: 0,
                    num_history: 0,
                    num_bookmarks: 0,
                    num_libraries: 0,
                    total_duration_ms: 0,
                }
            }
        }
    }

    pub(crate) fn load_state(&self) -> ffi::DbEngineStateResult {
        let s = self.state.load();
        ffi::DbEngineStateResult {
            code: 0,
            message: String::new(),
            state: ffi::DbEngineState {
                queue_name: s.queue_name,
                cursor_pos: s.cursor_pos,
                current_path: s.current_path,
                has_current_track_id: s.current_track_id.is_some(),
                current_track_id: s.current_track_id.unwrap_or(0),
                shuffle_perm: s.shuffle_perm,
                repeat_mode: s.repeat_mode,
                shuffle_enabled: s.shuffle_enabled,
                volume: s.volume,
                pre_mute_volume: s.pre_mute_volume,
                position_ms: s.position_ms,
            },
        }
    }

    pub(crate) fn save_state(&self, state: &ffi::DbEngineState) -> ffi::Outcome {
        let converted = EngineState {
            queue_name: state.queue_name.clone(),
            cursor_pos: state.cursor_pos,
            current_path: state.current_path.clone(),
            current_track_id: state.has_current_track_id.then_some(state.current_track_id),
            shuffle_perm: state.shuffle_perm.clone(),
            repeat_mode: state.repeat_mode,
            shuffle_enabled: state.shuffle_enabled,
            volume: state.volume,
            pre_mute_volume: state.pre_mute_volume,
            position_ms: state.position_ms,
        };
        match self.state.save(&converted) {
            Ok(()) => ffi::Outcome {
                code: 0,
                message: String::new(),
            },
            Err(err) => {
                let (code, message) = map_db_error(err);
                ffi::Outcome { code, message }
            }
        }
    }
}

fn map_db_error(err: DbError) -> (i32, String) {
    match err {
        DbError::InvalidArg(msg) => (1, msg),
        DbError::NotFound(msg) => (2, msg),
        DbError::Io(msg) => (4, msg),
        DbError::AlreadyExists(msg) => (9, msg),
        DbError::Sqlite(inner) => (8, inner.to_string()),
    }
}

fn default_queue() -> ffi::DbQueue {
    ffi::DbQueue {
        id: 0,
        name: String::new(),
        repeat_mode: 0,
        temp: false,
        library_id: 1,
    }
}

fn to_ffi_queue(q: kanariv_db::Queue) -> ffi::DbQueue {
    ffi::DbQueue {
        id: q.id,
        name: q.name,
        repeat_mode: q.repeat_mode,
        temp: q.temp,
        library_id: q.library_id,
    }
}

fn default_track() -> ffi::DbTrack {
    ffi::DbTrack {
        id: 0,
        size: 0,
        mtime: 0,
        duration: 0.0,
        play_count: 0,
        last_played: 0,
        date_added: 0,
        last_scanned: 0,
        library_id: 1,
        path: String::new(),
        title: String::new(),
        artist: String::new(),
        album: String::new(),
        album_artist: String::new(),
        genre: String::new(),
        cover_art_path: String::new(),
        fingerprint: Vec::new(),
        sample_rate: 0,
        channels: 0,
        bitrate: 0,
        year: 0,
        track_num: 0,
        disc_num: 0,
        rating: 0,
        dirty: false,
        source_kind: 0,
        source_key: String::new(),
        source_available: true,
        source_display_name: String::new(),
        replay_gain_track: 0.0,
        replay_gain_album: 0.0,
    }
}

fn ok_track(t: TrackRow) -> ffi::DbTrackResult {
    ffi::DbTrackResult {
        code: 0,
        message: String::new(),
        track: ffi::DbTrack {
            id: t.id,
            size: t.size,
            mtime: t.mtime,
            duration: t.duration,
            play_count: t.play_count,
            last_played: t.last_played,
            date_added: t.date_added,
            last_scanned: t.last_scanned,
            library_id: t.library_id,
            path: t.path,
            title: t.title,
            artist: t.artist,
            album: t.album,
            album_artist: t.album_artist,
            genre: t.genre,
            cover_art_path: t.cover_art_path,
            fingerprint: t.fingerprint.to_vec(),
            sample_rate: t.sample_rate,
            channels: t.channels,
            bitrate: t.bitrate,
            year: t.year,
            track_num: t.track_num,
            disc_num: t.disc_num,
            rating: t.rating,
            dirty: t.dirty,
            source_kind: t.source.kind as i32,
            source_key: t.source.key,
            source_available: t.source.available,
            source_display_name: t.source.display_name,
            replay_gain_track: t.replay_gain_track,
            replay_gain_album: t.replay_gain_album,
        },
    }
}

fn err_track(err: DbError) -> ffi::DbTrackResult {
    let (code, message) = map_db_error(err);
    ffi::DbTrackResult {
        code,
        message,
        track: default_track(),
    }
}
