//! The engine-free writes, driven through `Service::dispatch` against a store the daemon
//! opened: history, bookmarks, lyrics, rating, library removal and the playlist family.
//!
//! As in `tests/queues.rs`, assertions are on decoded replies, on rows read back through a
//! second connection, and on the status sequence -- the last because these handlers are the ones
//! that must *not* wake a `status --watch` client.

use std::fs;

use kanariv_db::{Store, TrackRow};
use kanariv_ipc::{Command, Payload, Reply, Service, Status, StatusCode};

use kanariv_service::{Daemon, Options};

fn options(root: &std::path::Path) -> Options {
    let _ = fs::create_dir_all(root);
    Options {
        db_path: root.join("library.db"),
        socket_path: String::new(),
        pid_path: root.join("kanariv.pid"),
        lock_path: root.join("kanariv.lock"),
        config_path: root.join("config.json"),
        version: "2.0.0".to_string(),
        repeat_default: kanariv_ipc::model::RepeatMode::Off,
        core: kanariv_service::CoreMode::Off,
        log_level: 2,
    }
}

fn root_for(tag: &str) -> std::path::PathBuf {
    static SERIAL: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
    let serial = SERIAL.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let root = std::env::temp_dir().join(format!(
        "kanariv-writes-{tag}-{}-{serial}",
        std::process::id()
    ));
    // Windows recycles pids, so this name can already hold a previous run's
    // database, and a test that expects an empty library inherits rows it never
    // wrote. `options` re-creates the directory.
    let _ = fs::remove_dir_all(&root);
    root
}

/// The daemon's own connection plus a probe on the same file, so a test can seed rows and read
/// them back without asking the daemon for its store.
fn world(tag: &str) -> (std::path::PathBuf, Daemon, Store) {
    let root = root_for(tag);
    let db = root.join("library.db");
    let daemon = Daemon::new(options(&root), Some(Store::open(&db).expect("store")));
    let probe = Store::open(&db).expect("probe");
    (root, daemon, probe)
}

fn ask(daemon: &Daemon, command: &Command) -> Reply {
    let value = daemon.dispatch(command).expect("reply");
    Payload::from_json(&value).expect("payload").reply
}

fn ok(daemon: &Daemon, command: &Command) {
    assert!(
        matches!(ask(daemon, command), Reply::Empty),
        "{command:?} should answer Empty"
    );
}

fn fail(daemon: &Daemon, command: &Command) -> (StatusCode, String) {
    let err = daemon.dispatch(command).expect_err("error");
    (err.code, err.message)
}

fn seed(store: &Store) -> Vec<i64> {
    ["C:/a.flac", "C:/b.flac", "C:/c.flac"]
        .iter()
        .map(|path| {
            let mut fingerprint = [0_u8; 32];
            for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
                *slot = byte;
            }
            store
                .insert_track(&TrackRow {
                    path: (*path).to_string(),
                    title: format!("T {path}"),
                    artist: (*path).to_string(),
                    duration: 10.0,
                    fingerprint,
                    ..TrackRow::default()
                })
                .expect("seed track")
        })
        .collect()
}

fn status(daemon: &Daemon) -> Status {
    let Reply::Status(status) = ask(daemon, &Command::StatusReq) else {
        panic!("status reply");
    };
    status
}

fn sequence(daemon: &Daemon) -> u64 {
    daemon
        .state()
        .sequence
        .load(std::sync::atomic::Ordering::Acquire)
}

fn queue_ids(daemon: &Daemon) -> Vec<i64> {
    let Reply::QueueTracks(tracks) = ask(
        daemon,
        &Command::QueueList {
            order: "added".to_string(),
        },
    ) else {
        panic!("queue tracks");
    };
    tracks.iter().map(|track| track.id).collect()
}

#[test]
fn a_bookmark_validates_position_then_track_then_row() {
    let (_root, daemon, store) = world("bookmark");
    let ids = seed(&store);

    let (code, message) = fail(
        &daemon,
        &Command::BookmarkAdd {
            position_ms: -1,
            note: String::new(),
            track_id: Some(ids[0]),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "bookmark: negative position");

    // No `--track` and nothing playing: the position check already passed, so this is the
    // current-track error, not the row lookup's.
    let (code, message) = fail(
        &daemon,
        &Command::BookmarkAdd {
            position_ms: 1_000,
            note: String::new(),
            track_id: None,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "no current track");

    let (code, _) = fail(
        &daemon,
        &Command::BookmarkAdd {
            position_ms: 1_000,
            note: String::new(),
            track_id: Some(9_999),
        },
    );
    assert_eq!(code, StatusCode::NotFound, "the store's empty NotFound");

    ok(
        &daemon,
        &Command::BookmarkAdd {
            position_ms: 12_000,
            note: "marked".to_string(),
            track_id: Some(ids[0]),
        },
    );
    let Reply::Bookmarks(list) = ask(
        &daemon,
        &Command::BookmarkList {
            track_id: Some(ids[0]),
        },
    ) else {
        panic!("bookmarks");
    };
    assert_eq!(list.len(), 1);
    assert_eq!(
        (list[0].position_ms, list[0].note.as_str()),
        (12_000, "marked")
    );
    let id = list[0].id;

    ok(&daemon, &Command::BookmarkRemove { id });
    let (code, _) = fail(&daemon, &Command::BookmarkRemove { id });
    assert_eq!(code, StatusCode::NotFound, "already gone");
}

#[test]
fn lyrics_need_text_and_a_row_but_removal_neither() {
    let (_root, daemon, store) = world("lyrics");
    let ids = seed(&store);

    let (code, message) = fail(
        &daemon,
        &Command::LyricsSet {
            lrc_text: String::new(),
            is_synced: true,
            source: "manual".to_string(),
            track_id: Some(ids[0]),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "lyrics: empty text");

    let (code, message) = fail(
        &daemon,
        &Command::LyricsSet {
            lrc_text: "line".to_string(),
            is_synced: false,
            source: String::new(),
            track_id: Some(9_999),
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "", "the setter checks the row exists");

    ok(
        &daemon,
        &Command::LyricsSet {
            lrc_text: "[00:01.00] first line".to_string(),
            is_synced: true,
            source: "manual".to_string(),
            track_id: Some(ids[1]),
        },
    );
    let Reply::Lyrics(row) = ask(
        &daemon,
        &Command::LyricsGet {
            track_id: Some(ids[1]),
        },
    ) else {
        panic!("lyrics");
    };
    assert_eq!(row.lrc_text, "[00:01.00] first line");
    assert!(row.is_synced);
    assert_eq!(row.source, "manual");

    ok(
        &daemon,
        &Command::LyricsRemove {
            track_id: Some(ids[1]),
        },
    );
    // Removing twice is the store's `NotFound`, and the lyrics repo is the one place the C++ db
    // layer carries a message -- which is also what an unknown track gets, since the remover,
    // unlike the setter, never looks the row up.
    let (code, message) = fail(
        &daemon,
        &Command::LyricsRemove {
            track_id: Some(ids[1]),
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "no lyrics for track");
}

#[test]
fn a_rating_is_range_checked_before_the_row_is_looked_up() {
    let (_root, daemon, store) = world("rate");
    let ids = seed(&store);

    let (code, message) = fail(
        &daemon,
        &Command::TrackRate {
            track_id: 0,
            rating: 3,
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "track rate: invalid id");

    let (code, message) = fail(
        &daemon,
        &Command::TrackRate {
            track_id: ids[0],
            rating: 6,
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "track rate: rating must be 0..5");

    let (code, message) = fail(
        &daemon,
        &Command::TrackRate {
            track_id: 9_999,
            rating: 4,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "track not found: 9999", "the handler names the id");

    ok(
        &daemon,
        &Command::TrackRate {
            track_id: ids[0],
            rating: 4,
        },
    );
    assert_eq!(store.get_track(ids[0]).expect("row").rating, 4);
    ok(
        &daemon,
        &Command::TrackRate {
            track_id: ids[0],
            rating: 0,
        },
    );
    assert_eq!(store.get_track(ids[0]).expect("row").rating, 0);
}

#[test]
fn a_library_row_leaves_by_id_or_by_either_path_spelling() {
    let (root, daemon, store) = world("library-remove");
    let ids = seed(&store);

    // By id.
    ok(
        &daemon,
        &Command::LibraryRemove {
            query: ids[0].to_string(),
        },
    );
    assert!(store.get_track(ids[0]).is_err());

    // By the stored spelling.
    ok(
        &daemon,
        &Command::LibraryRemove {
            query: "C:/b.flac".to_string(),
        },
    );
    assert!(store.get_track(ids[1]).is_err());

    // The C++'s flip is one-directional per platform: `/` -> `\` on Windows,
    // `\` -> `/` on Unix.
    let (stored_d, query_d) = if cfg!(windows) {
        (r"C:\d.flac", "C:/d.flac")
    } else {
        ("C:/d.flac", r"C:\d.flac")
    };
    let mut fingerprint = [0_u8; 32];
    for (slot, byte) in fingerprint.iter_mut().zip(stored_d.bytes()) {
        *slot = byte;
    }
    let d = store
        .insert_track(&TrackRow {
            path: stored_d.to_string(),
            title: "d".to_string(),
            duration: 10.0,
            fingerprint,
            ..TrackRow::default()
        })
        .expect("native row");
    ok(
        &daemon,
        &Command::LibraryRemove {
            query: query_d.to_string(),
        },
    );
    assert!(
        store.get_track(d).is_err(),
        "found through the swapped separators"
    );

    // A padded query reaches the third candidate, the trimmed form.
    ok(
        &daemon,
        &Command::LibraryRemove {
            query: "  C:/c.flac 	".to_string(),
        },
    );
    assert_eq!(
        store
            .list_tracks(None)
            .expect("rows")
            .iter()
            .map(|row| row.id)
            .collect::<Vec<_>>(),
        Vec::<i64>::new(),
        "id, path, swapped separators and trimmed path all remove"
    );

    let (code, message) = fail(
        &daemon,
        &Command::LibraryRemove {
            query: "nothing".to_string(),
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "track not found: nothing");

    let (code, message) = fail(
        &daemon,
        &Command::LibraryRemove {
            query: String::new(),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "library remove: missing id");
    let _ = &root;
}

#[test]
fn clearing_history_empties_it_and_wakes_nobody() {
    let (_root, daemon, store) = world("history-clear");
    let ids = seed(&store);
    store
        .mark_played(ids[0], 1, 2, 1_000, 100.0, 1)
        .expect("history row");
    store
        .mark_played(ids[1], 3, 4, 1_000, 100.0, 1)
        .expect("history row");
    let Reply::History(rows) = ask(&daemon, &Command::HistoryList { limit: Some(5) }) else {
        panic!("history");
    };
    assert_eq!(rows.len(), 2);

    let before = sequence(&daemon);
    ok(&daemon, &Command::HistoryClear);
    let Reply::History(rows) = ask(&daemon, &Command::HistoryList { limit: Some(5) }) else {
        panic!("history");
    };
    assert!(rows.is_empty(), "cleared");
    assert_eq!(
        sequence(&daemon),
        before,
        "a write that changes no playback state wakes no watcher"
    );
}

#[test]
fn none_of_the_store_only_writes_bump_the_status_sequence() {
    let (_root, daemon, store) = world("sequence");
    let ids = seed(&store);
    let before = sequence(&daemon);
    ok(
        &daemon,
        &Command::BookmarkAdd {
            position_ms: 500,
            note: String::new(),
            track_id: Some(ids[0]),
        },
    );
    ok(
        &daemon,
        &Command::LyricsSet {
            lrc_text: "text".to_string(),
            is_synced: false,
            source: String::new(),
            track_id: Some(ids[1]),
        },
    );
    ok(
        &daemon,
        &Command::TrackRate {
            track_id: ids[2],
            rating: 2,
        },
    );
    ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "mix".to_string(),
            smart_query: String::new(),
        },
    );
    assert_eq!(
        sequence(&daemon),
        before,
        "the C++ calls noteStateChanged in none of these handlers"
    );
}

#[test]
fn a_playlist_names_itself_and_a_smart_query_makes_it_type_one() {
    let (_root, daemon, store) = world("playlist-create");
    let (code, message) = fail(
        &daemon,
        &Command::PlaylistCreate {
            name: String::new(),
            smart_query: String::new(),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "playlist create: missing name");

    let Reply::PlaylistCreated { id, name } = ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "favorites".to_string(),
            smart_query: "rating > 3".to_string(),
        },
    ) else {
        panic!("created");
    };
    assert_eq!((id, name.as_str()), (1, "favorites"));
    let row = store.get_playlist(id).expect("playlist");
    assert_eq!(row.playlist_type, 1, "a smart query is what makes it smart");
    assert_eq!(row.smart_query, "rating > 3");

    // Duplicate names are allowed: the table has no unique index on `name`.
    ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "favorites".to_string(),
            smart_query: String::new(),
        },
    );
    assert_eq!(store.list_playlists().expect("rows").len(), 2);
}

#[test]
fn a_playlist_holds_a_track_at_most_once() {
    let (_root, daemon, store) = world("playlist-add");
    let ids = seed(&store);
    let Reply::PlaylistCreated { id, .. } = ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "mix".to_string(),
            smart_query: String::new(),
        },
    ) else {
        panic!("created");
    };

    ok(
        &daemon,
        &Command::PlaylistAdd {
            pid: id,
            track_id: ids[0],
        },
    );
    let (code, message) = fail(
        &daemon,
        &Command::PlaylistAdd {
            pid: id,
            track_id: ids[0],
        },
    );
    assert_eq!(code, StatusCode::AlreadyExists);
    assert_eq!(message, "already on playlist");

    let (code, _) = fail(
        &daemon,
        &Command::PlaylistAdd {
            pid: 9_999,
            track_id: ids[1],
        },
    );
    assert_eq!(code, StatusCode::NotFound, "unknown playlist");
    let (code, _) = fail(
        &daemon,
        &Command::PlaylistAdd {
            pid: id,
            track_id: 9_999,
        },
    );
    assert_eq!(code, StatusCode::NotFound, "unknown track");

    let Reply::PlaylistData { tracks, format } = ask(&daemon, &Command::PlaylistTracks { pid: id })
    else {
        panic!("tracks");
    };
    assert_eq!(tracks.len(), 1);
    assert_eq!(format, "", "PlaylistTracks leaves the format empty");
}

#[test]
fn renaming_and_deleting_a_playlist_use_the_same_empty_name_text() {
    let (_root, daemon, store) = world("playlist-rename");
    let Reply::PlaylistCreated { id, .. } = ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "mix".to_string(),
            smart_query: String::new(),
        },
    ) else {
        panic!("created");
    };
    for command in [
        Command::PlaylistRename {
            pid: id,
            new_name: String::new(),
        },
        Command::PlaylistSave {
            name: String::new(),
            queue_id: None,
        },
    ] {
        let (code, message) = fail(&daemon, &command);
        assert_eq!(code, StatusCode::InvalidArg);
        assert_eq!(message, "empty playlist name", "{command:?}");
    }
    ok(
        &daemon,
        &Command::PlaylistRename {
            pid: id,
            new_name: "better".to_string(),
        },
    );
    assert_eq!(store.get_playlist(id).expect("row").name, "better");
    ok(&daemon, &Command::PlaylistDelete { pid: id });
    let (code, _) = fail(&daemon, &Command::PlaylistDelete { pid: id });
    assert_eq!(code, StatusCode::NotFound, "the second delete finds no row");
}

#[test]
fn saving_a_queue_deduplicates_into_a_new_playlist() {
    let (_root, daemon, store) = world("playlist-save");
    let ids = seed(&store);
    // A queue may hold a track twice; a playlist may not.
    store
        .replace_all(1, &[ids[0], ids[1], ids[0]])
        .expect("queue rows");

    ok(
        &daemon,
        &Command::PlaylistSave {
            name: "saved".to_string(),
            queue_id: None,
        },
    );
    let rows = store.list_playlists().expect("playlists");
    let saved = rows.iter().find(|row| row.name == "saved").expect("row");
    let tracks = store.playlist_tracks(saved.id).expect("tracks");
    assert_eq!(
        tracks.iter().map(|row| row.id).collect::<Vec<_>>(),
        vec![ids[0], ids[1]],
        "the second copy of the first track is dropped"
    );

    // A queue id that does not exist is the store's own outcome, forwarded unchanged.
    let Reply::PlaylistCreated { id: pid, .. } = ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "empty".to_string(),
            smart_query: String::new(),
        },
    ) else {
        panic!("created");
    };
    let _ = pid;
    ask(
        &daemon,
        &Command::PlaylistSave {
            name: "from-empty-queue".to_string(),
            queue_id: Some(2),
        },
    );
}

#[test]
fn export_echoes_the_format_and_lists_the_rows() {
    let (_root, daemon, store) = world("playlist-export");
    let ids = seed(&store);
    let Reply::PlaylistCreated { id: pid, .. } = ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "mix".to_string(),
            smart_query: String::new(),
        },
    ) else {
        panic!("created");
    };
    ok(
        &daemon,
        &Command::PlaylistAdd {
            pid,
            track_id: ids[2],
        },
    );
    let Reply::PlaylistData { tracks, format } = ask(
        &daemon,
        &Command::PlaylistExport {
            pid,
            path: "unused-by-the-daemon.m3u".to_string(),
            format: "json".to_string(),
        },
    ) else {
        panic!("data");
    };
    assert_eq!(
        format, "json",
        "the daemon hands the format back for the CLI to write by"
    );
    assert_eq!(
        tracks.iter().map(|t| t.id).collect::<Vec<_>>(),
        vec![ids[2]]
    );
}

#[test]
fn import_reads_m3u_and_pls_and_counts_every_outcome() {
    let (root, daemon, store) = world("playlist-import");
    let ids = seed(&store);

    let m3u = root.join("road.m3u");
    fs::write(
        &m3u,
        format!(
            "#EXTM3U\n#EXTINF:10,x\n{}\n{}\n\nC:/nowhere.wav\n",
            "C:/a.flac", "C:/b.flac"
        ),
    )
    .expect("m3u");
    let Reply::PlaylistImportReport {
        pid,
        name,
        tracks,
        matched,
        skipped,
        duplicates,
    } = ask(
        &daemon,
        &Command::PlaylistImport {
            path: m3u.to_string_lossy().into_owned(),
            name: None,
        },
    )
    else {
        panic!("report");
    };
    assert_eq!(name, "road", "the file stem is the default name");
    assert_eq!(
        (matched, skipped, duplicates),
        (2, 1, 0),
        "two rows matched, one path was not in the library"
    );
    assert_eq!(
        tracks.iter().map(|t| t.id).collect::<Vec<_>>(),
        vec![ids[0], ids[1]]
    );
    assert_eq!(store.playlist_tracks(pid).expect("rows").len(), 2);

    // A repeated line counts as a duplicate, and a slash-spelled line finds a row stored with the
    // separators the other way -- the one direction the C++'s flip covers.
    let mut native_bytes = [0_u8; 32];
    for (slot, byte) in native_bytes.iter_mut().zip(r"C:\z.flac".bytes()) {
        *slot = byte;
    }
    let (stored_z, native) = if cfg!(windows) {
        (r"C:\z.flac", "C:/z.flac")
    } else {
        ("C:/z.flac", r"C:\z.flac")
    };
    store
        .insert_track(&TrackRow {
            path: stored_z.to_string(),
            title: "z".to_string(),
            duration: 10.0,
            fingerprint: native_bytes,
            ..TrackRow::default()
        })
        .expect("native row");
    let pls = root.join("set.pls");
    fs::write(
        &pls,
        format!("[playlist]\nNumberOfEntries=3\nFile1={native}\nFile2=C:/b.flac\nTitle2=ignored\nFile3=C:/b.flac\n"),
    )
    .expect("pls");
    let Reply::PlaylistImportReport {
        name,
        matched,
        skipped,
        duplicates,
        tracks,
        ..
    } = ask(
        &daemon,
        &Command::PlaylistImport {
            path: pls.to_string_lossy().into_owned(),
            name: Some("explicit".to_string()),
        },
    )
    else {
        panic!("report");
    };
    assert_eq!(name, "explicit");
    assert_eq!(
        (matched, skipped, duplicates),
        (2, 0, 1),
        "the separator swap found the row, and the repeat line was a duplicate"
    );
    assert_eq!(tracks.len(), 2, "the report carries the rows it inserted");
}

#[test]
fn import_reads_json_and_reports_what_it_could_not_use() {
    let (root, daemon, store) = world("playlist-import-json");
    seed(&store);

    let json = root.join("list.json");
    fs::write(
        &json,
        r#"{"tracks":[{"path":"C:/b.flac"},{"title":"no path"}]}"#,
    )
    .expect("json");
    let Reply::PlaylistImportReport { matched, .. } = ask(
        &daemon,
        &Command::PlaylistImport {
            path: json.to_string_lossy().into_owned(),
            name: None,
        },
    ) else {
        panic!("report");
    };
    assert_eq!(matched, 1, "an entry without a path is not a track");

    let (code, message) = fail(
        &daemon,
        &Command::PlaylistImport {
            path: root.join("gone.m3u").to_string_lossy().into_owned(),
            name: None,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(
        message,
        format!("file not found: {}", root.join("gone.m3u").display())
    );

    let orphan = root.join("orphan.m3u");
    fs::write(&orphan, "C:/nothing-at-all.flac\n").expect("orphan");
    let (code, message) = fail(
        &daemon,
        &Command::PlaylistImport {
            path: orphan.to_string_lossy().into_owned(),
            name: None,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "no matching tracks found in library");
}

#[test]
fn load_copies_a_playlist_into_a_queue_and_replaces_when_asked() {
    let (_root, daemon, store) = world("playlist-load");
    let ids = seed(&store);
    store.enqueue(1, ids[2], -1).expect("enqueue");
    let Reply::PlaylistCreated { id: pid, .. } = ask(
        &daemon,
        &Command::PlaylistCreate {
            name: "mix".to_string(),
            smart_query: String::new(),
        },
    ) else {
        panic!("created");
    };
    for track in [ids[0], ids[1]] {
        ok(
            &daemon,
            &Command::PlaylistAdd {
                pid,
                track_id: track,
            },
        );
    }

    let Reply::PlaylistLoaded { queue_id, status } = ask(
        &daemon,
        &Command::PlaylistLoad {
            pid,
            play: false,
            replace: false,
        },
    ) else {
        panic!("loaded");
    };
    assert_eq!(queue_id, 2, "the load made a new queue");
    assert_eq!(
        status.q_size, 1,
        "the embedded status is the engine's active queue, which a load without --play leaves alone"
    );
    assert_eq!(
        store
            .queue_tracks(queue_id)
            .expect("rows")
            .iter()
            .map(|row| row.id)
            .collect::<Vec<_>>(),
        vec![ids[0], ids[1]]
    );
    assert_eq!(
        store.get_queue(queue_id).expect("queue").name,
        "playlist: mix",
        "the queue is named after the playlist"
    );

    // Replace keeps the active queue id and rewrites its contents.
    // Switching answers with the status, as `queue switch` always does.
    ask(&daemon, &Command::QueueSwitch { qid: queue_id });
    let Reply::PlaylistLoaded { queue_id: same, .. } = ask(
        &daemon,
        &Command::PlaylistLoad {
            pid,
            play: false,
            replace: true,
        },
    ) else {
        panic!("loaded");
    };
    assert_eq!(same, queue_id, "replace fills the active queue in place");
    assert_eq!(queue_ids(&daemon), vec![ids[0], ids[1]]);
    assert_eq!(
        store.list_queues().expect("queues").len(),
        2,
        "and no third queue appeared"
    );
}

/// `playlist load --play` gets its switch and its start from the engine, so a core-less
/// daemon refuses once the playlist has resolved and before any queue exists: the request
/// either means a loaded queue that plays, or no storage change at all.
#[test]
fn loading_to_play_stays_with_the_engine() {
    let (_root, daemon, store) = world("playlist-play");
    let ids = seed(&store);
    let pid = store
        .create_playlist_from_tracks("mix", &[ids[1]])
        .expect("playlist");
    let (code, message) = fail(
        &daemon,
        &Command::PlaylistLoad {
            pid,
            play: true,
            replace: false,
        },
    );
    assert_eq!(code, StatusCode::Unsupported);
    assert!(
        message.contains("without the engine"),
        "the transport is the phase that owns `--play`: {message}"
    );
    assert_eq!(
        store.list_queues().expect("queues").len(),
        1,
        "a request this daemon cannot honour changes nothing"
    );

    // The store's answer still comes first: a playlist that is not there is not reported as
    // a missing engine.
    let (code, _) = fail(
        &daemon,
        &Command::PlaylistLoad {
            pid: 99,
            play: true,
            replace: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
}

#[test]
fn preview_validates_on_daemon_without_touching_queue() {
    let (_root, daemon, _store) = world("preview");
    let cmd = Command::Preview {
        file: "C:/a.flac".to_string(),
    };
    if cfg!(feature = "core") {
        let err = daemon
            .dispatch(&cmd)
            .expect_err("missing preview file should fail");
        assert_eq!(err.code, kanariv_ipc::StatusCode::NotFound);
    } else {
        ok(&daemon, &cmd);
    }
    assert_eq!(status(&daemon).q_size, 0);
}

/// The five playlist entry points that resolve the row, plus lyrics removal: each answers with
/// the C++ db layer's text, which is empty except for the lyrics one. The live diff caught all of
/// them carrying a Rust-side invention.
#[test]
fn an_unknown_playlist_answers_the_databases_own_not_found() {
    let (_root, daemon, _store) = world("playlist-absent");
    for command in [
        Command::PlaylistTracks { pid: 7 },
        Command::PlaylistExport {
            pid: 7,
            path: String::new(),
            format: "m3u".to_string(),
        },
        Command::PlaylistRename {
            pid: 7,
            new_name: "x".to_string(),
        },
        Command::PlaylistDelete { pid: 7 },
        Command::PlaylistLoad {
            pid: 7,
            play: false,
            replace: false,
        },
    ] {
        let (code, message) = fail(&daemon, &command);
        assert_eq!(code, StatusCode::NotFound, "{command:?}");
        assert_eq!(message, "", "{command:?}");
    }

    let (code, message) = fail(&daemon, &Command::LyricsRemove { track_id: Some(7) });
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "no lyrics for track");
}

/// The commands the media, tag-writer and engine phases still own answer `Unsupported` by name;
/// only an unrouted command may report a fall-through.
#[test]
fn an_unported_command_says_which_phase_owns_it() {
    let (root, daemon, _store) = world("unported");
    for (command, phase) in [
        (
            // A path that exists, because `library add` answers for a missing one before it
            // asks for a core: the refusal a client should hear is the one about its path.
            Command::LibraryAdd {
                path: root.join("library.db").to_string_lossy().replace('\\', "/"),
                recursive: false,
            },
            // The add itself is this daemon's: extension gate, tag text and row are Rust.
            // What it cannot do without a core is measure the file, same as the tag writes.
            "file probe",
        ),
        (
            Command::LibraryScan {
                path: None,
                full_hash: false,
            },
            // The walk and rows are Rust's, but without the core it cannot measure files.
            "file probe",
        ),
        (
            Command::LibraryAnalyze {
                library_id: None,
                reanalyze: false,
            },
            "file probe",
        ),
        (
            Command::TagEdit {
                id: 1,
                field: "title".to_string(),
                value: "x".to_string(),
            },
            // The writer is this daemon's own; what it cannot do without a core is measure
            // the file it rewrote, which is the row's persisted half.
            "file probe",
        ),
        (
            Command::BookmarkGoto { id: 1 },
            "daemon started without the engine",
        ),
        (
            Command::PlayFiles {
                paths: vec![{
                    let p = root.join("play.wav");
                    fs::write(&p, b"x").expect("fixture");
                    p.to_string_lossy().replace('\\', "/")
                }],
                save: false,
            },
            "daemon started without the engine",
        ),
        (
            Command::DeviceList,
            "device control requires the core bridge",
        ),
    ] {
        let (code, message) = fail(&daemon, &command);
        assert_eq!(code, StatusCode::Unsupported, "{command:?}");
        assert!(
            message.contains(phase),
            "{command:?} -> {message} should name {phase}"
        );
        assert!(
            !message.contains("fell through"),
            "{command:?} -> {message}"
        );
    }
}

/// The maintenance pass through the daemon: the report counts, a dry run changes nothing, and a
/// real prune deletes rows and only rows.
#[test]
fn maintenance_reports_missing_rows_and_prunes_only_what_stays_gone() {
    let (root, daemon, store) = world("maintenance");
    let here = root.join("here.wav");
    fs::write(&here, "x").expect("file");
    let shared = "C:/kanariv-daemon-shared.wav".to_string();
    let paths = [
        here.to_string_lossy().into_owned(),
        "C:/kanariv-daemon-gone.wav".to_string(),
        shared.clone(),
        shared,
    ];
    for (index, path) in paths.iter().enumerate() {
        let mut fingerprint = [0_u8; 32];
        for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
            *slot = byte;
        }
        // `tracks.fingerprint` is unique, so two rows on one path differ in the last byte.
        fingerprint[31] = u8::try_from(index).unwrap_or(u8::MAX);
        store
            .insert_track(&TrackRow {
                path: path.clone(),
                title: format!("m{index}"),
                fingerprint,
                ..TrackRow::default()
            })
            .expect("row");
    }

    let report = |action: &str, dry_run: bool| {
        let reply = ask(
            &daemon,
            &Command::LibraryMaintenance {
                action: action.to_string(),
                dry_run,
                library_id: 1,
            },
        );
        match reply {
            Reply::LibraryMaintenanceReport {
                tracks_checked,
                missing_tracks,
                duplicate_groups,
                duplicate_tracks,
            } => (
                tracks_checked,
                missing_tracks.iter().map(|row| row.id).collect::<Vec<_>>(),
                duplicate_groups,
                duplicate_tracks,
            ),
            other => panic!("report, got {other:?}"),
        }
    };
    let want = (4_u64, vec![2_i64, 3, 4], 1_u64, 1_u64);
    assert_eq!(report("report", false), want, "the files that are gone");
    assert_eq!(report("prune", true), want, "and a preview says the same");
    assert_eq!(
        store.list_tracks(None).expect("rows").len(),
        4,
        "having changed nothing"
    );

    ok(
        &daemon,
        &Command::LibraryMaintenance {
            action: "prune".to_string(),
            dry_run: false,
            library_id: 1,
        },
    );
    assert_eq!(
        store
            .list_tracks(None)
            .expect("rows")
            .iter()
            .map(|row| row.path.clone())
            .collect::<Vec<_>>(),
        vec![here.to_string_lossy().into_owned()],
        "the surviving row is the one with a file"
    );

    let (code, message) = fail(
        &daemon,
        &Command::LibraryMaintenance {
            action: "clean".to_string(),
            dry_run: false,
            library_id: 1,
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(
        message,
        "library maintenance: unknown action 'clean' (expected 'report' or 'prune')"
    );

    let (code, message) = fail(
        &daemon,
        &Command::LibraryMaintenance {
            action: "report".to_string(),
            dry_run: false,
            library_id: 9,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "library not found");
    let _ = fs::remove_file(&here);
}
