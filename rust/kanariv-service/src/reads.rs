//! The database-backed read handlers.
//!
//! Each function is one `Service::Impl::handle` overload from
//! `src/service/dispatch_*.cpp`, ported with the C++'s argument defaults, its
//! resolution order for "the current track", and its error text. Two rules run
//! through the file:
//!
//! - The C++ persistence layer answers `NotFound` with an **empty** message for a
//!   lookup that found no row, and the client prints whatever arrives. The Rust
//!   store carries messages for its own callers, so [`missing`] drops them and
//!   [`track_missing`] substitutes the text the handler itself adds.
//! - A read never bumps the status sequence: `noteStateChanged` belongs to the
//!   mutating handlers, which is the invariant `status --watch` relies on (S5). The queue
//!   mutations, and the engine's queue state they drive, live in `crate::queues`.

use kanariv_db::{DbError, LibraryReport, TopRow, TrackFilter, TrackRow};
use kanariv_ipc::{Dispatch, Status, StatusCode, WireError};

use crate::dispatch::{reply, Daemon};
use crate::state::Playback;
use crate::wire;

/// `makeError(NotFound)` with no message.
pub(crate) fn missing(err: DbError) -> WireError {
    match err {
        DbError::NotFound(_) => WireError::new(StatusCode::NotFound, String::new()),
        other => db_error(other),
    }
}

/// `getTrack` has no message of its own, so `TagGet` and `Info` supply one.
pub(crate) fn track_missing(err: DbError, id: i64) -> WireError {
    match err {
        DbError::NotFound(_) => {
            WireError::new(StatusCode::NotFound, format!("track not found: {id}"))
        }
        other => db_error(other),
    }
}

pub(crate) fn db_error(err: DbError) -> WireError {
    match err {
        DbError::InvalidArg(message) => WireError::new(StatusCode::InvalidArg, message),
        DbError::NotFound(message) => WireError::new(StatusCode::NotFound, message),
        DbError::AlreadyExists(message) => WireError::new(StatusCode::AlreadyExists, message),
        DbError::Io(message) => WireError::new(StatusCode::Io, message),
        // A sqlite failure surfaces under `Internal` with the driver's text, as the
        // C++ persistence layer does with `sqlite3_errmsg`.
        DbError::Sqlite(inner) => WireError::new(StatusCode::Internal, inner.to_string()),
    }
}

/// `cmd.track_id.value_or(engine_->currentTrackId())`, with the C++'s answer when
/// neither names a track.
pub(crate) fn current_track(playback: &Playback, requested: Option<i64>) -> Result<i64, WireError> {
    let id = requested.unwrap_or(playback.track_id);
    if id == 0 {
        return Err(WireError::new(StatusCode::NotFound, "no current track"));
    }
    Ok(id)
}

/// `buildStatus`'s storage half. Every lookup is best-effort: the C++ wraps this in
/// `try`/`catch`, because a status reply must not fail over a missing row.
pub(crate) fn fill_status(store: &kanariv_db::Store, playback: &Playback, status: &mut Status) {
    if status.track_id != 0 {
        if let Ok(track) = store.get_track(status.track_id) {
            status.title = track.title;
            status.artist = track.artist;
            status.path = track.path;
        }
    }
    // O(1) count and O(log n) cursor, which is what `--watch` polls every second.
    if let Ok(count) = store.queue_count(playback.queue_id) {
        status.q_size = u64::try_from(count).unwrap_or(0);
    }
    status.q_idx = 0;
    if status.track_id != 0 {
        if let Ok(Some(index)) = store.queue_index_of(playback.queue_id, status.track_id) {
            status.q_idx = u64::try_from(index).unwrap_or(0);
        }
    }
}

/// `QueueList`: the active queue's tracks, in `added` order on request.
///
/// The playback branch reorders by the engine's shuffle permutation, which `QueueShuffle`
/// owns and `QueueAdd`/`QueueMove` keep translated; a queue that was edited underneath it
/// contributes its valid entries first and the rest in listing order.
pub(crate) fn queue_list(daemon: &Daemon, order: &str) -> Dispatch {
    if order != "playback" && order != "added" && !order.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "queue list: invalid order (added|playback)",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let playback = daemon.state().snapshot();
    // Validation first: a queue that does not exist is the error the client hears.
    store.get_queue(playback.queue_id).map_err(missing)?;
    let rows = store.queue_tracks(playback.queue_id).map_err(db_error)?;
    let ordered = if order == "added" {
        rows
    } else {
        // With a core attached the engine's permutation is the order that will actually
        // play, and an empty one is `shufflePermFor`'s way of saying shuffle does not
        // apply here -- so it replaces the mirror's rather than merging with it.
        let mut playback = playback;
        if let Some(perm) = daemon.playback_perm(&playback) {
            playback.shuffle |= !perm.is_empty();
            playback.shuffle_perm = perm;
        }
        crate::queues::playback_order(&playback, &rows)
    };
    reply(&kanariv_ipc::Reply::QueueTracks(wire::tracks(&ordered)))
}

/// `QueueQueues`: every queue with its count, active flag and temp flag.
pub(crate) fn queue_queues(daemon: &Daemon) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let playback = daemon.state().snapshot();
    let entries = store
        .list_queues()
        .map_err(db_error)?
        .iter()
        .map(|queue| {
            // `n ? *n : 0`: a count that fails reads as an empty queue.
            let count = store
                .queue_count(queue.id)
                .map_or(0, |n| u64::try_from(n).unwrap_or(0));
            wire::queue(queue, count, queue.id == playback.queue_id)
        })
        .collect();
    reply(&kanariv_ipc::Reply::Queues(entries))
}

/// The storage-backed half of `Service::dispatch`.
///
/// `Daemon::handle` routes the whole contiguous block of read commands here so the
/// dispatch order the C++ documents stays in one file; these handlers only answer.
pub(crate) fn dispatch(daemon: &Daemon, command: &kanariv_ipc::Command) -> Dispatch {
    use kanariv_ipc::Command as C;
    match command {
        C::QueueList { order } => queue_list(daemon, order),
        C::QueueQueues => queue_queues(daemon),
        // `sort`/`order` reach the wire only from 2026-11-26, when `command_json.cpp`
        // started writing them; a payload from an older client parses with both empty,
        // which is the C++'s default ordering (`ORDER BY id`).
        C::LibraryList {
            query,
            limit,
            offset,
            sort,
            order,
            artist,
            album,
            genre,
            rating,
        } => library_list(
            daemon,
            &TrackFilter {
                search: query.as_deref(),
                artist: artist.as_deref(),
                album: album.as_deref(),
                genre: genre.as_deref(),
                rating: *rating,
                limit: *limit,
                offset: *offset,
                sort,
                order,
            },
        ),
        C::LibrarySearch { query, limit } => library_search(daemon, query, *limit),
        C::LibraryStats {
            top_tracks,
            top_albums,
            top_genres,
            top_artists,
        } => library_stats(daemon, *top_tracks, *top_albums, *top_genres, *top_artists),
        C::PlaylistList => playlist_list(daemon),
        C::PlaylistTracks { pid } => playlist_tracks(daemon, *pid),
        C::HistoryList { limit } => history_list(daemon, *limit),
        C::BookmarkList { track_id } => bookmark_list(daemon, *track_id),
        C::LyricsGet { track_id } => lyrics_get(daemon, *track_id),
        C::TagGet { id, path, cover } => tag_get(daemon, *id, path.as_deref(), *cover),
        C::Info => info(daemon),
        other => unreachable!("reads::dispatch got a non-read command: {other:?}"),
    }
}

/// `LibraryList`: the `TrackFilter` the command carries.
pub(crate) fn library_list(daemon: &Daemon, filter: &TrackFilter) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let rows = store.query_tracks(filter).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Tracks(wire::tracks(&rows)))
}

/// `LibrarySearch`: FTS, prefix, then LIKE -- and no match is still a success.
pub(crate) fn library_search(daemon: &Daemon, query: &str, limit: i32) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let rows = store
        .search_tracks(query, i64::from(limit))
        .map_err(db_error)?;
    reply(&kanariv_ipc::Reply::SearchResults {
        query: query.to_string(),
        tracks: wire::tracks(&rows),
    })
}

/// `LibraryStats`: the five counts, plus one group per `top_*` argument.
pub(crate) fn library_stats(
    daemon: &Daemon,
    top_tracks: Option<i32>,
    top_albums: Option<i32>,
    top_genres: Option<i32>,
    top_artists: Option<i32>,
) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let report = store
        .library_stats(top_tracks, top_albums, top_genres, top_artists)
        .map_err(db_error)?;
    reply(&kanariv_ipc::Reply::LibraryStats(into_stats(&report)))
}

fn into_stats(report: &LibraryReport) -> kanariv_ipc::model::LibraryStats {
    let tops = |rows: &Option<Vec<TopRow>>| rows.as_deref().map(wire::tops);
    kanariv_ipc::model::LibraryStats {
        tracks: report.tracks,
        queues: report.queues,
        playlists: report.playlists,
        total_duration_ms: report.total_duration_ms,
        total_play_time_ms: report.total_play_time_ms,
        top_tracks: report.top_tracks.as_deref().map(wire::tracks),
        top_albums: tops(&report.top_albums),
        top_genres: tops(&report.top_genres),
        top_artists: tops(&report.top_artists),
    }
}

/// `PlaylistList`.
pub(crate) fn playlist_list(daemon: &Daemon) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let rows = store.list_playlists().map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Playlists(
        rows.iter().map(wire::playlist).collect(),
    ))
}

/// `PlaylistTracks`: the playlist resolved before its rows, because `pid` of zero is
/// an argument error and an unknown one is the playlist lookup's `NotFound`.
pub(crate) fn playlist_tracks(daemon: &Daemon, pid: i64) -> Dispatch {
    if pid == 0 {
        return Err(WireError::new(StatusCode::InvalidArg, String::new()));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.get_playlist(pid).map_err(missing)?;
    let rows = store.playlist_tracks(pid).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::PlaylistData {
        tracks: wire::tracks(&rows),
        format: String::new(),
    })
}

/// `HistoryList`: `value_or(50)`, and a non-positive limit means the default.
pub(crate) fn history_list(daemon: &Daemon, limit: Option<i32>) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let rows = store
        .history_list(i64::from(limit.filter(|n| *n > 0).unwrap_or(50)))
        .map_err(db_error)?;
    reply(&kanariv_ipc::Reply::History(
        rows.iter().map(wire::history_entry).collect(),
    ))
}

/// `BookmarkList`: per track, defaulting to whatever is playing.
pub(crate) fn bookmark_list(daemon: &Daemon, track_id: Option<i64>) -> Dispatch {
    let playback = daemon.state().snapshot();
    let track = current_track(&playback, track_id)?;
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let rows = store.list_bookmarks(track).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Bookmarks(
        rows.iter().map(wire::bookmark).collect(),
    ))
}

/// `LyricsGet`: the same track resolution; a missing row is the db layer's text.
pub(crate) fn lyrics_get(daemon: &Daemon, track_id: Option<i64>) -> Dispatch {
    let playback = daemon.state().snapshot();
    let track = current_track(&playback, track_id)?;
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let row = store.lyrics_get(track).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Lyrics(wire::lyrics(&row)))
}

/// `TagGet`: the row by id, or by path then id, plus optional cover art extraction.
///
/// When `cover` is true, prefers the stored `cover_art_path` file and falls back to extracting
/// embedded `CoverFront` art from the audio file via `kanariv-tag`.
pub(crate) fn tag_get(
    daemon: &Daemon,
    id: Option<i64>,
    path: Option<&str>,
    cover: bool,
) -> Dispatch {
    let row = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        let track = match (id, path) {
            (Some(id), _) => id,
            (None, Some(path)) => store
                .find_by_path(path)
                .map_err(missing)
                .map(|row| row.id)?,
            (None, None) => {
                return Err(WireError::new(
                    StatusCode::InvalidArg,
                    "tag get: id or path required",
                ));
            }
        };
        store
            .get_track(track)
            .map_err(|err| track_missing(err, track))?
    };

    let (cover_mime, cover_data) = if cover {
        const MAX_COVER_B64_BYTES: usize = kanariv_ipc::MAX_FRAME - 256 * 1024;
        let encode_cover = |bytes: &[u8]| -> Result<String, WireError> {
            let encoded_len = bytes.len().div_ceil(3).saturating_mul(4);
            if encoded_len > MAX_COVER_B64_BYTES {
                return Err(WireError::new(
                    StatusCode::NoMem,
                    format!(
                        "tag get: cover art too large ({encoded_len} encoded bytes exceeds IPC frame limit)"
                    ),
                ));
            }
            Ok(base64_encode(bytes))
        };
        let mut mime = None;
        let mut data = None;
        if !row.cover_art_path.is_empty() {
            if let Ok(bytes) = std::fs::read(&row.cover_art_path) {
                if !bytes.is_empty() {
                    mime = Some(mime_type_from_path(&row.cover_art_path).to_string());
                    data = Some(encode_cover(&bytes)?);
                }
            }
        }
        if data.is_none() && !row.path.is_empty() {
            if let Some(art) = kanariv_tag::read_cover(std::path::Path::new(&row.path)) {
                mime = Some(art.mime);
                data = Some(encode_cover(&art.data)?);
            }
        }
        if data.is_none() {
            return Err(WireError::new(
                StatusCode::NotFound,
                format!("tag get: no cover art for track {}", row.id),
            ));
        }
        (mime, data)
    } else {
        (None, None)
    };

    reply(&kanariv_ipc::Reply::SingleTrack {
        track: wire::track(&row),
        cover_mime,
        cover_data,
    })
}

fn mime_type_from_path(path: &str) -> &'static str {
    let ext = std::path::Path::new(path)
        .extension()
        .and_then(|e| e.to_str())
        .map(str::to_ascii_lowercase);
    match ext.as_deref() {
        Some("jpg" | "jpeg") => "image/jpeg",
        Some("png") => "image/png",
        Some("gif") => "image/gif",
        Some("bmp") => "image/bmp",
        Some("webp") => "image/webp",
        Some("tiff" | "tif") => "image/tiff",
        _ => "application/octet-stream",
    }
}

fn base64_encode(bytes: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let b0 = chunk[0];
        let b1 = *chunk.get(1).unwrap_or(&0);
        let b2 = *chunk.get(2).unwrap_or(&0);
        let triple = (u32::from(b0) << 16) | (u32::from(b1) << 8) | u32::from(b2);
        out.push(char::from(TABLE[((triple >> 18) & 0x3f) as usize]));
        out.push(char::from(TABLE[((triple >> 12) & 0x3f) as usize]));
        out.push(if chunk.len() > 1 {
            char::from(TABLE[((triple >> 6) & 0x3f) as usize])
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            char::from(TABLE[(triple & 0x3f) as usize])
        } else {
            '='
        });
    }
    out
}

/// `Info`: the playing track's row, with the play counters the reply repeats.
pub(crate) fn info(daemon: &Daemon) -> Dispatch {
    let playback = daemon.state().snapshot();
    if playback.track_id == 0 {
        return Err(WireError::new(
            StatusCode::NotFound,
            "no track currently playing",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let row: TrackRow = store
        .get_track(playback.track_id)
        .map_err(|err| track_missing(err, playback.track_id))?;
    let play_count = row.play_count;
    let last_played = row.last_played;
    reply(&kanariv_ipc::Reply::TrackInfo {
        track: wire::track(&row),
        play_count,
        last_played,
    })
}
