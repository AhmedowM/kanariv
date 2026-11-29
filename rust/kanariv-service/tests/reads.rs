//! The read handlers, against a store the daemon actually opened.
//!
//! The wire text is the point: the C++ daemon's replies, defaults and error
//! messages are what a client sees, so every assertion here is on a decoded reply
//! or an error code plus message, not on internal state.

use kanariv_db::{Store, TrackRow};
use kanariv_ipc::{Payload, Reply, Service, StatusCode};
use kanariv_service::{Daemon, Options};

fn options(root: &str) -> Options {
    let root = std::env::temp_dir().join(format!("kanariv-reads-{root}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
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

fn daemon(store: Store) -> Daemon {
    Daemon::new(options("store"), Some(store))
}

fn track(path: &str, artist: &str, album: &str, genre: &str) -> TrackRow {
    let mut fingerprint = [0_u8; 32];
    for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
        *slot = byte;
    }
    TrackRow {
        path: path.to_string(),
        title: format!("T {artist}"),
        fingerprint,
        duration: 10.0,
        artist: artist.to_string(),
        album: album.to_string(),
        genre: genre.to_string(),
        ..TrackRow::default()
    }
}

fn seeded() -> Store {
    let store = Store::open_in_memory().expect("open");
    for (path, artist, album, genre) in [
        ("C:/a.flac", "Ann", "Alpha", "rock"),
        ("C:/b.flac", "Ben", "Beta", "jazz"),
        ("C:/c.flac", "Ann", "Gamma", "rock"),
    ] {
        store
            .insert_track(&track(path, artist, album, genre))
            .expect("seed track");
    }
    store
}

fn ask(daemon: &Daemon, command: &kanariv_ipc::Command) -> Reply {
    let value = daemon.dispatch(command).expect("reply");
    Payload::from_json(&value).expect("payload").reply
}

#[test]
fn queue_tracks_reads_the_active_queue_and_validates_order() {
    let store = seeded();
    // The active queue is the transport's, and a fresh database seeds queue 1.
    for path in ["C:/b.flac", "C:/a.flac"] {
        let id = store.find_by_path(path).expect("track").id;
        store.enqueue(1, id, -1).expect("enqueue");
    }
    let daemon = daemon(store);

    let Reply::QueueTracks(tracks) = ask(
        &daemon,
        &kanariv_ipc::Command::QueueList {
            order: String::new(),
        },
    ) else {
        panic!("expected queue tracks")
    };
    assert_eq!(
        tracks.iter().map(|t| t.path.as_str()).collect::<Vec<_>>(),
        vec!["C:/b.flac", "C:/a.flac"],
        "position order, and the default queue id is the active one"
    );

    let err = daemon
        .dispatch(&kanariv_ipc::Command::QueueList {
            order: "random".to_string(),
        })
        .expect_err("bad order");
    assert_eq!(err.code, StatusCode::InvalidArg);
    assert_eq!(err.message, "queue list: invalid order (added|playback)");
}

#[test]
fn queues_reports_counts_and_the_active_flag() {
    let store = seeded();
    let other = store.create_queue("other", 1).expect("queue");
    store
        .enqueue(other, store.find_by_path("C:/a.flac").unwrap().id, -1)
        .expect("enqueue");
    let daemon = daemon(store);

    let Reply::Queues(entries) = ask(&daemon, &kanariv_ipc::Command::QueueQueues) else {
        panic!("expected queues")
    };
    assert_eq!(entries.len(), 2);
    let default = entries.iter().find(|e| e.id == 1).expect("default queue");
    assert!(default.active, "the transport idles on the default queue");
    assert_eq!(default.tracks, 0);
    let other = entries.iter().find(|e| e.id == other).expect("other queue");
    assert_eq!(other.tracks, 1);
    assert!(!other.active);
}

#[test]
fn library_list_sorts_pages_and_filters() {
    let daemon = daemon(seeded());
    let list = |sort: &str, order: &str, limit: i32, offset: i32| {
        let Reply::Tracks(tracks) = ask(
            &daemon,
            &kanariv_ipc::Command::LibraryList {
                query: None,
                limit,
                offset,
                sort: sort.to_string(),
                order: order.to_string(),
                artist: None,
                album: None,
                genre: None,
                rating: None,
            },
        ) else {
            panic!("expected tracks")
        };
        tracks
    };
    assert_eq!(
        list("", "", 50, 0)
            .iter()
            .map(|t| t.path.as_str())
            .collect::<Vec<_>>(),
        vec!["C:/a.flac", "C:/b.flac", "C:/c.flac"]
    );
    // Titles are "T Ann", "T Ben", "T Ann", so `title DESC` puts Ben first and the two
    // Ann rows tie behind him -- the COLLATE NOCASE ordering the store implements.
    assert_eq!(
        list("title", "desc", 2, 0)
            .iter()
            .map(|t| t.path.as_str())
            .collect::<Vec<_>>(),
        vec!["C:/b.flac", "C:/a.flac"],
        "a tie keeps the id order SQLite gives it"
    );
    // An unknown field is not an error: the C++ falls back to the plain `ORDER BY id`
    // with no direction suffix at all.
    assert_eq!(
        list("nonsense", "desc", 50, 0)
            .iter()
            .map(|t| t.path.as_str())
            .collect::<Vec<_>>(),
        vec!["C:/a.flac", "C:/b.flac", "C:/c.flac"]
    );
    assert_eq!(list("", "", 2, 2).len(), 1);

    let Reply::Tracks(by_artist) = ask(
        &daemon,
        &kanariv_ipc::Command::LibraryList {
            query: None,
            limit: 50,
            offset: 0,
            sort: String::new(),
            order: String::new(),
            artist: Some("Ann".to_string()),
            album: None,
            genre: None,
            rating: None,
        },
    ) else {
        panic!("expected tracks")
    };
    assert_eq!(by_artist.len(), 2);
}

#[test]
fn library_search_answers_empty_as_success() {
    let daemon = daemon(seeded());
    let Reply::SearchResults { query, tracks } = ask(
        &daemon,
        &kanariv_ipc::Command::LibrarySearch {
            query: "nonesuch".to_string(),
            limit: 50,
        },
    ) else {
        panic!("expected search results")
    };
    assert_eq!(query, "nonesuch");
    assert!(tracks.is_empty(), "an empty match is not an error");

    let Reply::SearchResults { tracks, .. } = ask(
        &daemon,
        &kanariv_ipc::Command::LibrarySearch {
            query: "Ann".to_string(),
            limit: 1,
        },
    ) else {
        panic!("expected search results")
    };
    assert_eq!(tracks.len(), 1, "the limit is honoured");
}

#[test]
fn library_stats_engages_only_the_groups_that_were_asked_for() {
    let store = seeded();
    let id = store.find_by_path("C:/b.flac").unwrap().id;
    store.mark_played(id, 1, 2, 10_000, 100.0, 0).expect("play");
    let daemon = daemon(store);

    let Reply::LibraryStats(stats) = ask(
        &daemon,
        &kanariv_ipc::Command::LibraryStats {
            top_tracks: None,
            top_albums: None,
            top_genres: None,
            top_artists: None,
        },
    ) else {
        panic!("expected stats")
    };
    assert_eq!(stats.tracks, 3);
    assert_eq!(stats.playlists, 0);
    assert_eq!(stats.total_duration_ms, 30_000);
    assert_eq!(stats.total_play_time_ms, 10_000);
    assert!(stats.top_tracks.is_none() && stats.top_artists.is_none());

    let Reply::LibraryStats(full) = ask(
        &daemon,
        &kanariv_ipc::Command::LibraryStats {
            top_tracks: Some(0),
            top_albums: Some(0),
            top_genres: Some(5),
            top_artists: Some(5),
        },
    ) else {
        panic!("expected stats")
    };
    assert_eq!(
        full.top_tracks.map(|v| v.len()),
        Some(0),
        "a zero request still emits the empty array"
    );
    assert!(full.top_albums.is_none(), "a group query does not");
    assert_eq!(
        full.top_genres.map(|v| v[0].name.clone()),
        Some("jazz".into())
    );
    assert_eq!(
        full.top_artists.map(|v| v[0].name.clone()),
        Some("Ben".into()),
        "plays DESC"
    );
}

#[test]
fn playlist_reads_answer_the_way_the_db_layer_does() {
    let store = seeded();
    let pid = store.create_playlist("mix", 0, "").expect("playlist");
    store
        .playlist_add_track(pid, store.find_by_path("C:/a.flac").unwrap().id, -1)
        .expect("add");
    let daemon = daemon(store);

    let Reply::Playlists(rows) = ask(&daemon, &kanariv_ipc::Command::PlaylistList) else {
        panic!("expected playlists")
    };
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].name, "mix");

    let Reply::PlaylistData { tracks, format } =
        ask(&daemon, &kanariv_ipc::Command::PlaylistTracks { pid })
    else {
        panic!("expected playlist data")
    };
    assert_eq!(tracks.len(), 1);
    assert_eq!(format, "", "the format key is written empty");

    // A playlist that does not exist is the db layer's message-less NotFound.
    let err = daemon
        .dispatch(&kanariv_ipc::Command::PlaylistTracks { pid: 999 })
        .expect_err("missing playlist");
    assert_eq!(err.code, StatusCode::NotFound);
    assert_eq!(err.message, "");
}

#[test]
fn history_and_bookmarks_default_and_report_their_own_way() {
    let store = seeded();
    let id = store.find_by_path("C:/a.flac").unwrap().id;
    for started in [1_i64, 2, 3] {
        store
            .mark_played(id, started, started + 1, 5_000, 50.0, 0)
            .expect("play");
    }
    store.bookmark_add(id, 1_500, "chorus").expect("bookmark");
    let daemon = daemon(store);

    let Reply::History(rows) = ask(
        &daemon,
        &kanariv_ipc::Command::HistoryList { limit: Some(2) },
    ) else {
        panic!("expected history")
    };
    assert_eq!(rows.len(), 2);
    assert_eq!(rows[0].started_at, 3, "newest first");

    let err = daemon
        .dispatch(&kanariv_ipc::Command::BookmarkList { track_id: None })
        .expect_err("nothing is playing");
    assert_eq!(err.code, StatusCode::NotFound);
    assert_eq!(err.message, "no current track");

    let Reply::Bookmarks(rows) = ask(
        &daemon,
        &kanariv_ipc::Command::BookmarkList { track_id: Some(id) },
    ) else {
        panic!("expected bookmarks")
    };
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].note, "chorus");
}

#[test]
fn lyrics_missing_is_the_db_layers_text() {
    let store = seeded();
    let id = store.find_by_path("C:/a.flac").unwrap().id;
    let daemon = daemon(store);

    let err = daemon
        .dispatch(&kanariv_ipc::Command::LyricsGet { track_id: Some(id) })
        .expect_err("no lyrics row");
    assert_eq!(err.code, StatusCode::NotFound);
    assert_eq!(err.message, "no lyrics for track");
}

#[test]
fn lyrics_reads_the_stored_row() {
    let store = seeded();
    let id = store.find_by_path("C:/a.flac").unwrap().id;
    store
        .lyrics_set(id, "[00:01.00]hi", true, "local")
        .expect("lyrics");
    let daemon = daemon(store);
    let Reply::Lyrics(row) = ask(
        &daemon,
        &kanariv_ipc::Command::LyricsGet { track_id: Some(id) },
    ) else {
        panic!("expected lyrics")
    };
    assert_eq!(row.lrc_text, "[00:01.00]hi");
    assert!(row.is_synced);
}

#[test]
fn tag_get_resolves_id_or_path_and_defers_cover_art() {
    let store = seeded();
    let id = store.find_by_path("C:/b.flac").unwrap().id;
    let daemon = daemon(store);

    let err = daemon
        .dispatch(&kanariv_ipc::Command::TagGet {
            id: None,
            path: None,
            cover: false,
        })
        .expect_err("no selector");
    assert_eq!(err.code, StatusCode::InvalidArg);
    assert_eq!(err.message, "tag get: id or path required");

    let err = daemon
        .dispatch(&kanariv_ipc::Command::TagGet {
            id: Some(4242),
            path: None,
            cover: false,
        })
        .expect_err("no row");
    assert_eq!(err.code, StatusCode::NotFound);
    assert_eq!(err.message, "track not found: 4242");

    let by_id = ask(
        &daemon,
        &kanariv_ipc::Command::TagGet {
            id: Some(id),
            path: None,
            cover: false,
        },
    );
    let by_path = ask(
        &daemon,
        &kanariv_ipc::Command::TagGet {
            id: None,
            path: Some("C:/b.flac".to_string()),
            cover: false,
        },
    );
    for reply in [by_id, by_path] {
        let Reply::SingleTrack {
            track,
            cover_mime,
            cover_data,
        } = reply
        else {
            panic!("expected a single track")
        };
        assert_eq!(track.path, "C:/b.flac");
        assert_eq!(track.fingerprint.len(), 64, "hex on the wire");
        assert!(cover_mime.is_none() && cover_data.is_none());
    }

    let err = daemon
        .dispatch(&kanariv_ipc::Command::TagGet {
            id: Some(id),
            path: None,
            cover: true,
        })
        .expect_err("no cover art");
    assert_eq!(err.code, StatusCode::NotFound);
    assert_eq!(err.message, format!("tag get: no cover art for track {id}"));

    // A stored `cover_art_path` is read, MIME-typed, and base64-encoded.
    let cover_file =
        std::env::temp_dir().join(format!("kanariv-reads-cover-{}.png", std::process::id()));
    std::fs::write(&cover_file, b"\x89PNG\r\n\x1a\n").expect("cover file");
    let cover_store = Store::open_in_memory().expect("store");
    let cover_id = cover_store
        .insert_track(&TrackRow {
            path: "C:/covered.mp3".to_string(),
            title: "Covered".to_string(),
            fingerprint: [77; 32],
            cover_art_path: cover_file.to_string_lossy().replace('\\', "/"),
            ..TrackRow::default()
        })
        .expect("insert covered");
    let cover_daemon = self::daemon(cover_store);
    let covered = ask(
        &cover_daemon,
        &kanariv_ipc::Command::TagGet {
            id: Some(cover_id),
            path: None,
            cover: true,
        },
    );
    let _ = std::fs::remove_file(&cover_file);
    let kanariv_ipc::Reply::SingleTrack {
        cover_mime,
        cover_data,
        ..
    } = covered
    else {
        panic!("expected SingleTrack");
    };
    assert_eq!(cover_mime.as_deref(), Some("image/png"));
    assert_eq!(cover_data.as_deref(), Some("iVBORw0KGgo="));
}

#[test]
fn info_needs_a_loaded_track() {
    let daemon = daemon(seeded());
    let err = daemon
        .dispatch(&kanariv_ipc::Command::Info)
        .expect_err("nothing is playing");
    assert_eq!(err.code, StatusCode::NotFound);
    assert_eq!(err.message, "no track currently playing");
    // `Info` is not in `commandRunsWithoutDatabase`, so a storage-less daemon
    // answers the S4 gate instead of the handler's message.
    let gateless = Daemon::new(options("info-gate"), None);
    let err = gateless
        .dispatch(&kanariv_ipc::Command::Info)
        .expect_err("no storage");
    assert_eq!(err.code, StatusCode::State);
    assert_eq!(
        err.message,
        "database unavailable: command requires a database"
    );
}

#[test]
fn status_carries_the_loaded_track_and_the_active_queue() {
    let store = seeded();
    let qid = store.create_queue("mix", 1).expect("queue");
    let second = store.find_by_path("C:/b.flac").unwrap().id;
    for path in ["C:/a.flac", "C:/b.flac"] {
        let id = store.find_by_path(path).unwrap().id;
        store.enqueue(qid, id, -1).expect("enqueue");
    }
    // The engine's level has no other source: `EngineConfig` carries no volume, so the
    // record the daemon loads on attach is what a client sees.
    let opts = options("status-store");
    kanariv_db::StateStore::for_db(&opts.db_path)
        .save(&kanariv_db::EngineState {
            volume: 0.5,
            pre_mute_volume: 0.5,
            ..kanariv_db::EngineState::default()
        })
        .expect("seed the engine record");
    let daemon = Daemon::new(opts, Some(store));
    {
        let mut playback = daemon
            .state()
            .playback
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        playback.queue_id = qid;
        playback.track_id = second;
        drop(playback);
    }
    let Reply::Status(status) = ask(&daemon, &kanariv_ipc::Command::StatusReq) else {
        panic!("expected status")
    };
    assert_eq!(status.title, "T Ben");
    assert_eq!(status.path, "C:/b.flac");
    assert_eq!(status.q_size, 2, "the queue size comes from the database");
    assert_eq!(status.q_idx, 1, "and so does the cursor");
    assert_eq!(status.track_id, second);
    assert!(
        (f64::from(status.vol) - 0.5).abs() < f64::EPSILON,
        "the volume the record carried"
    );
}

#[test]
fn a_read_does_not_wake_a_status_wait() {
    let daemon = daemon(seeded());
    let before = daemon
        .state()
        .sequence
        .load(std::sync::atomic::Ordering::Acquire);
    ask(
        &daemon,
        &kanariv_ipc::Command::LibraryList {
            query: None,
            limit: 50,
            offset: 0,
            sort: String::new(),
            order: String::new(),
            artist: None,
            album: None,
            genre: None,
            rating: None,
        },
    );
    ask(&daemon, &kanariv_ipc::Command::QueueQueues);
    ask(
        &daemon,
        &kanariv_ipc::Command::LibraryStats {
            top_tracks: Some(3),
            top_albums: Some(3),
            top_genres: Some(3),
            top_artists: Some(3),
        },
    );
    assert_eq!(
        daemon
            .state()
            .sequence
            .load(std::sync::atomic::Ordering::Acquire),
        before,
        "S5: reads never bump the status sequence"
    );
}
