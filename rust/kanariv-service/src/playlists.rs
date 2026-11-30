//! The playlist writes: container edits, the queue→playlist copy, `playlist load`'s non-playing
//! branch, and M3U/PLS/JSON import.
//!
//! `src/service/dispatch_playlist.cpp` is store work plus one line of file reading, so the whole
//! family ports before anything that plays. The exception is `load --play`, which switches the
//! engine's active queue and starts it: this daemon refuses that combination *before* touching
//! the store, so an unimplemented request never leaves a half-loaded queue behind. Plain
//! `playlist load` -- which is the default, since `--play` is a flag -- is fully served: it
//! creates or clears the target queue, enqueues the playlist's rows in chunks, and extends the
//! shuffle permutation the way `QueueAdd` does.
//!
//! None of these bump the status sequence except `load`, matching the C++: the others answer
//! `Empty` or a report, and the client that wants the transport re-asks for it.

use std::collections::HashSet;
use std::fs;

use kanariv_db::Store;
use kanariv_ipc::{Command, Dispatch, StatusCode, WireError};

use crate::dispatch::{reply, Daemon};
use crate::queues::note_enqueued;
use crate::reads::{db_error, missing};
use crate::wire;

pub(crate) fn dispatch(daemon: &Daemon, command: &Command) -> Dispatch {
    match command {
        Command::PlaylistCreate { name, smart_query } => playlist_create(daemon, name, smart_query),
        Command::PlaylistAdd { pid, track_id } => playlist_add(daemon, *pid, *track_id),
        Command::PlaylistDelete { pid } => playlist_delete(daemon, *pid),
        Command::PlaylistRename { pid, new_name } => playlist_rename(daemon, *pid, new_name),
        Command::PlaylistSave { name, queue_id } => playlist_save(daemon, name, *queue_id),
        Command::PlaylistExport { pid, format, .. } => playlist_export(daemon, *pid, format),
        Command::PlaylistImport { path, name } => playlist_import(daemon, path, name.as_deref()),
        Command::PlaylistLoad { pid, play, replace } => {
            playlist_load(daemon, *pid, *play, *replace)
        }
        other => unreachable!("playlists::dispatch got a non-playlist command: {other:?}"),
    }
}

/// `PlaylistCreate`: a smart query is what makes the row type 1.
fn playlist_create(daemon: &Daemon, name: &str, smart_query: &str) -> Dispatch {
    if name.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "playlist create: missing name",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let kind = i32::from(!smart_query.is_empty());
    let id = store
        .create_playlist(name, kind, smart_query)
        .map_err(db_error)?;
    reply(&kanariv_ipc::Reply::PlaylistCreated {
        id,
        name: name.to_string(),
    })
}

/// `PlaylistAdd`: both rows have to exist, and a playlist holds a track at most once.
fn playlist_add(daemon: &Daemon, pid: i64, track_id: i64) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.get_playlist(pid).map_err(missing)?;
    store.get_track(track_id).map_err(missing)?;
    if store.playlist_has_track(pid, track_id).map_err(missing)? {
        return Err(WireError::new(
            StatusCode::AlreadyExists,
            "already on playlist",
        ));
    }
    store
        .playlist_add_track(pid, track_id, -1)
        .map_err(missing)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `PlaylistDelete`.
fn playlist_delete(daemon: &Daemon, pid: i64) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.delete_playlist(pid).map_err(missing)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `PlaylistRename`: the empty name is the handler's, the unknown id the db layer's.
fn playlist_rename(daemon: &Daemon, pid: i64, new_name: &str) -> Dispatch {
    if new_name.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "empty playlist name",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    store.rename_playlist(pid, new_name).map_err(missing)?;
    reply(&kanariv_ipc::Reply::Empty)
}

/// `PlaylistSave`: the active queue's rows, deduplicated, become a new playlist. A queue can
/// hold a track twice from an older build; a playlist may not.
fn playlist_save(daemon: &Daemon, name: &str, queue_id: Option<i64>) -> Dispatch {
    if name.is_empty() {
        return Err(WireError::new(
            StatusCode::InvalidArg,
            "empty playlist name",
        ));
    }
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let pid = store.create_playlist(name, 0, "").map_err(db_error)?;
    let qid = queue_id.unwrap_or(1);
    let items = store.list_queue_items(qid).map_err(missing)?;
    let mut seen: HashSet<i64> = HashSet::with_capacity(items.len());
    for item in &items {
        if !seen.insert(item.track_id) {
            continue;
        }
        store
            .playlist_add_track(pid, item.track_id, -1)
            .map_err(missing)?;
    }
    reply(&kanariv_ipc::Reply::Empty)
}

/// `PlaylistExport`: the daemon supplies the rows and echoes the requested format; the CLI writes
/// the file, which is why the command's `path` never reaches this side.
fn playlist_export(daemon: &Daemon, pid: i64, format: &str) -> Dispatch {
    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let rows = store.playlist_tracks(pid).map_err(missing)?;
    reply(&kanariv_ipc::Reply::PlaylistData {
        tracks: wire::tracks(&rows),
        format: format.to_string(),
    })
}

/// `PlaylistLoad`: copy the playlist into a queue -- the active one when `replace`, a new
/// `playlist: <name>` queue otherwise -- and report the queue id with the status.
fn playlist_load(daemon: &Daemon, pid: i64, play: bool, replace: bool) -> Dispatch {
    let qid = {
        let guard = daemon.store()?;
        let store = guard.as_ref().expect("store() rejects an absent database");
        let rows = store.playlist_tracks(pid).map_err(missing)?;
        let playlist = store.get_playlist(pid).map_err(missing)?;
        // The switch and the start belong to the engine. Refusing once the playlist has
        // resolved -- but before any queue is created or cleared -- is what keeps a
        // core-less daemon from half-applying a request it cannot honour, and keeps a
        // missing playlist the store's own answer.
        if play && !daemon.has_engine() {
            return Err(crate::dispatch::unsupported_engine());
        }
        let qid = if replace {
            let active = daemon.state().snapshot().queue_id;
            store.clear_queue(active).map_err(missing)?;
            active
        } else {
            store
                .create_queue(&format!("playlist: {}", playlist.name), 1)
                .map_err(missing)?
        };
        let ids: Vec<i64> = rows.iter().map(|row| row.id).collect();
        crate::queues::enqueue_in_chunks(store, qid, &ids).map_err(missing)?;
        note_enqueued(daemon, store, qid, ids.len());
        qid
    };
    // The engine half of `--play`, in the C++'s order and with its unclassified status:
    // `handle(PlaylistLoad)` builds the status rather than answering a transition.
    if play {
        daemon.engine_switch_queue(qid)?;
        daemon.engine_play(qid)?;
    }
    daemon.state().note_changed();
    let status = daemon.status_record("");
    reply(&kanariv_ipc::Reply::PlaylistLoaded {
        queue_id: qid,
        status,
    })
}

/// `PlaylistImport`: read the file, resolve every entry against the library by path, and create
/// the playlist from what matched.
fn playlist_import(daemon: &Daemon, path: &str, name: Option<&str>) -> Dispatch {
    let file = std::path::Path::new(path);
    if !file.try_exists().unwrap_or(false) {
        return Err(WireError::new(
            StatusCode::NotFound,
            format!("file not found: {path}"),
        ));
    }
    let extension = file
        .extension()
        .and_then(|ext| ext.to_str())
        .map_or_else(String::new, str::to_lowercase);
    let body = fs::read_to_string(file)
        .map_err(|_| WireError::new(StatusCode::Io, "failed to open file"))?;
    let entries = if extension == "json" {
        json_entries(&body)?
    } else {
        playlist_lines(&body, &extension)
    };

    let guard = daemon.store()?;
    let store = guard.as_ref().expect("store() rejects an absent database");
    let mut seen: HashSet<i64> = HashSet::new();
    let mut ids: Vec<i64> = Vec::new();
    let mut skipped = 0_u64;
    let mut duplicates = 0_u64;
    for entry in &entries {
        let Some(row) = find_track(store, entry) else {
            skipped += 1;
            continue;
        };
        if !seen.insert(row.id) {
            duplicates += 1;
            continue;
        }
        ids.push(row.id);
    }
    if ids.is_empty() {
        return Err(WireError::new(
            StatusCode::NotFound,
            "no matching tracks found in library",
        ));
    }
    let name = name.map_or_else(|| file_stem(file), ToString::to_string);
    let pid = store
        .create_playlist_from_tracks(&name, &ids)
        .map_err(db_error)?;
    let rows = store.playlist_tracks(pid).map_err(db_error)?;
    reply(&kanariv_ipc::Reply::PlaylistImportReport {
        pid,
        name,
        tracks: wire::tracks(&rows),
        // The C++'s `matched` counts the rows that resolved and were not duplicates, which is
        // exactly the id list it then inserts.
        matched: ids.len() as u64,
        skipped,
        duplicates,
    })
}

/// The M3U/PLS reader: blank and `#`-comment lines drop out, and a `.pls` file contributes only
/// its `File<n>=` values.
fn playlist_lines(body: &str, extension: &str) -> Vec<String> {
    let mut out = Vec::new();
    for raw in body.lines() {
        let line = trim_ascii(raw);
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        if extension == "pls" {
            // `File<n>=<path>`: the C++ requires a character after the '=', so a bare `File1=`
            // contributes nothing.
            if let Some((key, value)) = line.split_once('=') {
                if !value.is_empty() && trim_ascii(key).starts_with("File") {
                    out.push(trim_ascii(value).to_string());
                }
            }
        } else {
            out.push(line.to_string());
        }
    }
    out
}

/// The JSON reader: `{"tracks": [{"path": ...}, ...]}`, with a non-object entry skipped.
fn json_entries(body: &str) -> Result<Vec<String>, WireError> {
    let parsed: serde_json::Value = serde_json::from_str(body)
        .map_err(|err| WireError::new(StatusCode::Corrupt, format!("JSON parse error: {err}")))?;
    let Some(tracks) = parsed.get("tracks").and_then(serde_json::Value::as_array) else {
        return Ok(Vec::new());
    };
    Ok(tracks
        .iter()
        .filter_map(|track| {
            track
                .get("path")
                .and_then(serde_json::Value::as_str)
                .map(str::to_string)
        })
        .collect())
}

/// `findByPath`, then the same query with its separators swapped -- stored rows mix native and
/// generic spellings depending on which command added them.
fn find_track(store: &Store, query: &str) -> Option<kanariv_db::TrackRow> {
    if let Ok(row) = store.find_by_path(query) {
        return Some(row);
    }
    let (from, to): (&str, &str) = if cfg!(windows) {
        ("/", "\\")
    } else {
        ("\\", "/")
    };
    if query.contains(from) {
        if let Ok(row) = store.find_by_path(&query.replace(from, to)) {
            return Some(row);
        }
    }
    None
}

/// `pathToUtf8(path.stem())`, the name an import uses when the client did not give one.
fn file_stem(file: &std::path::Path) -> String {
    file.file_stem()
        .map_or_else(String::new, |stem| stem.to_string_lossy().into_owned())
}

/// The C++'s `find_first_not_of(" \t\r\n")`/`find_last_not_of` pair.
fn trim_ascii(text: &str) -> &str {
    let is_space = |c: char| c == ' ' || c == '\t' || c == '\r' || c == '\n';
    text.trim_matches(is_space)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn m3u_keeps_paths_and_drops_comments() {
        let body = "  \n#EXTM3U\n#EXTINF:100,x\n C:/music/a.wav \t\n\nC:/music/b.wav\r\n";
        assert_eq!(
            playlist_lines(body, "m3u"),
            vec!["C:/music/a.wav", "C:/music/b.wav"]
        );
    }

    #[test]
    fn pls_reads_only_the_file_keys() {
        let body =
            "[playlist]\nNumberOfEntries=2\nFile1 = C:/a.wav \nTitle1=first\nFile2=C:/b.wav\n";
        assert_eq!(playlist_lines(body, "pls"), vec!["C:/a.wav", "C:/b.wav"]);
        // A `File` key with nothing after the '=' contributes nothing, as in the C++'s bounds
        // check, and so does a line without '=' at all.
        assert!(playlist_lines("File1=\nFile2\nFile3 x", "pls").is_empty());
    }

    #[test]
    fn json_import_takes_paths_and_ignores_the_rest() {
        let body = r#"{"tracks":[{"path":"C:/a.wav"},{"title":"no path"},"junk"]}"#;
        assert_eq!(json_entries(body).expect("json"), vec!["C:/a.wav"]);
        assert!(json_entries("{}").expect("no tracks key").is_empty());
        assert!(json_entries("[]").expect("not an object").is_empty());
    }

    #[test]
    fn a_broken_json_file_is_corrupt_not_missing() {
        let err = json_entries("{\"tracks\": [").expect_err("parse");
        assert_eq!(err.code, StatusCode::Corrupt);
        assert!(
            err.message.starts_with("JSON parse error: "),
            "{}",
            err.message
        );
    }

    #[test]
    fn the_stem_is_the_default_playlist_name() {
        assert_eq!(file_stem(std::path::Path::new("C:/x/mix.m3u")), "mix");
        assert_eq!(
            file_stem(std::path::Path::new("noextension")),
            "noextension"
        );
    }
}
