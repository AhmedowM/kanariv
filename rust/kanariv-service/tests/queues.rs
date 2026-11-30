//! The queue mutations, driven through `Service::dispatch` against a store the daemon
//! opened, with the engine record read back from disk.
//!
//! Two things make these tests worth having beyond the handler code: the C++ error texts are
//! the contract a client renders, and the four engine facts (active queue, cursor, permutation,
//! repeat mode) are only observable through a `status` reply, a `queue list --order playback`
//! reply, or the sidecar bytes -- so each test asserts on at least one of those rather than on
//! daemon internals.

use std::fs;

use kanariv_db::{Store, TrackRow};
use kanariv_ipc::model::RepeatMode;
use kanariv_ipc::{Command, Payload, Reply, Service, StatusCode};
use kanariv_service::{Daemon, Options};

/// Each test gets its own root: the runners share a process, and a root two tests clear at
/// once races on Windows.
fn options(root: &std::path::Path) -> Options {
    let _ = fs::create_dir_all(root);
    Options {
        db_path: root.join("library.db"),
        socket_path: String::new(),
        pid_path: root.join("kanariv.pid"),
        lock_path: root.join("kanariv.lock"),
        config_path: root.join("config.json"),
        version: "2.0.0".to_string(),
        repeat_default: RepeatMode::Off,
        core: kanariv_service::CoreMode::Off,
        log_level: 2,
    }
}

/// `std::filesystem::path::generic_string`: the library stores forward slashes.
fn generic(path: &std::path::Path) -> String {
    path.to_string_lossy().replace('\\', "/")
}

fn root_for(tag: &str) -> std::path::PathBuf {
    static SERIAL: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
    let serial = SERIAL.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let root = std::env::temp_dir().join(format!(
        "kanariv-queues-{tag}-{}-{serial}",
        std::process::id()
    ));
    // Windows recycles pids, so this name can already hold a previous run's
    // database and engine record.
    let _ = std::fs::remove_dir_all(&root);
    root
}

fn sidecar(root: &std::path::Path) -> std::path::PathBuf {
    // Spelled out, so a suffix rule that drifts from the C++ fails here rather than matching
    // itself.
    root.join("library.db.state.json")
}

fn record(root: &std::path::Path) -> String {
    fs::read_to_string(sidecar(root)).expect("the engine record exists after a queue change")
}

/// A daemon over a file-backed library, plus a second connection to the same file for seeding
/// and assertions. The daemon owns its `Store`, so a test that needs to look at a row opens the
/// database itself; both connections see committed writes.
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

fn fail(daemon: &Daemon, command: &Command) -> (StatusCode, String) {
    let err = daemon.dispatch(command).expect_err("error");
    (err.code, err.message)
}

/// Three tracks, in queue 1 in this order unless a test says otherwise.
fn seed(store: &Store) -> Vec<i64> {
    let mut ids = Vec::new();
    for (path, artist) in [
        ("C:/a.flac", "Ann"),
        ("C:/b.flac", "Ben"),
        ("C:/c.flac", "Ann"),
    ] {
        let mut fingerprint = [0_u8; 32];
        for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
            *slot = byte;
        }
        ids.push(
            store
                .insert_track(&TrackRow {
                    path: path.to_string(),
                    title: format!("T {path}"),
                    artist: path.to_string(),
                    album: format!("{artist} album"),
                    duration: 10.0,
                    fingerprint,
                    ..TrackRow::default()
                })
                .expect("seed track"),
        );
    }
    ids
}

fn queue_with(store: &Store, ids: &[i64]) {
    for id in ids {
        store.enqueue(1, *id, -1).expect("enqueue");
    }
}

fn status(daemon: &Daemon) -> kanariv_ipc::Status {
    let Reply::Status(status) = ask(daemon, &Command::StatusReq) else {
        panic!("status reply");
    };
    status
}

fn playback_ids(daemon: &Daemon) -> Vec<i64> {
    let Reply::QueueTracks(tracks) = ask(
        daemon,
        &Command::QueueList {
            order: "playback".to_string(),
        },
    ) else {
        panic!("queue tracks");
    };
    tracks.iter().map(|track| track.id).collect()
}

fn added_ids(daemon: &Daemon) -> Vec<i64> {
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
fn a_new_queue_needs_a_name_and_inherits_the_configured_repeat() {
    let (_root, daemon, store) = world("create");
    let _ = &store;
    let (code, message) = fail(
        &daemon,
        &Command::QueueCreate {
            name: String::new(),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "queue create: missing name");

    // `config_.base.repeatDefault` reaches a new queue, not the existing one.
    let root = root_for("create-all");
    let db = root.join("library.db");
    let mut opts = options(&root);
    opts.repeat_default = RepeatMode::All;
    let daemon = Daemon::new(opts, Some(Store::open(&db).expect("store")));
    let store = Store::open(&db).expect("probe");
    let Reply::QueueCreated { id, name } =
        ask(&daemon, &Command::QueueCreate { name: "mix".into() })
    else {
        panic!("queue created");
    };
    assert_eq!((id, name.as_str()), (2, "mix"), "queue 1 is the default");
    assert_eq!(
        store.get_queue(id).expect("queue").repeat_mode,
        1,
        "the configured default applies to the new row"
    );
    assert_eq!(
        store.get_queue(1).expect("default").repeat_mode,
        0,
        "the existing queue keeps its own mode"
    );
}

#[test]
fn the_active_queue_cannot_be_deleted_and_the_rest_can() {
    let (_root, daemon, _store) = world("delete");
    let (code, message) = fail(&daemon, &Command::QueueDelete { qid: 1 });
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "cannot delete the active queue");

    let Reply::QueueCreated { id, .. } = ask(&daemon, &Command::QueueCreate { name: "mix".into() })
    else {
        panic!("created");
    };
    assert!(matches!(
        ask(&daemon, &Command::QueueDelete { qid: id }),
        Reply::Empty
    ));
    let (code, _) = fail(&daemon, &Command::QueueDelete { qid: id });
    assert_eq!(code, StatusCode::NotFound, "the db layer's empty message");
}

#[test]
fn switching_queues_resets_the_cursor_and_adopts_the_target_repeat() {
    let (root, daemon, store) = world("switch");
    let ids = seed(&store);
    store.enqueue(1, ids[0], -1).expect("enqueue");
    let mix = {
        let mix = store.create_queue("mix", 1).expect("queue");
        store.enqueue(mix, ids[1], -1).expect("enqueue");
        store.enqueue(mix, ids[2], -1).expect("enqueue");
        store.set_queue_repeat(mix, 2).expect("repeat");
        mix
    };
    assert_eq!(added_ids(&daemon), vec![ids[0]]);

    let Reply::Status(after) = ask(&daemon, &Command::QueueSwitch { qid: mix }) else {
        panic!("status");
    };
    assert_eq!(after.q_size, 2, "the new queue is the one status counts");
    assert_eq!(
        after.repeat,
        RepeatMode::One,
        "the row's mode wins on switch"
    );
    let text = record(&root);
    assert!(
        text.contains("\"queue_name\": \"mix\",") && text.contains("\"cursor\": 0,"),
        "the switch is the record: {text}"
    );

    // `queue switch 0` is the C++'s normalization to the default queue, and a queue that
    // never existed is the handler's own message naming the id the client sent.
    let (code, message) = fail(&daemon, &Command::QueueSwitch { qid: 99 });
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "queue not found: 99");
    let Reply::Status(back) = ask(&daemon, &Command::QueueSwitch { qid: 0 }) else {
        panic!("status");
    };
    assert_eq!(back.q_size, 1, "zero selects the default queue");
    assert!(record(&root).contains("\"queue_name\": \"default\","));
}

#[test]
fn adding_reports_added_then_duplicate_from_one_vocabulary() {
    let (_root, daemon, store) = world("add");
    let ids = seed(&store);
    queue_with(&store, &ids[..1]);

    let Reply::QueueAddReport { items } = ask(
        &daemon,
        &Command::QueueAdd {
            query: ids[0].to_string(),
            search: false,
        },
    ) else {
        panic!("report");
    };
    assert_eq!(items.len(), 1, "a library id resolves to one track");
    assert_eq!(items[0].status, "duplicate");
    assert_eq!(
        items[0].track.as_ref().expect("track").id,
        ids[0],
        "a duplicate still reports the row"
    );
    assert_eq!(added_ids(&daemon), vec![ids[0]], "nothing landed twice");

    let Reply::QueueAddReport { items } = ask(
        &daemon,
        &Command::QueueAdd {
            query: ids[1].to_string(),
            search: false,
        },
    ) else {
        panic!("report");
    };
    assert_eq!(items[0].status, "added");
    assert_eq!(added_ids(&daemon), vec![ids[0], ids[1]]);
    assert_eq!(
        status(&daemon).q_size,
        2,
        "the queue size follows the store"
    );
}

#[test]
fn a_search_adds_every_match_and_an_empty_one_is_the_handlers_text() {
    let (_root, daemon, store) = world("add-search");
    let ids = seed(&store);
    let Reply::QueueAddReport { items } = ask(
        &daemon,
        &Command::QueueAdd {
            query: "a.flac".to_string(),
            search: true,
        },
    ) else {
        panic!("report");
    };
    assert!(
        !items.is_empty(),
        "a search that matches adds all of them: {ids:?}"
    );
    assert!(
        items.iter().all(|item| item.status == "added"),
        "one query, many tracks, all new"
    );

    let (code, message) = fail(
        &daemon,
        &Command::QueueAdd {
            query: "zzznothere".to_string(),
            search: true,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "no matches for: zzznothere");

    // A plain query that is neither an id, a tracked path nor a match is the search fallback's
    // own text, not the search mode's.
    let (code, message) = fail(
        &daemon,
        &Command::QueueAdd {
            query: "zzznothere".to_string(),
            search: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "track not found: zzznothere");
}

#[test]
fn a_path_already_in_the_library_adds_the_row_the_cpp_would_return() {
    let (root, daemon, store) = world("add-path");
    let ids = seed(&store);
    // The C++'s direct-file branch is an existence test first, so the row the library knows
    // has to be a file that is really there.
    let known = root.join("b.flac");
    fs::write(&known, b"filler").expect("seed file");
    store
        .update_track(&TrackRow {
            path: generic(&known),
            ..store.get_track(ids[1]).expect("row")
        })
        .expect("repath");
    let Reply::QueueAddReport { items } = ask(
        &daemon,
        &Command::QueueAdd {
            query: generic(&known),
            search: false,
        },
    ) else {
        panic!("report");
    };
    assert_eq!(items[0].status, "added");
    assert_eq!(items[0].track.as_ref().expect("track").id, ids[1]);

    // A file the library does not know is built here -- fingerprint, duration, tags -- so a
    // daemon with no core attached is the only thing that can refuse it. `with_a_core_a_new_file
    // _joins_the_library_and_the_queue` in `tests/core_bridge.rs` is the same command answered.
    let root = root_for("add-new-file");
    fs::create_dir_all(&root).expect("root");
    let file = root.join("new.flac");
    fs::write(&file, b"filler").expect("file");
    let daemon = Daemon::new(
        options(&root),
        Some(Store::open(root.join("library.db")).expect("store")),
    );
    let (code, message) = fail(
        &daemon,
        &Command::QueueAdd {
            query: generic(&file),
            search: false,
        },
    );
    assert_eq!(code, StatusCode::Unsupported, "{message}");
    assert!(
        message.contains("file probe"),
        "a missing core says so, not a missing port: {message}"
    );

    // An audio path that does not exist is the C++'s NotFound, before any library work.
    let (code, message) = fail(
        &daemon,
        &Command::QueueAdd {
            query: "C:/nowhere.flac".to_string(),
            search: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "track not found: C:/nowhere.flac");
}

#[test]
fn a_batch_reports_per_query_and_never_hides_the_others() {
    let (_root, daemon, store) = world("add-batch");
    let ids = seed(&store);
    queue_with(&store, &ids[..1]);
    let Reply::QueueAddReport { items } = ask(
        &daemon,
        &Command::QueueAddBatch {
            queries: vec![
                ids[0].to_string(),
                "9999".to_string(),
                ids[1].to_string(),
                ids[1].to_string(),
            ],
            search: false,
        },
    ) else {
        panic!("report");
    };
    let outcomes: Vec<(&str, &str)> = items
        .iter()
        .map(|item| (item.query.as_str(), item.status.as_str()))
        .collect();
    assert_eq!(
        outcomes,
        vec![
            (ids[0].to_string().as_str(), "duplicate"),
            ("9999", "failed"),
            (ids[1].to_string().as_str(), "added"),
            (ids[1].to_string().as_str(), "duplicate"),
        ],
        "the same query string carries each item's own outcome"
    );
    let failed = items
        .iter()
        .find(|item| item.status == "failed")
        .expect("one");
    assert_eq!(
        failed.detail.as_deref(),
        Some("not found"),
        "a query that matched nothing echoes back as not found"
    );
    assert!(failed.track.is_none(), "no row to report");
    assert_eq!(added_ids(&daemon), vec![ids[0], ids[1]]);
}

#[test]
fn removing_needs_an_explicit_selector() {
    let (_root, daemon, store) = world("remove");
    let ids = seed(&store);
    queue_with(&store, &ids);

    let (code, message) = fail(
        &daemon,
        &Command::QueueRemove {
            id_or_index: "0".to_string(),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(
        message,
        "queue remove: ambiguous idOrIndex (use #pos:<n> or #id:<n>)"
    );

    let (code, message) = fail(
        &daemon,
        &Command::QueueRemove {
            id_or_index: "#id:12345".to_string(),
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "queue item not found");

    let (code, _) = fail(
        &daemon,
        &Command::QueueRemove {
            id_or_index: "#pos:9".to_string(),
        },
    );
    assert_eq!(code, StatusCode::NotFound, "the db layer's empty NotFound");

    let Reply::QueueTracks(tracks) = ask(
        &daemon,
        &Command::QueueRemove {
            id_or_index: format!("#id:{}", ids[1]),
        },
    ) else {
        panic!("tracks");
    };
    assert_eq!(
        tracks.iter().map(|track| track.id).collect::<Vec<_>>(),
        vec![ids[0], ids[2]]
    );
}

#[test]
fn a_remove_batch_applies_selectors_in_request_order() {
    let (_root, daemon, store) = world("remove-batch");
    let ids = seed(&store);
    queue_with(&store, &ids);
    let Reply::QueueRemoveReport { items } = ask(
        &daemon,
        &Command::QueueRemoveBatch {
            selectors: vec![
                "#pos:0".to_string(),
                "#pos:0".to_string(),
                "#pos:7".to_string(),
                "oops".to_string(),
            ],
        },
    ) else {
        panic!("report");
    };
    let outcomes: Vec<(&str, &str)> = items
        .iter()
        .map(|item| (item.selector.as_str(), item.status.as_str()))
        .collect();
    assert_eq!(
        outcomes,
        vec![
            ("#pos:0", "removed"),
            ("#pos:0", "removed"),
            ("#pos:7", "missing"),
            ("oops", "failed"),
        ],
        "positions shift between entries, so the second #pos:0 is a different row"
    );
    assert_eq!(
        items[0].track.as_ref().expect("track").id,
        ids[0],
        "the report names what left"
    );
    assert_eq!(
        items[1].track.as_ref().expect("track").id,
        ids[1],
        "which is the row that had shifted up"
    );
    assert_eq!(
        items[3].detail.as_deref(),
        Some("ambiguous idOrIndex (use #pos:<n> or #id:<n>)")
    );
    assert_eq!(added_ids(&daemon), vec![ids[2]]);
}

#[test]
fn clearing_empties_the_active_queue_and_wakes_watchers() {
    let (_root, daemon, store) = world("clear");
    let ids = seed(&store);
    queue_with(&store, &ids);
    let before = daemon
        .state()
        .sequence
        .load(std::sync::atomic::Ordering::Acquire);
    let Reply::QueueTracks(tracks) = ask(&daemon, &Command::QueueClear) else {
        panic!("tracks");
    };
    assert!(tracks.is_empty(), "the reply is the emptied queue");
    assert_eq!(status(&daemon).q_size, 0);
    assert!(
        daemon
            .state()
            .sequence
            .load(std::sync::atomic::Ordering::Acquire)
            > before,
        "a clear is a change"
    );
}

#[test]
fn a_move_keeps_the_playback_order_the_user_just_edited() {
    let (root, daemon, store) = world("move");
    let ids = seed(&store);
    queue_with(&store, &ids);
    ask(&daemon, &Command::QueueShuffle { on: Some(true) });
    let before = playback_ids(&daemon);
    assert!(
        record(&root).contains("\"shuffle_perm\": ["),
        "shuffle on a three-row queue writes a permutation: {}",
        record(&root)
    );

    // `queue move 0 -> 2` renumbers the listing, and `noteQueueMoved` translates the
    // permutation's position references so the shuffle order keeps playing the same tracks in
    // the same sequence -- the C++'s "the relative play order is kept".
    ask(&daemon, &Command::QueueMove { from: 0, to: 2 });
    let after = playback_ids(&daemon);
    assert_eq!(after, before, "the permutation was translated with the row");
    assert_eq!(added_ids(&daemon), vec![ids[1], ids[2], ids[0]]);
    assert_eq!(after.len(), before.len(), "and nothing was dropped");

    // Moving back to where it started restores the listing, and the play order still holds.
    ask(&daemon, &Command::QueueMove { from: 2, to: 0 });
    assert_eq!(added_ids(&daemon), vec![ids[0], ids[1], ids[2]]);
    assert_eq!(playback_ids(&daemon), before, "both translations invert");
}

#[test]
fn shuffle_on_a_one_row_queue_is_the_deterministic_case() {
    let (root, daemon, store) = world("shuffle");
    let ids = seed(&store);
    queue_with(&store, &ids[..1]);
    let Reply::Status(on) = ask(&daemon, &Command::QueueShuffle { on: Some(true) }) else {
        panic!("status");
    };
    assert!(on.shuffle);
    assert_eq!(
        record(&root),
        concat!(
            "{\n",
            "  \"version\": 1,\n",
            "  \"queue_name\": \"default\",\n",
            "  \"cursor\": 0,\n",
            "  \"current_path\": \"\",\n",
            "  \"shuffle\": true,\n",
            "  \"repeat\": \"off\",\n",
            "  \"shuffle_perm\": [\n    0\n  ],\n",
            "  \"volume\": 1.0,\n",
            "  \"pre_mute_volume\": 0.5,\n",
            "  \"position_ms\": 0\n",
            "}\n"
        ),
        "one row has one permutation, so the record is byte-comparable"
    );

    // A second `on` takes the engine's early return, which does not save -- the file stays.
    let kept = record(&root);
    ask(&daemon, &Command::QueueShuffle { on: Some(true) });
    assert_eq!(
        record(&root),
        kept,
        "an already-matching shuffle is a no-op"
    );

    // Toggling with no argument flips it, and the permutation the move-from left behind is
    // gone from the record: the C++ snapshots `queue_.perm` by moving it out.
    let Reply::Status(off) = ask(&daemon, &Command::QueueShuffle { on: None }) else {
        panic!("status");
    };
    assert!(!off.shuffle, "bare `queue shuffle` toggles");
    assert!(
        record(&root).contains("\"shuffle_perm\": [],"),
        "{}",
        record(&root)
    );
    assert_eq!(
        playback_ids(&daemon),
        vec![ids[0]],
        "and order falls back to listing"
    );
}

#[test]
fn reading_the_repeat_mode_does_not_wake_watchers() {
    let (root, daemon, _store) = world("repeat");
    let before = daemon
        .state()
        .sequence
        .load(std::sync::atomic::Ordering::Acquire);
    let Reply::Status(read) = ask(&daemon, &Command::QueueRepeat { mode: None }) else {
        panic!("status");
    };
    assert_eq!(read.repeat, RepeatMode::Off);
    assert_eq!(
        daemon
            .state()
            .sequence
            .load(std::sync::atomic::Ordering::Acquire),
        before,
        "S5: a repeat read is a read"
    );
    assert!(!sidecar(&root).exists(), "a read does not persist anything");

    let Reply::Status(set) = ask(
        &daemon,
        &Command::QueueRepeat {
            mode: Some(RepeatMode::One),
        },
    ) else {
        panic!("status");
    };
    assert_eq!(set.repeat, RepeatMode::One);
    assert!(
        daemon
            .state()
            .sequence
            .load(std::sync::atomic::Ordering::Acquire)
            > before,
        "a mode change is a change"
    );
    assert!(
        record(&root).contains("\"repeat\": \"one\","),
        "and it survives the restart: {}",
        record(&root)
    );
}

#[test]
fn a_restart_reads_back_what_the_queue_changes_persisted() {
    let (root, first, store) = world("restart");
    let ids = seed(&store);
    queue_with(&store, &ids);
    let mix = {
        let mix = store.create_queue("mix", 1).expect("queue");
        store.enqueue(mix, ids[2], -1).expect("enqueue");
        store.enqueue(mix, ids[0], -1).expect("enqueue");
        store.enqueue(mix, ids[1], -1).expect("enqueue");
        mix
    };
    ask(&first, &Command::QueueSwitch { qid: mix });
    ask(&first, &Command::QueueShuffle { on: Some(true) });
    ask(&first, &Command::QueueMove { from: 1, to: 0 });
    let order = playback_ids(&first);
    let listing = added_ids(&first);
    let volume = {
        ask(
            &first,
            &Command::VolumeSet {
                level: Some(40.0),
                mute: None,
                delta_pct: None,
            },
        );
        status(&first).vol
    };
    drop(first);

    let options = options(&root);
    let second = Daemon::new(
        options,
        Some(Store::open(root.join("library.db")).expect("open")),
    );
    assert_eq!(
        added_ids(&second),
        listing,
        "the queue the record names is active again"
    );
    assert_eq!(
        playback_ids(&second),
        order,
        "with the permutation it played in"
    );
    let restored = status(&second);
    assert!(restored.shuffle, "the flag is part of the record");
    assert!(
        (restored.vol - volume).abs() < 1e-6,
        "so is the volume the throttle left behind"
    );
}

#[test]
fn a_storage_less_daemon_answers_the_gate_for_every_queue_mutation() {
    let root = root_for("no-store");
    let daemon = Daemon::new(options(&root), None);
    for command in [
        Command::QueueCreate { name: "x".into() },
        Command::QueueDelete { qid: 2 },
        Command::QueueSwitch { qid: 2 },
        Command::QueueAdd {
            query: "1".into(),
            search: false,
        },
        Command::QueueAddBatch {
            queries: vec!["1".into()],
            search: false,
        },
        Command::QueueRemove {
            id_or_index: "#pos:0".into(),
        },
        Command::QueueRemoveBatch {
            selectors: vec!["#pos:0".into()],
        },
        Command::QueueMove { from: 0, to: 1 },
        Command::QueueClear,
        Command::QueueShuffle { on: Some(true) },
        Command::QueueRepeat {
            mode: Some(RepeatMode::All),
        },
    ] {
        let err = daemon
            .dispatch(&command)
            .expect_err("no queue command runs without a database");
        assert_eq!(err.code, StatusCode::State, "{command:?}");
        assert_eq!(
            err.message,
            "database unavailable: command requires a database"
        );
    }
}
