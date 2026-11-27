//! The writes that need neither an engine nor a decoder.
//!
//! `dispatch_lyrics_bookmark.cpp`'s history/bookmark/lyrics handlers and
//! `dispatch_library.cpp`'s removal, rating and preview ones are store calls with a few
//! validations in front of them, which is why they port before anything that plays. None of
//! them bumps the status sequence: the C++ answers `Empty` for every one of them, and a client
//! that wants the new state asks for it. `BookmarkGoto` is the exception and stays behind --
//! it plays the bookmark's track and seeks, so it arrives with the playback commands.
//!
//! The current-track resolution (`value_or(engine_->currentTrackId())`, then `NotFound "no
//! current track"`) is the same one the reads use, so it comes from `crate::reads`.

use kanariv_db::DbError;
use kanariv_ipc::{Command, Dispatch, StatusCode, WireError};

use crate::dispatch::{reply, Daemon};
use crate::reads::{current_track, db_error, missing};

pub(crate) fn dispatch(daemon: &Daemon, command: &Command) -> Dispatch {
    match command {
        Command::HistoryClear => history_clear(daemon),
        Command::BookmarkAdd {
            position_ms,
            note,
            track_id,
        } => bookmark_add(daemon, *position_ms, note, *track_id),
        Command::BookmarkRemove { id } => bookmark_remove(daemon, *id),
        Command::LyricsSet {
            lrc_text,
            is_synced,
            source,
            track_id,
        } => lyrics_set(daemon, lrc_text, *is_synced, source, *track_id),
        Command::LyricsRemove { track_id } => lyrics_remove(daemon, *track_id),
        Command::TrackRate { track_id, rating } => track_rate(daemon, *track_id, *rating),
        Command::LibraryRemove { query } => library_remove(daemon, query),
        Command::LibraryMaintenance {
            action,
            dry_run,
            library_id,
        } => library_maintenance(daemon, action, *dry_run, *library_id),
        Command::Preview { .. } => {
            // The daemon's half of `preview` really is an acknowledgement: the local player
            // runs in the CLI process, so nothing here decodes the file.
            reply(&kanariv_ipc::Reply::Empty)
        }
        other => unreachable!("writes::dispatch got an unowned command: {other:?}"),
    }
}

/// `HistoryClear` -> `IHistoryStore::clearHistory`.
fn history_clear(daemon: &Daemon) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.history_clear().map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `BookmarkAdd`: the position is validated before the track is resolved, so a negative one
/// reports itself rather than the absence of a current track.
fn bookmark_add(daemon: &Daemon, position_ms: i64, note: &str, track_id: Option<i64>) -> Dispatch {
    if position_ms < 0 {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "bookmark: negative position",
        ));
    }
    let playback = daemon.state().snapshot();
    let track = current_track(&playback, track_id)?;
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.get_track(track).map_err(missing)?;
    store
        .bookmark_add(track, position_ms, note)
        .map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `BookmarkRemove`: no track resolution, and an unknown id is the db layer's `NotFound`.
fn bookmark_remove(daemon: &Daemon, id: i64) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.bookmark_remove(id).map_err(missing)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `LyricsSet`: empty text is the handler's error, and the track has to exist.
fn lyrics_set(
    daemon: &Daemon,
    lrc_text: &str,
    is_synced: bool,
    source: &str,
    track_id: Option<i64>,
) -> Dispatch {
    if lrc_text.is_empty() {
        return Err(WireError::new(StatusCode::InvalidArg, "lyrics: empty text"));
    }
    let playback = daemon.state().snapshot();
    let track = current_track(&playback, track_id)?;
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.get_track(track).map_err(missing)?;
    store
        .lyrics_set(track, lrc_text, is_synced, source)
        .map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `LyricsRemove`: unlike the setter it does not require the track row to exist.
fn lyrics_remove(daemon: &Daemon, track_id: Option<i64>) -> Dispatch {
    let playback = daemon.state().snapshot();
    let track = current_track(&playback, track_id)?;
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.lyrics_remove(track).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `LibraryMaintenance`: `report` answers the pass, `prune` runs it and -- unless `--dry-run` --
/// deletes the rows whose files are gone, answering the report when it previews and `Empty` when
/// it acts. Files on disk are never touched, and duplicate groups are report-only: choosing a
/// canonical row would need queue, history, bookmark and metadata policies the command has not.
fn library_maintenance(daemon: &Daemon, action: &str, dry_run: bool, library_id: i64) -> Dispatch {
    if action != "report" && action != "prune" {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            format!(
                "library maintenance: unknown action '{action}' (expected 'report' or 'prune')"
            ),
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    // Both errors the pass raises carry their own text in the C++ -- "invalid library id" and
    // "library not found" -- so they forward whole rather than through `missing`.
    if action == "report" {
        return report(&store.library_report(library_id).map_err(db_error)?);
    }
    let applied = store
        .apply_maintenance(library_id, dry_run)
        .map_err(db_error)?;
    if dry_run {
        return report(&applied);
    }
    reply(&kanariv_ipc::Reply::Empty)
}

/// The wire's report: the two counts the C++ reduces on this side, and the missing rows in the
/// order the pass found them.
fn report(report: &kanariv_db::MaintenanceReport) -> Dispatch {
    reply(&kanariv_ipc::Reply::LibraryMaintenanceReport {
        tracks_checked: report.tracks_checked,
        missing_tracks: crate::wire::tracks(&report.missing_tracks),
        duplicate_groups: report.duplicate_groups,
        duplicate_tracks: report.duplicate_tracks,
    })
}

/// `TrackRate`: the range check is the handler's, the row check is the db layer's, and the
/// handler is the one that names the id in the message.
fn track_rate(daemon: &Daemon, track_id: i64, rating: i32) -> Dispatch {
    if track_id == 0 {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "track rate: invalid id",
        ));
    }
    if !(0..=5).contains(&rating) {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "track rate: rating must be 0..5",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    if store.get_track(track_id).is_err() {
        return Err(WireError::new(
            StatusCode::NotFound,
            format!("track not found: {track_id}"),
        ));
    }
    store.set_rating(track_id, rating).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `LibraryRemove`: a digits-only query is a row id, and an id that is not in the library falls
/// through to the path lookup rather than failing -- a track can legitimately be called "12".
fn library_remove(daemon: &Daemon, query: &str) -> Dispatch {
    if query.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "library remove: missing id",
        ));
    }
    let trimmed = trim_ascii(query);
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    if let Some(id) = parse_id(trimmed) {
        if id != 0 {
            match store.delete_track(id) {
                Ok(()) => return reply(&kanariv_ipc::Reply::Empty),
                Err(DbError::NotFound(_)) => {}
                Err(err) => return Err(db_error(err)),
            }
        }
    }
    // Stored rows mix native and generic spellings, depending on which command added them, so
    // each query gets its separator-flipped form tried too, then the trimmed one.
    let candidates = [
        Some(query.to_string()),
        separators(query),
        Some(trimmed.to_string()),
    ];
    for candidate in candidates.into_iter().flatten() {
        if candidate.is_empty() {
            continue;
        }
        if let Ok(row) = store.find_by_path(&candidate) {
            store.delete_track(row.id).map_err(db_error)?;
            return reply(&kanariv_ipc::Reply::Empty);
        }
    }
    Err(WireError::new(
        StatusCode::NotFound,
        format!("track not found: {query}"),
    ))
}

/// The C++'s in-place separator swap: `/` to `\` on Windows, `\` to `/` elsewhere. `None` when
/// nothing would change, because then the lookup was already tried.
fn separators(path: &str) -> Option<String> {
    let (from, to): (&str, &str) = if cfg!(windows) {
        ("/", "\\")
    } else {
        ("\\", "/")
    };
    if path.contains(from) {
        Some(path.replace(from, to))
    } else {
        None
    }
}

/// `utils::parseId`: digits only.
fn parse_id(text: &str) -> Option<i64> {
    if text.is_empty() || !text.bytes().all(|byte| byte.is_ascii_digit()) {
        return None;
    }
    text.parse::<i64>().ok()
}

/// `detail::trimAscii` from `dispatch_queue.cpp`, which the library handler repeats inline.
fn trim_ascii(text: &str) -> &str {
    let is_space = |c: char| c == ' ' || c == '\t' || c == '\n' || c == '\r';
    text.trim_matches(is_space)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_id_grammar_rejects_everything_the_cpp_rejects() {
        assert_eq!(parse_id("12"), Some(12));
        assert_eq!(parse_id("0"), Some(0));
        assert_eq!(parse_id("012"), Some(12));
        assert_eq!(parse_id("12 "), None);
        assert_eq!(parse_id(" 12"), None);
        assert_eq!(parse_id("+12"), None);
        assert_eq!(parse_id("-12"), None);
        assert_eq!(parse_id("1.2"), None);
        assert_eq!(parse_id(""), None);
    }

    #[test]
    fn trim_matches_the_c_character_set() {
        assert_eq!(trim_ascii(" \t\r\nx y \t\n"), "x y");
        assert_eq!(trim_ascii("   "), "");
        assert_eq!(trim_ascii("x"), "x");
    }

    #[test]
    fn the_separator_swap_only_fires_when_there_is_something_to_swap() {
        let mixed = "C:/music/a.flac";
        if cfg!(windows) {
            assert_eq!(separators(mixed).as_deref(), Some("C:\\music\\a.flac"));
            assert_eq!(separators("plain"), None);
        } else {
            assert_eq!(separators(mixed), None);
            assert_eq!(
                separators("C:\\music\\a.flac").as_deref(),
                Some("C:/music/a.flac")
            );
        }
    }
}
