//! Behavioural tests for the Rust store, mirroring the C++ `test_db*` suites.

use kanariv_db::{DbError, SourceKind, SourceRef, Store, TrackRow};

fn fingerprint(seed: &str) -> [u8; 32] {
    let mut out = [0_u8; 32];
    for (slot, byte) in out.iter_mut().zip(seed.bytes()) {
        *slot = byte;
    }
    out
}

fn track(path: &str, title: &str) -> TrackRow {
    TrackRow {
        path: path.to_owned(),
        title: title.to_owned(),
        fingerprint: fingerprint(path),
        duration: 3.5,
        ..TrackRow::default()
    }
}

fn insert(store: &Store, path: &str, title: &str) -> i64 {
    store.insert_track(&track(path, title)).expect("insert")
}

#[test]
fn track_round_trip_and_lookups() {
    let store = Store::open_in_memory().unwrap();
    let mut t = track("C:/music/a.mp3", "Alpha");
    t.library_id = 0;
    t.source = SourceRef {
        kind: SourceKind::Path,
        ..SourceRef::default()
    };
    let id = store.insert_track(&t).unwrap();

    let got = store.get_track(id).unwrap();
    assert_eq!(got.library_id, 1, "zero library id normalizes to 1");
    assert_eq!(got.source.key, "C:/music/a.mp3");
    assert_eq!(got.source.display_name, "C:/music/a.mp3");
    assert_eq!(got.date_added, 0, "missing date is stored as NULL");
    assert_eq!(got.fingerprint, t.fingerprint);

    assert_eq!(store.find_by_path("C:/music/a.mp3").unwrap().id, id);
    assert_eq!(store.find_by_fingerprint(&t.fingerprint).unwrap().id, id);
    let source = SourceRef {
        kind: SourceKind::Path,
        key: "C:/music/a.mp3".to_owned(),
        ..SourceRef::default()
    };
    assert_eq!(store.find_by_source(&source).unwrap().id, id);
}

#[test]
fn duplicate_fingerprint_is_already_exists() {
    let store = Store::open_in_memory().unwrap();
    let t = track("C:/music/a.mp3", "Alpha");
    store.insert_track(&t).unwrap();

    let mut duplicate = t.clone();
    duplicate.path = "C:/music/elsewhere.mp3".to_owned();
    assert!(matches!(
        store.insert_track(&duplicate),
        Err(DbError::AlreadyExists(_))
    ));
}

#[allow(clippy::float_cmp)] // These fixture values are exactly representable in SQLite.
#[test]
fn configured_scan_skips_unchanged_and_merges_changed_rows() {
    let store = Store::open_in_memory().unwrap();
    let mut original = track("C:/music/a.mp3", "Old");
    original.artist = "Kept artist".to_owned();
    original.cover_art_path = "C:/cover.jpg".to_owned();
    original.play_count = 7;
    original.rating = 4;
    original.date_added = 99;
    original.dirty = true;
    let id = store.insert_track(&original).unwrap();
    store
        .connection()
        .execute(
            "UPDATE tracks SET replay_gain_track=-3.5, replay_gain_album=-2.5 WHERE id=?",
            [id],
        )
        .expect("seed analysis-owned columns");

    let unchanged = store.apply_scan_batch(&[original.clone()], 1).unwrap();
    assert_eq!(unchanged.scanned, 1);
    assert_eq!(unchanged.added + unchanged.updated + unchanged.failed, 0);

    let mut changed = original.clone();
    changed.fingerprint = fingerprint("changed");
    changed.size = 123;
    changed.mtime = 456;
    changed.title = "New".to_owned();
    changed.artist.clear();
    changed.duration = 4.25;
    let totals = store.apply_scan_batch(&[changed.clone()], 1).unwrap();
    assert_eq!(totals.updated, 1);
    let row = store.get_track(id).unwrap();
    assert_eq!(row.title, "New");
    assert_eq!(
        row.artist, "Kept artist",
        "empty tags do not erase old text"
    );
    assert_eq!(row.play_count, 7);
    assert_eq!(row.rating, 4);
    assert_eq!(row.date_added, 99);
    assert_eq!(row.replay_gain_track, -3.5);
    assert_eq!(row.replay_gain_album, -2.5);
    assert!(!row.dirty);

    changed.fingerprint = fingerprint("untagged");
    changed.size = 789;
    changed.title.clear();
    changed.duration = 0.0;
    let totals = store.apply_scan_batch(&[changed], 1).unwrap();
    assert_eq!(totals.updated, 1);
    let row = store.get_track(id).unwrap();
    assert_eq!(row.title, "");
    assert_eq!(row.artist, "");
    assert_eq!(row.cover_art_path, "");
    assert_eq!(row.duration, 0.0);
    assert_eq!(row.play_count, 7);
    assert_eq!(row.replay_gain_track, -3.5);
    assert_eq!(row.replay_gain_album, -2.5);
}

#[test]
fn configured_scan_moves_a_fingerprint_and_refuses_the_zero_sentinel() {
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/music/old.mp3", "Same bytes");
    let mut moved = store.get_track(id).unwrap();
    moved.path = "C:/music/new.mp3".to_owned();
    moved.size = 10;
    moved.mtime = 20;
    let totals = store.apply_scan_batch(&[moved], 1).unwrap();
    assert_eq!(totals.updated, 1);
    assert_eq!(store.count_tracks().unwrap(), 1);
    assert_eq!(store.get_track(id).unwrap().path, "C:/music/new.mp3");

    let totals = store.apply_scan_batch(&[TrackRow::default()], 1).unwrap();
    assert_eq!(totals.scanned, 1);
    assert_eq!(totals.failed, 1);
    assert_eq!(store.count_tracks().unwrap(), 1);

    store.touch_library(1).unwrap();
    assert!(store.list_libraries().unwrap()[0].last_scanned > 0);
}

#[test]
fn missing_and_invalid_track_operations() {
    let store = Store::open_in_memory().unwrap();
    assert!(matches!(store.get_track(99), Err(DbError::NotFound(_))));
    assert!(matches!(store.delete_track(99), Err(DbError::NotFound(_))));
    assert!(matches!(
        store.set_dirty(99, true),
        Err(DbError::NotFound(_))
    ));
    assert!(matches!(store.set_rating(99, 3), Err(DbError::NotFound(_))));

    let id = insert(&store, "C:/music/a.mp3", "Alpha");
    assert!(matches!(
        store.set_rating(id, 6),
        Err(DbError::InvalidArg(_))
    ));
    store.set_rating(id, 5).unwrap();
    assert_eq!(store.get_track(id).unwrap().rating, 5);
}

#[test]
fn search_uses_fts_then_prefix_then_like() {
    let store = Store::open_in_memory().unwrap();
    insert(&store, "C:/a.flac", "Abbey Road");
    insert(&store, "C:/b.flac", "Hello");
    insert(&store, "C:/c.flac", "Fuzzbuzz");
    insert(&store, "C:/d.flac", "100% Pure");

    let exact = store.search_tracks("Abbey Road", 10).unwrap();
    assert_eq!(exact.len(), 1);
    assert_eq!(exact[0].title, "Abbey Road");

    let prefix = store.search_tracks("Abb", 10).unwrap();
    assert_eq!(prefix.len(), 1, "prefix stage matches the token");

    let middle = store.search_tracks("zzb", 10).unwrap();
    assert_eq!(middle.len(), 1, "LIKE fallback matches a substring");
    assert_eq!(middle[0].title, "Fuzzbuzz");

    let literal_percent = store.search_tracks("100%", 10).unwrap();
    assert_eq!(literal_percent.len(), 1, "LIKE escapes % literally");

    let operators = store.search_tracks("Hello OR AND NOT", 10).unwrap();
    assert_eq!(operators.len(), 1, "operator words are stripped");

    assert_eq!(store.search_tracks("", 10).unwrap().len(), 0);
    assert_eq!(store.search_tracks("   ", 10).unwrap().len(), 0);
}

#[test]
fn search_uses_fts_stemming_not_only_like() {
    let store = Store::open_in_memory().unwrap();
    insert(&store, "C:/stem.flac", "Happy");
    // Porter stems "happiness" and "Happy" to the same root; the LIKE
    // fallback would not match, so this only succeeds when the FTS stage runs.
    let hits = store.search_tracks("happiness", 10).unwrap();
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].title, "Happy");
}

#[test]
fn search_matches_quoted_phrase() {
    let store = Store::open_in_memory().unwrap();
    insert(&store, "C:/abbey.flac", "Abbey Road");
    let hits = store.search_tracks("\"Abbey Road\"", 10).unwrap();
    assert_eq!(hits.len(), 1);
}

#[test]
fn fts_triggers_follow_update_and_delete() {
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/music/x.mp3", "Oldname");
    assert_eq!(store.search_tracks("Oldname", 10).unwrap().len(), 1);

    let mut updated = store.get_track(id).unwrap();
    updated.title = "Newname".to_owned();
    store.update_track(&updated).unwrap();
    assert_eq!(store.search_tracks("Oldname", 10).unwrap().len(), 0);
    assert_eq!(store.search_tracks("Newname", 10).unwrap().len(), 1);

    store.delete_track(id).unwrap();
    assert_eq!(store.search_tracks("Newname", 10).unwrap().len(), 0);
}

#[test]
fn queue_uses_position_gaps_and_midpoint_insertion() {
    let store = Store::open_in_memory().unwrap();
    let a = insert(&store, "C:/a.mp3", "A");
    let b = insert(&store, "C:/b.mp3", "B");
    let c = insert(&store, "C:/c.mp3", "C");
    let d = insert(&store, "C:/d.mp3", "D");

    let default = store.get_queue(0).unwrap();
    assert_eq!((default.id, default.name.as_str()), (1, "default"));

    let qid = store.create_queue("mix", 1).unwrap();
    store.enqueue_batch(qid, &[a, b, c]).unwrap();
    let positions: Vec<i64> = store
        .list_queue_items(qid)
        .unwrap()
        .iter()
        .map(|item| item.position)
        .collect();
    assert_eq!(positions, vec![0, 1_000_000_000, 2_000_000_000]);

    store.enqueue(qid, d, 1).unwrap();
    let positions: Vec<i64> = store
        .list_queue_items(qid)
        .unwrap()
        .iter()
        .map(|item| item.position)
        .collect();
    assert_eq!(
        positions,
        vec![0, 500_000_000, 1_000_000_000, 2_000_000_000]
    );
    assert_eq!(store.queue_index_of(qid, d).unwrap(), Some(1));
    assert_eq!(store.queue_count(qid).unwrap(), 4);

    store.remove_at_position(qid, 500_000_000).unwrap();
    assert!(matches!(
        store.remove_at_position(qid, 500_000_000),
        Err(DbError::NotFound(_))
    ));
    store.clear_queue(qid).unwrap();
    assert_eq!(store.queue_count(qid).unwrap(), 0);
}

#[test]
fn queue_indexes_address_entries_not_position_values() {
    let store = Store::open_in_memory().unwrap();
    let a = insert(&store, "C:/a.mp3", "A");
    let b = insert(&store, "C:/b.mp3", "B");
    let c = insert(&store, "C:/c.mp3", "C");
    let qid = store.create_queue("mix", 1).unwrap();
    store.enqueue_batch(qid, &[a, b, c]).unwrap();

    // Index 1 is the middle entry even though its position value is a billion.
    store.remove_at_index(qid, 1).unwrap();
    assert_eq!(
        store
            .list_queue_items(qid)
            .unwrap()
            .iter()
            .map(|item| item.track_id)
            .collect::<Vec<_>>(),
        vec![a, c]
    );

    assert!(matches!(
        store.remove_at_index(qid, 9),
        Err(DbError::NotFound(_))
    ));
    assert!(matches!(
        store.remove_at_index(qid, -1),
        Err(DbError::InvalidArg(_))
    ));
    // A removed entry leaves its gap behind: ordering is by position value, and the
    // C++ deliberately does not renumber.
    assert_eq!(
        store
            .list_queue_items(qid)
            .unwrap()
            .iter()
            .map(|item| item.position)
            .collect::<Vec<_>>(),
        vec![0, 2_000_000_000]
    );
}

#[test]
fn queue_move_reorders_without_losing_the_gaps() {
    let store = Store::open_in_memory().unwrap();
    let ids: Vec<i64> = ["C:/a.mp3", "C:/b.mp3", "C:/c.mp3", "C:/d.mp3"]
        .iter()
        .map(|path| insert(&store, path, path))
        .collect();
    let qid = store.create_queue("mix", 1).unwrap();
    store.enqueue_batch(qid, &ids).unwrap();

    store.queue_move(qid, 0, 2).unwrap();
    let order = |store: &Store| -> Vec<i64> {
        store
            .queue_tracks(qid)
            .unwrap()
            .iter()
            .map(|row| row.id)
            .collect()
    };
    assert_eq!(order(&store), vec![ids[1], ids[2], ids[0], ids[3]]);

    // Moving onto its own slot is a no-op that must not rewrite the table, and the
    // sparse numbering survives the two-pass write.
    store.queue_move(qid, 1, 1).unwrap();
    assert_eq!(order(&store), vec![ids[1], ids[2], ids[0], ids[3]]);
    let positions: Vec<i64> = store
        .list_queue_items(qid)
        .unwrap()
        .iter()
        .map(|item| item.position)
        .collect();
    assert_eq!(
        positions,
        vec![0, 1_000_000_000, 2_000_000_000, 3_000_000_000]
    );

    store.queue_move(qid, 3, 0).unwrap();
    assert_eq!(order(&store), vec![ids[3], ids[1], ids[2], ids[0]]);

    assert!(matches!(
        store.queue_move(qid, 0, 4),
        Err(DbError::InvalidArg(_))
    ));
    assert_eq!(order(&store), vec![ids[3], ids[1], ids[2], ids[0]]);
}

#[test]
fn queue_batch_rolls_back_on_failure() {
    let store = Store::open_in_memory().unwrap();
    let a = insert(&store, "C:/a.mp3", "A");
    let qid = store.create_queue("mix", 1).unwrap();

    assert!(store.enqueue_batch(qid, &[a, 99_999]).is_err());
    assert_eq!(store.queue_count(qid).unwrap(), 0, "batch is atomic");
}

#[test]
fn queue_metadata_updates() {
    let store = Store::open_in_memory().unwrap();
    let qid = store.create_queue("mix", 1).unwrap();
    store.set_queue_repeat(qid, 2).unwrap();
    store.set_queue_temp(qid, true).unwrap();
    let queue = store.get_queue(qid).unwrap();
    assert_eq!(queue.repeat_mode, 2);
    assert!(queue.temp);

    assert!(matches!(
        store.set_queue_repeat(999, 1),
        Err(DbError::NotFound(_))
    ));
}

#[test]
fn playlist_add_reorder_and_delete() {
    let store = Store::open_in_memory().unwrap();
    let a = insert(&store, "C:/a.mp3", "A");
    let b = insert(&store, "C:/b.mp3", "B");
    let pid = store.create_playlist("mix", 0, "").unwrap();
    store.playlist_add_track(pid, a, -1).unwrap();
    store.playlist_add_track(pid, b, -1).unwrap();

    let titles: Vec<String> = store
        .playlist_tracks(pid)
        .unwrap()
        .into_iter()
        .map(|track| track.title)
        .collect();
    assert_eq!(titles, vec!["A", "B"]);

    store.playlist_reorder(pid, 0, 1).unwrap();
    let titles: Vec<String> = store
        .playlist_tracks(pid)
        .unwrap()
        .into_iter()
        .map(|track| track.title)
        .collect();
    assert_eq!(titles, vec!["B", "A"]);

    store.rename_playlist(pid, "renamed").unwrap();
    assert_eq!(store.get_playlist(pid).unwrap().name, "renamed");

    assert!(matches!(
        store.create_playlist("", 0, ""),
        Err(DbError::InvalidArg(_))
    ));

    store.delete_playlist(pid).unwrap();
    assert!(matches!(store.get_playlist(pid), Err(DbError::NotFound(_))));
}

#[test]
fn history_updates_play_count_and_stats() {
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/a.mp3", "A");

    store.mark_played(id, 100, 200, 3_500, 100.0, 0).unwrap();
    store.mark_played(id, 300, 400, 3_500, 100.0, 0).unwrap();

    let track = store.get_track(id).unwrap();
    assert_eq!(track.play_count, 2);
    assert_eq!(track.last_played, 400);

    let history = store.history_list(10).unwrap();
    assert_eq!(history.len(), 2);
    assert_eq!(history[0].started_at, 300, "newest first");
    assert_eq!(history[0].title, "A");

    let stats = store.library_stats(None, None, None, None).unwrap();
    assert_eq!(stats.tracks, 1);
    assert_eq!(stats.total_duration_ms, 3_500);

    store.history_clear().unwrap();
    assert_eq!(store.history_list(10).unwrap(), Vec::new());
}

#[test]
fn bookmarks_and_lyrics_round_trip() {
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/a.mp3", "A");

    store.bookmark_add(id, 2_000, "chorus").unwrap();
    store.bookmark_add(id, 1_000, "intro").unwrap();
    let marks = store.list_bookmarks(id).unwrap();
    assert_eq!(marks.len(), 2);
    assert_eq!(
        marks[0].note, "chorus",
        "`ORDER BY created, id`, so same-second bookmarks come back in insertion order"
    );
    assert_eq!(marks[0].position_ms, 2_000);
    store.bookmark_remove(marks[0].id).unwrap();
    assert_eq!(store.list_bookmarks(id).unwrap().len(), 1);

    store.lyrics_set(id, "[00:01.00]hi", true, "local").unwrap();
    store
        .lyrics_set(id, "[00:02.00]hi again", true, "import")
        .unwrap();
    let lyrics = store.lyrics_get(id).unwrap();
    assert_eq!(lyrics.source, "import");
    assert_eq!(lyrics.lrc_text, "[00:02.00]hi again");
    store.lyrics_remove(id).unwrap();
    assert!(matches!(store.lyrics_get(id), Err(DbError::NotFound(_))));
}

#[test]
fn timestamps_are_written_as_unix_millis() {
    // Schema v10 stores every timestamp as epoch milliseconds; a TEXT
    // `CURRENT_TIMESTAMP` or a 0 default reads back as 0.
    const MILLIS_FLOOR: i64 = 1_000_000_000_000;
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/a.mp3", "A");

    let playlist = store.create_playlist("mix", 0, "").unwrap();
    let created = store.get_playlist(playlist).unwrap();
    assert!(
        created.created >= MILLIS_FLOOR,
        "created: {}",
        created.created
    );
    assert!(
        created.modified >= MILLIS_FLOOR,
        "modified: {}",
        created.modified
    );

    store.bookmark_add(id, 0, "").unwrap();
    let marks = store.list_bookmarks(id).unwrap();
    assert!(
        marks[0].created >= MILLIS_FLOOR,
        "created: {}",
        marks[0].created
    );

    store.lyrics_set(id, "hi", false, "local").unwrap();
    let lyrics = store.lyrics_get(id).unwrap();
    assert!(
        lyrics.fetched_at >= MILLIS_FLOOR,
        "fetched_at: {}",
        lyrics.fetched_at
    );
}

#[test]
fn deleting_a_track_cascades() {
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/a.mp3", "A");
    let qid = store.create_queue("mix", 1).unwrap();
    store.enqueue(qid, id, -1).unwrap();
    store.bookmark_add(id, 1_000, "").unwrap();
    store.lyrics_set(id, "text", false, "local").unwrap();
    let pid = store.create_playlist("mix", 0, "").unwrap();
    store.playlist_add_track(pid, id, -1).unwrap();
    store.mark_played(id, 1, 2, 3, 100.0, qid).unwrap();

    store.delete_track(id).unwrap();
    assert_eq!(store.queue_count(qid).unwrap(), 0);
    assert_eq!(store.list_bookmarks(id).unwrap().len(), 0);
    assert_eq!(store.playlist_tracks(pid).unwrap().len(), 0);
    assert_eq!(store.history_list(10).unwrap(), Vec::new());
}

#[test]
fn default_library_exists() {
    let store = Store::open_in_memory().unwrap();
    let libraries = store.list_libraries().unwrap();
    assert_eq!(libraries.len(), 1);
    assert_eq!(libraries[0].id, 1);
    assert_eq!(libraries[0].path, "");
}

#[test]
fn set_replay_gain_updates_only_gain_columns() {
    let store = Store::open_in_memory().unwrap();
    let id = insert(&store, "C:/gain.mp3", "Gain");
    store.set_rating(id, 4).unwrap();

    store.set_replay_gain(id, -6.25, -4.5).unwrap();
    let row = store.get_track(id).unwrap();
    assert_eq!(row.replay_gain_track.to_bits(), (-6.25_f64).to_bits());
    assert_eq!(row.replay_gain_album.to_bits(), (-4.5_f64).to_bits());
    assert_eq!(row.rating, 4);

    assert!(matches!(
        store.set_replay_gain(0, -1.0, -1.0),
        Err(DbError::InvalidArg(_))
    ));
    assert!(matches!(
        store.set_replay_gain(999, -1.0, -1.0),
        Err(DbError::NotFound(_))
    ));
}

#[test]
fn queue_exists_and_queue_track_at_match_cpp() {
    let store = Store::open_in_memory().unwrap();
    let a = insert(&store, "C:/qa.mp3", "QA");
    let b = insert(&store, "C:/qb.mp3", "QB");
    store.enqueue(1, a, -1).unwrap();
    store.enqueue(1, b, -1).unwrap();

    assert!(store.queue_exists(1).unwrap());
    assert!(!store.queue_exists(999).unwrap());
    assert_eq!(store.queue_track_at(1, 0).unwrap().id, a);
    assert_eq!(store.queue_track_at(1, 1).unwrap().id, b);
    assert!(matches!(
        store.queue_track_at(1, -1),
        Err(DbError::NotFound(_))
    ));
    assert!(matches!(
        store.queue_track_at(1, 2),
        Err(DbError::NotFound(_))
    ));
}

#[test]
fn enqueue_at_index_zero_prepends_into_non_empty_queue() {
    let store = Store::open_in_memory().unwrap();
    let a = insert(&store, "C:/a.mp3", "A");
    let b = insert(&store, "C:/b.mp3", "B");
    let c = insert(&store, "C:/c.mp3", "C");
    store.enqueue(1, b, -1).unwrap();
    store.enqueue(1, c, -1).unwrap();
    store.enqueue(1, a, 0).unwrap();

    let tracks = store.queue_tracks(1).unwrap();
    let ids: Vec<i64> = tracks.into_iter().map(|t| t.id).collect();
    assert_eq!(ids, vec![a, b, c]);
}
