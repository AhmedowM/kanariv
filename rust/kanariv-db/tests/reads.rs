//! The read paths the daemon needs: the `library list` query builder, queue track
//! materialization, and the top-N report the stats command answers with.

use kanariv_db::{Store, TopRow, TrackFilter, TrackRow};

fn fingerprint(seed: &str) -> [u8; 32] {
    let mut out = [0_u8; 32];
    for (slot, byte) in out.iter_mut().zip(seed.bytes()) {
        *slot = byte;
    }
    out
}

/// A row with the fields the filters and the top-N groups read. The title is
/// deliberately unlike the path so a `search` hit proves which columns the LIKE
/// clause covers.
fn credited(path: &str, artist: &str, album: &str, genre: &str) -> TrackRow {
    TrackRow {
        path: path.to_owned(),
        title: format!("T {artist}"),
        fingerprint: fingerprint(path),
        duration: 10.0,
        artist: artist.to_owned(),
        album: album.to_owned(),
        genre: genre.to_owned(),
        ..TrackRow::default()
    }
}

fn paths(store: &Store, q: &TrackFilter<'_>) -> Vec<String> {
    store
        .query_tracks(q)
        .expect("query")
        .iter()
        .map(|track| track.path.clone())
        .collect()
}

#[test]
fn query_tracks_orders_by_id_and_honours_the_sort_whitelist() {
    let store = Store::open_in_memory().unwrap();
    // Inserted "b" first so its id is the lower one: id ordering must not follow
    // insertion order of the titles.
    let b = store
        .insert_track(&credited("C:/b.mp3", "Bee", "Beats", "rock"))
        .unwrap();
    let a = store
        .insert_track(&credited("C:/a.mp3", "ant", "Antology", "jazz"))
        .unwrap();

    let listed = store.query_tracks(&TrackFilter::default()).unwrap();
    assert_eq!(
        listed.iter().map(|track| track.id).collect::<Vec<_>>(),
        vec![b, a],
        "the default ordering is id ASC"
    );

    assert_eq!(
        paths(
            &store,
            &TrackFilter {
                sort: "title",
                order: "desc",
                ..TrackFilter::default()
            }
        ),
        vec!["C:/b.mp3".to_owned(), "C:/a.mp3".to_owned()]
    );

    // An unknown sort column is not an error: it falls back to `ORDER BY id` with no
    // direction suffix at all, so it cannot reorder the way `title DESC` would.
    let unknown = store
        .query_tracks(&TrackFilter {
            sort: "nonsense",
            order: "desc",
            ..TrackFilter::default()
        })
        .unwrap();
    assert_eq!(vec![unknown[0].id, unknown[1].id], vec![b, a]);

    // `COLLATE NOCASE` on the text columns is what puts lowercase "ant" before
    // "Bee" instead of after every uppercase name.
    let by_artist = store
        .query_tracks(&TrackFilter {
            sort: "artist",
            ..TrackFilter::default()
        })
        .unwrap();
    assert_eq!(by_artist[0].artist, "ant");
}

#[test]
fn query_tracks_filters_paginates_and_escapes() {
    let store = Store::open_in_memory().unwrap();
    for name in ["C:/a.mp3", "C:/b.mp3", "C:/c.mp3"] {
        store
            .insert_track(&credited(name, "Bee", "Beats", "rock"))
            .unwrap();
    }

    assert_eq!(
        paths(
            &store,
            &TrackFilter {
                limit: 2,
                offset: 1,
                ..TrackFilter::default()
            }
        ),
        vec!["C:/b.mp3".to_owned(), "C:/c.mp3".to_owned()]
    );

    // A zero limit with an offset means "everything after the offset", not nothing.
    assert_eq!(
        paths(
            &store,
            &TrackFilter {
                limit: 0,
                offset: 1,
                ..TrackFilter::default()
            }
        )
        .len(),
        2
    );

    assert_eq!(
        store
            .query_tracks(&TrackFilter {
                artist: Some("Bee"),
                album: Some("Beats"),
                genre: Some("rock"),
                rating: Some(0),
                ..TrackFilter::default()
            })
            .unwrap()
            .len(),
        3
    );
    assert_eq!(
        store
            .query_tracks(&TrackFilter {
                artist: Some("Bee"),
                rating: Some(5),
                ..TrackFilter::default()
            })
            .unwrap()
            .len(),
        0
    );

    // `TrackQuery`'s LIKE has no `COLLATE NOCASE`, unlike the search command's, and
    // it covers title/artist/album/genre only.
    for search in ["c.", "C:/c", "%"] {
        assert!(
            store
                .query_tracks(&TrackFilter {
                    search: Some(search),
                    ..TrackFilter::default()
                })
                .unwrap()
                .is_empty(),
            "{search:?} must match nothing"
        );
    }
    assert_eq!(
        store
            .query_tracks(&TrackFilter {
                search: Some("Bee"),
                ..TrackFilter::default()
            })
            .unwrap()
            .len(),
        3
    );
}

#[test]
fn queue_tracks_follow_position_and_keep_duplicates() {
    let store = Store::open_in_memory().unwrap();
    let a = store
        .insert_track(&credited("C:/a.mp3", "x", "y", "z"))
        .unwrap();
    let b = store
        .insert_track(&credited("C:/b.mp3", "x", "y", "z"))
        .unwrap();
    let qid = store.create_queue("mix", 1).unwrap();
    store.enqueue(qid, a, -1).unwrap();
    store.enqueue(qid, b, -1).unwrap();
    store.enqueue(qid, a, -1).unwrap();

    assert_eq!(
        store
            .queue_tracks(qid)
            .unwrap()
            .iter()
            .map(|track| track.id)
            .collect::<Vec<_>>(),
        vec![a, b, a],
        "the same track twice in a queue stays twice"
    );
    // Queue id 0 is the default queue here, as everywhere in the store.
    assert_eq!(store.queue_tracks(0).unwrap().len(), 0);
}

#[test]
fn library_stats_counts_and_engages_only_what_was_asked() {
    let store = Store::open_in_memory().unwrap();
    let a = store
        .insert_track(&credited("C:/a.mp3", "One", "Alpha", "rock"))
        .unwrap();
    store.mark_played(a, 1, 2, 10_000, 100.0, 0).unwrap();
    store.mark_played(a, 3, 4, 10_000, 100.0, 0).unwrap();

    let plain = store.library_stats(None, None, None, None).unwrap();
    assert_eq!(plain.tracks, 1);
    assert_eq!(plain.queues, 0);
    assert_eq!(plain.playlists, 0);
    assert_eq!(plain.total_duration_ms, 10_000);
    assert_eq!(
        plain.total_play_time_ms, 20_000,
        "SUM(play_count * duration), in milliseconds"
    );
    assert!(plain.top_tracks.is_none() && plain.top_artists.is_none());

    // `top_tracks` is engaged even for a zero request; the group queries are not.
    let zeroed = store
        .library_stats(Some(0), Some(0), Some(0), Some(0))
        .unwrap();
    assert_eq!(zeroed.top_tracks.map(|rows| rows.len()), Some(0));
    assert!(zeroed.top_albums.is_none() && zeroed.top_genres.is_none());

    let full = store
        .library_stats(Some(5), Some(5), Some(5), Some(5))
        .unwrap();
    assert_eq!(full.top_tracks.map(|rows| rows.len()), Some(1));
    assert_eq!(
        full.top_albums.map(|rows| rows[0].clone()),
        Some(TopRow {
            name: "Alpha".to_string(),
            track_count: 1,
            total_plays: 2,
        })
    );
    assert_eq!(
        full.top_genres.map(|rows| rows[0].name.clone()),
        Some("rock".to_string())
    );
    assert_eq!(
        full.top_artists.map(|rows| rows[0].name.clone()),
        Some("One".to_string())
    );
}

#[test]
fn top_artists_splits_delimiters_the_way_the_daemon_does() {
    let store = Store::open_in_memory().unwrap();
    let seed = |path: &str, artist: &str, plays: i64| {
        let id = store
            .insert_track(&credited(path, artist, "Album", "rock"))
            .unwrap();
        for _ in 0..plays {
            store.mark_played(id, 1, 2, 1_000, 100.0, 0).unwrap();
        }
    };
    seed("C:/a.mp3", "Ann;Ben", 1);
    seed("C:/b.mp3", "Ann, Cy", 1);
    seed("C:/c.mp3", "Ann feat. Dee", 1);
    seed("C:/d.mp3", "Ann & Ann", 1);
    seed("C:/e.mp3", "Zoe", 4);

    let report = store.library_stats(None, None, None, Some(10)).unwrap();
    let rows: Vec<(String, u64, i64)> = report
        .top_artists
        .expect("asked for")
        .into_iter()
        .map(|row| (row.name, row.track_count, row.total_plays))
        .collect();
    assert_eq!(
        rows,
        vec![
            // 4 plays each, so the name tie-break orders them; `& Ann` is what the
            // one-character advance leaves behind for `"Ann & Ann"`, because only the
            // one-character delimiters split cleanly.
            ("Ann".to_string(), 4, 4),
            ("Zoe".to_string(), 1, 4),
            ("& Ann".to_string(), 1, 1),
            ("Ben".to_string(), 1, 1),
            ("Cy".to_string(), 1, 1),
            ("feat. Dee".to_string(), 1, 1),
        ],
        "plays DESC then name ASC"
    );
}

#[test]
fn top_artists_and_groups_respect_their_limits() {
    let store = Store::open_in_memory().unwrap();
    for (index, name) in ["Ann", "Ben", "Cy"].iter().enumerate() {
        let id = store
            .insert_track(&credited(&format!("C:/{name}.mp3"), name, "Same", "rock"))
            .unwrap();
        // Distinct play counts so the ordering is forced, not incidental.
        for _ in 0..=(index as i64) {
            store.mark_played(id, 1, 2, 1_000, 100.0, 0).unwrap();
        }
    }

    let report = store
        .library_stats(Some(1), Some(1), Some(2), Some(1))
        .unwrap();
    assert_eq!(report.top_tracks.map(|rows| rows.len()), Some(1));
    assert_eq!(report.top_albums.map(|rows| rows.len()), Some(1));
    assert_eq!(report.top_genres.map(|rows| rows.len()), Some(1));
    assert_eq!(report.top_artists.as_ref().map(Vec::len), Some(1));
    assert_eq!(
        report.top_artists.map(|rows| rows[0].name.clone()),
        Some("Cy".to_string())
    );
}
