//! SQLite-backed store over the shared kanariv schema.
//!
//! This is the behavioural half of the experiment: it mirrors the C++ database
//! for tracks, FTS-backed search, queues, playlists, history, bookmarks,
//! lyrics, libraries and statistics. The engine-state record is `state_store`,
//! beside it, because that file belongs to the engine rather than to the schema.
//!
//! Error *texts* are part of the mirror. The C++ persistence layer answers `NotFound` with no
//! message for a missing row and `InvalidArg` with no message for a rejected argument, and the
//! daemon passes those straight to the wire, so this crate leaves them empty too. The three
//! argument guards that do speak -- `rating must be 0..5`, `queue index below zero`, `queue
//! move: index out of range` -- are the C++'s own texts.

use std::fmt;
use std::path::Path;

use rusqlite::types::ValueRef;
use rusqlite::{params, Connection, OptionalExtension, Row};

use crate::error::{DbError, Result};
use crate::model::{
    Bookmark, HistoryEntry, Library, LibraryReport, Lyrics, PlaybackStats, Playlist, Queue,
    QueueItem, ScanTotals, SourceRef, TopRow, TrackRow,
};
use crate::schema::{INSERT_TRACK, SCHEMA, UPDATE_TRACK};

/// Gap between queue positions, matching `positionGap` in `src/db/queue.cpp`.
const POSITION_GAP: i64 = 1_000_000_000;

/// `TrackQuery`'s sort whitelist (`src/db/track_repo.cpp`): the text columns sort
/// case-insensitively, and anything outside this table falls back to `id`.
const SORT_COLUMNS: &[(&str, &str)] = &[
    ("id", "id"),
    ("title", "title COLLATE NOCASE"),
    ("artist", "artist COLLATE NOCASE"),
    ("album", "album COLLATE NOCASE"),
    ("album_artist", "album_artist COLLATE NOCASE"),
    ("genre", "genre COLLATE NOCASE"),
    ("year", "year"),
    ("track_num", "track_num"),
    ("disc_num", "disc_num"),
    ("duration", "duration"),
    ("rating", "rating"),
    ("play_count", "play_count"),
    ("date_added", "date_added"),
];

/// The `library list` filter set, limited to what the `LibraryList` command carries.
///
/// `sort` and `order` are plain strings because the C++ compares them against the
/// whitelist and against `"desc"` respectively; anything else means ascending.
#[derive(Clone, Copy, Debug, Default)]
pub struct TrackFilter<'a> {
    /// Optional FTS5/substring search query.
    pub search: Option<&'a str>,
    /// Optional artist filter.
    pub artist: Option<&'a str>,
    /// Optional album filter.
    pub album: Option<&'a str>,
    /// Optional genre filter.
    pub genre: Option<&'a str>,
    /// Optional minimum rating filter.
    pub rating: Option<i32>,
    /// Maximum rows to return.
    pub limit: i32,
    /// Pagination offset.
    pub offset: i32,
    /// Sort column name (checked against `SORT_COLUMNS`).
    pub sort: &'a str,
    /// Sort direction (`"desc"` for descending; anything else is ascending).
    pub order: &'a str,
}

/// Canonical track column order (`internal::selectTracksCols`).
macro_rules! track_cols {
    ($prefix:expr) => {
        concat!(
            $prefix,
            "id, ",
            $prefix,
            "fingerprint, ",
            $prefix,
            "path, ",
            $prefix,
            "size, ",
            $prefix,
            "mtime, ",
            $prefix,
            "duration, ",
            $prefix,
            "sample_rate, ",
            $prefix,
            "channels, ",
            $prefix,
            "bitrate, ",
            $prefix,
            "title, ",
            $prefix,
            "artist, ",
            $prefix,
            "album, ",
            $prefix,
            "album_artist, ",
            $prefix,
            "genre, ",
            $prefix,
            "year, ",
            $prefix,
            "track_num, ",
            $prefix,
            "disc_num, ",
            $prefix,
            "cover_art_path, ",
            $prefix,
            "rating, ",
            $prefix,
            "play_count, ",
            $prefix,
            "last_played, ",
            $prefix,
            "date_added, ",
            $prefix,
            "last_scanned, ",
            $prefix,
            "dirty, ",
            $prefix,
            "library_id, ",
            $prefix,
            "source_kind, ",
            $prefix,
            "source_key, ",
            $prefix,
            "source_available, ",
            $prefix,
            "source_display_name, ",
            $prefix,
            "replay_gain_track, ",
            $prefix,
            "replay_gain_album"
        )
    };
}

const TRACK_FIELDS: &str = track_cols!("");
const QUALIFIED_TRACK_FIELDS: &str = track_cols!("t.");
const GET_TRACK_SQL: &str = concat!("SELECT ", track_cols!(""), " FROM tracks WHERE id=?");
const FIND_BY_PATH_SQL: &str = concat!("SELECT ", track_cols!(""), " FROM tracks WHERE path=?");
const FIND_BY_FINGERPRINT_SQL: &str = concat!(
    "SELECT ",
    track_cols!(""),
    " FROM tracks WHERE fingerprint=?"
);
const FIND_BY_SOURCE_SQL: &str = concat!(
    "SELECT ",
    track_cols!(""),
    " FROM tracks WHERE source_kind=? AND source_key=?"
);
const QUEUE_TRACKS_SQL: &str = concat!(
    "WITH ordered AS (SELECT track_id, position FROM queue WHERE queue_id=? ORDER BY position) ",
    "SELECT ",
    track_cols!(""),
    " FROM tracks JOIN ordered ON tracks.id = ordered.track_id ORDER BY ordered.position"
);
const PLAYLIST_TRACKS_SQL: &str = concat!(
    "SELECT ",
    track_cols!(""),
    " FROM tracks JOIN playlist_items pi ON pi.track_id=tracks.id WHERE pi.playlist_id=? ORDER BY pi.position"
);
const FTS_QUERY_SQL: &str = concat!(
    "SELECT ",
    track_cols!("t."),
    " FROM tracks t JOIN tracks_fts f ON t.id = f.rowid WHERE tracks_fts MATCH ? ORDER BY rank LIMIT ?"
);
const LIKE_QUERY_SQL: &str = concat!(
    "SELECT ",
    track_cols!(""),
    " FROM tracks WHERE title LIKE ? ESCAPE '\\' COLLATE NOCASE \
     OR artist LIKE ? ESCAPE '\\' COLLATE NOCASE \
     OR album LIKE ? ESCAPE '\\' COLLATE NOCASE \
     OR album_artist LIKE ? ESCAPE '\\' COLLATE NOCASE \
     OR genre LIKE ? ESCAPE '\\' COLLATE NOCASE \
     OR path LIKE ? ESCAPE '\\' COLLATE NOCASE LIMIT ?"
);
const CONNECTION_PRAGMAS: &str = "PRAGMA synchronous=NORMAL;\
    PRAGMA cache_size=-8000;\
    PRAGMA busy_timeout=5000;\
    PRAGMA foreign_keys=ON;";
const SCHEMA_VERSION: i64 = 10;

/// SQLite store.
pub struct Store {
    conn: Connection,
}

/// `rusqlite::Connection` deliberately has no `Debug`, and a handle says nothing
/// worth printing, so the daemon's `Debug` derives get this one line.
impl fmt::Debug for Store {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("Store")
    }
}

impl Store {
    /// Opens (or creates) a database file and applies the shared schema.
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        Self::init(Connection::open(path)?)
    }

    /// Creates an in-memory database for tests and experiments.
    pub fn open_in_memory() -> Result<Self> {
        Self::init(Connection::open_in_memory()?)
    }

    fn init(conn: Connection) -> Result<Self> {
        conn.execute_batch(CONNECTION_PRAGMAS)?;
        let version: i64 = conn.query_row("PRAGMA user_version", [], |row| row.get(0))?;
        if version < SCHEMA_VERSION {
            let ddl = if cfg!(target_os = "emscripten") {
                SCHEMA.trim_start_matches("PRAGMA journal_mode=WAL;")
            } else {
                SCHEMA
            };
            conn.execute_batch(ddl)?;
            conn.execute_batch("PRAGMA user_version=10;")?;
        }
        Ok(Self { conn })
    }

    /// Raw connection access for parity harnesses.
    #[must_use]
    pub fn connection(&self) -> &Connection {
        &self.conn
    }

    /// Runs `f` inside an explicit SQLite transaction on this store's connection.
    pub fn transaction<T>(&self, f: impl FnOnce() -> Result<T>) -> Result<T> {
        let tx = self.conn.unchecked_transaction()?;
        let out = f()?;
        tx.commit()?;
        Ok(out)
    }

    // ---------------------------------------------------------------- tracks

    /// Inserts a track and returns its row id.
    pub fn insert_track(&self, t: &TrackRow) -> Result<i64> {
        insert_track_in(&self.conn, t)
    }

    /// Updates all mutable columns of an existing track.
    pub fn update_track(&self, t: &TrackRow) -> Result<()> {
        update_track_in(&self.conn, t)
    }

    /// Loads a track by id.
    pub fn get_track(&self, id: i64) -> Result<TrackRow> {
        self.one_track(GET_TRACK_SQL, [id])?
            .ok_or_else(|| DbError::not_found(format!("track {id}")))
    }

    /// Finds a track by filesystem path (first row, as the C++ lookup does).
    pub fn find_by_path(&self, path: &str) -> Result<TrackRow> {
        find_by_path_in(&self.conn, path)?.ok_or_else(|| DbError::not_found(format!("path {path}")))
    }

    /// Finds a track by its 32-byte content fingerprint.
    pub fn find_by_fingerprint(&self, fingerprint: &[u8; 32]) -> Result<TrackRow> {
        find_by_fingerprint_in(&self.conn, fingerprint)?
            .ok_or_else(|| DbError::not_found("fingerprint"))
    }

    /// Finds a track by durable source identity.
    pub fn find_by_source(&self, source: &SourceRef) -> Result<TrackRow> {
        if source.key.is_empty() {
            return Err(DbError::invalid_arg(String::new()));
        }
        self.one_track(FIND_BY_SOURCE_SQL, params![source.kind as i64, source.key])?
            .ok_or_else(|| DbError::not_found("source"))
    }

    /// Deletes a track row (cascades to queue, playlist, history and lyrics).
    pub fn delete_track(&self, id: i64) -> Result<()> {
        if id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        let changed = self.conn.execute("DELETE FROM tracks WHERE id=?", [id])?;
        if changed == 0 {
            return Err(DbError::not_found(format!("track {id}")));
        }
        Ok(())
    }

    /// Sets the user rating (0..=5).
    pub fn set_rating(&self, id: i64, rating: i32) -> Result<()> {
        if id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        if !(0..=5).contains(&rating) {
            return Err(DbError::invalid_arg("rating must be 0..5"));
        }
        let changed = self
            .conn
            .execute("UPDATE tracks SET rating=? WHERE id=?", params![rating, id])?;
        if changed == 0 {
            return Err(DbError::not_found(format!("track {id}")));
        }
        Ok(())
    }

    /// Sets the dirty flag used by re-scan policies.
    pub fn set_dirty(&self, id: i64, dirty: bool) -> Result<()> {
        if id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        let changed = self.conn.execute(
            "UPDATE tracks SET dirty=? WHERE id=?",
            params![i64::from(dirty), id],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(format!("track {id}")));
        }
        Ok(())
    }

    /// Updates a track's `ReplayGain` 2.0 columns (`Database::Impl::setReplayGainLocked`).
    pub fn set_replay_gain(&self, id: i64, track_gain_db: f64, album_gain_db: f64) -> Result<()> {
        if id == 0 {
            return Err(DbError::invalid_arg("id 0"));
        }
        let changed = self.conn.execute(
            "UPDATE tracks SET replay_gain_track=?, replay_gain_album=? WHERE id=?",
            params![track_gain_db, album_gain_db, id],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(String::new()));
        }
        Ok(())
    }

    /// Lists live tracks, optionally scoped to one library, ordered by id.
    pub fn list_tracks(&self, library_id: Option<i64>) -> Result<Vec<TrackRow>> {
        let (sql, filter) = match library_id {
            Some(lib) => (
                format!("SELECT {TRACK_FIELDS} FROM tracks WHERE library_id=? ORDER BY id"),
                Some(lib),
            ),
            None => (
                format!("SELECT {TRACK_FIELDS} FROM tracks ORDER BY id"),
                None,
            ),
        };
        let mut stmt = self.conn.prepare(&sql)?;
        let rows = match filter {
            Some(lib) => stmt.query_map([lib], track_from_row)?,
            None => stmt.query_map([], track_from_row)?,
        };
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// `Database::listTracks(TrackQuery)`, restricted to the filters the wire's
    /// `LibraryList` carries. The SQL is assembled in the C++'s order because that
    /// order decides which plan SQLite picks, and the tie-free default ordering
    /// (`ORDER BY id`) is what a client's listing looks like.
    ///
    /// # Errors
    /// The SQLite error from the prepared statement.
    pub fn query_tracks(&self, q: &TrackFilter<'_>) -> Result<Vec<TrackRow>> {
        let mut sql = format!("SELECT {TRACK_FIELDS} FROM tracks WHERE 1=1");
        if q.artist.is_some() {
            sql.push_str(" AND artist=?");
        }
        if q.album.is_some() {
            sql.push_str(" AND album=?");
        }
        if q.genre.is_some() {
            sql.push_str(" AND genre=?");
        }
        if q.rating.is_some() {
            sql.push_str(" AND rating=?");
        }
        if q.search.is_some() {
            sql.push_str(
                " AND (title LIKE ? ESCAPE '\\' OR artist LIKE ? ESCAPE '\\' OR album LIKE ? \
                 ESCAPE '\\' OR genre LIKE ? ESCAPE '\\')",
            );
        }
        // An unknown or empty sort column keeps the C++'s `ORDER BY id` with no
        // direction suffix at all.
        match SORT_COLUMNS.iter().find(|(name, _)| *name == q.sort) {
            Some((_, column)) => {
                sql.push_str(" ORDER BY ");
                sql.push_str(column);
                sql.push_str(if q.order == "desc" { " DESC" } else { " ASC" });
            }
            None => sql.push_str(" ORDER BY id"),
        }
        let has_limit = q.limit > 0;
        let has_offset = q.offset > 0;
        if has_limit {
            sql.push_str(" LIMIT ?");
            if has_offset {
                sql.push_str(" OFFSET ?");
            }
        } else if has_offset {
            sql.push_str(" LIMIT -1 OFFSET ?");
        }

        let pattern = q.search.map(|term| format!("%{}%", escape_like(term)));
        let rating = q.rating;
        let mut stmt = self.conn.prepare(&sql)?;
        let mut bound: Vec<&dyn rusqlite::ToSql> = Vec::new();
        for value in [&q.artist, &q.album, &q.genre].into_iter().flatten() {
            bound.push(value);
        }
        if let Some(value) = &rating {
            bound.push(value);
        }
        if let Some(text) = &pattern {
            // The four LIKEs in one OR clause all bind the same pattern.
            for _ in 0..4 {
                bound.push(text);
            }
        }
        if has_limit {
            bound.push(&q.limit);
            if has_offset {
                bound.push(&q.offset);
            }
        } else if has_offset {
            bound.push(&q.offset);
        }
        let rows = stmt.query_map(rusqlite::params_from_iter(bound), track_from_row)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    fn one_track<P: rusqlite::Params>(&self, sql: &str, params: P) -> Result<Option<TrackRow>> {
        let mut stmt = self.conn.prepare_cached(sql)?;
        Ok(stmt.query_row(params, track_from_row).optional()?)
    }

    // ---------------------------------------------------------------- search

    /// Three-stage search: exact FTS, prefix FTS, then LIKE fallback.
    pub fn search_tracks(&self, query: &str, limit: i64) -> Result<Vec<TrackRow>> {
        if query.is_empty() {
            return Ok(Vec::new());
        }
        let sanitized = sanitize_fts_term(query);
        if sanitized.is_empty() {
            return Ok(Vec::new());
        }
        let limit = if limit > 0 { limit } else { 50 };
        // A malformed MATCH term falls through to the next stage, as the C++
        // three-stage search does.
        let mut out = self.fts_query(&sanitized, limit).unwrap_or_default();
        if out.is_empty() {
            out = self
                .fts_query(&format!("{sanitized}*"), limit)
                .unwrap_or_default();
        }
        if out.is_empty() {
            out = self.like_query(&escape_like(&sanitized), limit)?;
        }
        Ok(out)
    }

    fn fts_query(&self, query: &str, limit: i64) -> Result<Vec<TrackRow>> {
        let _ = QUALIFIED_TRACK_FIELDS;
        let mut stmt = self.conn.prepare_cached(FTS_QUERY_SQL)?;
        let rows = stmt.query_map(params![query, limit], track_from_row)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    fn like_query(&self, escaped: &str, limit: i64) -> Result<Vec<TrackRow>> {
        let pattern = format!("%{escaped}%");
        let mut stmt = self.conn.prepare_cached(LIKE_QUERY_SQL)?;
        let rows = stmt.query_map(
            params![pattern, pattern, pattern, pattern, pattern, pattern, limit],
            track_from_row,
        )?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    // ---------------------------------------------------------------- queues

    /// Loads a queue container; id 0 selects the default queue.
    pub fn get_queue(&self, qid: i64) -> Result<Queue> {
        let qid = normalize_queue_id(qid);
        self.conn
            .query_row(
                "SELECT id, name, repeat_mode, temp, library_id FROM queues WHERE id=?",
                [qid],
                |row| {
                    Ok(Queue {
                        id: int_at(row, 0)?,
                        name: text_at(row, 1)?,
                        repeat_mode: i32::try_from(int_at(row, 2)?).unwrap_or(0),
                        temp: int_at(row, 3)? != 0,
                        library_id: int_at(row, 4)?,
                    })
                },
            )
            .optional()?
            .ok_or_else(|| DbError::not_found(format!("queue {qid}")))
    }

    /// Lists queue containers ordered by id.
    pub fn list_queues(&self) -> Result<Vec<Queue>> {
        let mut stmt = self.conn.prepare_cached(
            "SELECT id, name, repeat_mode, temp, library_id FROM queues ORDER BY id",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(Queue {
                id: int_at(row, 0)?,
                name: text_at(row, 1)?,
                repeat_mode: i32::try_from(int_at(row, 2)?).unwrap_or(0),
                temp: int_at(row, 3)? != 0,
                library_id: int_at(row, 4)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Lists queue containers with their item counts in a single query.
    pub fn list_queues_with_counts(&self) -> Result<Vec<(Queue, usize)>> {
        let mut stmt = self.conn.prepare_cached(
            "SELECT qs.id, qs.name, qs.repeat_mode, qs.temp, qs.library_id, COUNT(q.id) \
             FROM queues qs LEFT JOIN queue q ON q.queue_id = qs.id \
             GROUP BY qs.id ORDER BY qs.id",
        )?;
        let rows = stmt.query_map([], |row| {
            let queue = Queue {
                id: int_at(row, 0)?,
                name: text_at(row, 1)?,
                repeat_mode: i32::try_from(int_at(row, 2)?).unwrap_or(0),
                temp: int_at(row, 3)? != 0,
                library_id: int_at(row, 4)?,
            };
            let count = usize::try_from(int_at(row, 5)?).unwrap_or(0);
            Ok((queue, count))
        })?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Creates a queue container and returns its id.
    pub fn create_queue(&self, name: &str, library_id: i64) -> Result<i64> {
        if name.is_empty() {
            return Err(DbError::invalid_arg(String::new()));
        }
        self.conn.execute(
            "INSERT INTO queues (name, repeat_mode, library_id) VALUES (?,0,?)",
            params![name, library_id],
        )?;
        Ok(self.conn.last_insert_rowid())
    }

    /// Deletes a queue and its items.
    pub fn delete_queue(&self, qid: i64) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let tx = self.conn.unchecked_transaction()?;
        queue_clear_in(&tx, qid)?;
        let changed = tx.execute("DELETE FROM queues WHERE id=?", [qid])?;
        if changed == 0 {
            return Err(DbError::not_found(format!("queue {qid}")));
        }
        tx.commit()?;
        Ok(())
    }

    /// Sets the stored repeat mode for a queue.
    pub fn set_queue_repeat(&self, qid: i64, repeat_mode: i32) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let changed = self.conn.execute(
            "UPDATE queues SET repeat_mode=? WHERE id=?",
            params![repeat_mode, qid],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(format!("queue {qid}")));
        }
        Ok(())
    }

    /// Sets the temporary flag for a queue.
    pub fn set_queue_temp(&self, qid: i64, temp: bool) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let changed = self.conn.execute(
            "UPDATE queues SET temp=? WHERE id=?",
            params![i64::from(temp), qid],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(format!("queue {qid}")));
        }
        Ok(())
    }

    /// Lists queue items in ascending position order.
    pub fn list_queue_items(&self, qid: i64) -> Result<Vec<QueueItem>> {
        let qid = normalize_queue_id(qid);
        let mut stmt = self.conn.prepare(
            "SELECT id, queue_id, track_id, position, added FROM queue \
             WHERE queue_id=? ORDER BY position",
        )?;
        let rows = stmt.query_map([qid], queue_item_from_row)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// `queueTracksLocked`: the queue's tracks in position order, with duplicates
    /// kept. The CTE joins on the canonical column list, so `position` stays
    /// unambiguous.
    pub fn queue_tracks(&self, qid: i64) -> Result<Vec<TrackRow>> {
        let qid = normalize_queue_id(qid);
        let mut stmt = self.conn.prepare_cached(QUEUE_TRACKS_SQL)?;
        let rows = stmt.query_map([qid], track_from_row)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Returns the number of items in a queue.
    pub fn queue_count(&self, qid: i64) -> Result<usize> {
        let qid = normalize_queue_id(qid);
        let count: i64 = self.conn.query_row(
            "SELECT COUNT(*) FROM queue WHERE queue_id=?",
            [qid],
            |row| row.get(0),
        )?;
        Ok(usize::try_from(count).unwrap_or(0))
    }

    /// Returns true if the queue exists (`Database::queueExists`).
    pub fn queue_exists(&self, qid: i64) -> Result<bool> {
        match self.get_queue(qid) {
            Ok(_) => Ok(true),
            Err(DbError::NotFound(_)) => Ok(false),
            Err(err) => Err(err),
        }
    }

    /// Returns the track at zero-based `index` in `qid` (`Database::queueTrackAt`).
    pub fn queue_track_at(&self, qid: i64, index: i64) -> Result<TrackRow> {
        let qid = normalize_queue_id(qid);
        if index < 0 {
            return Err(DbError::not_found("not found"));
        }
        let track_id: i64 = self
            .conn
            .query_row(
                "SELECT track_id FROM queue WHERE queue_id=? ORDER BY position LIMIT 1 OFFSET ?",
                params![qid, index],
                |row| row.get(0),
            )
            .map_err(|err| match err {
                rusqlite::Error::QueryReturnedNoRows => DbError::not_found("not found"),
                other => DbError::Sqlite(other),
            })?;
        self.get_track(track_id)
    }

    /// Finds a track's zero-based index in a queue.
    pub fn queue_index_of(&self, qid: i64, track_id: i64) -> Result<Option<usize>> {
        let qid = normalize_queue_id(qid);
        if track_id == 0 {
            return Ok(None);
        }
        let position: Option<i64> = self
            .conn
            .query_row(
                "SELECT MIN(position) FROM queue WHERE queue_id=? AND track_id=?",
                params![qid, track_id],
                |row| row.get(0),
            )
            .optional()?
            .flatten();
        let Some(position) = position else {
            return Ok(None);
        };
        let count: i64 = self.conn.query_row(
            "SELECT COUNT(*) FROM queue WHERE queue_id=? AND position<?",
            params![qid, position],
            |row| row.get(0),
        )?;
        Ok(Some(usize::try_from(count).unwrap_or(0)))
    }

    /// Appends a track, or inserts it at a zero-based index when `index >= 0`.
    pub fn enqueue(&self, qid: i64, track_id: i64, index: i64) -> Result<()> {
        let tx = self.conn.unchecked_transaction()?;
        enqueue_in(&tx, normalize_queue_id(qid), track_id, index)?;
        tx.commit()?;
        Ok(())
    }

    /// Enqueues track ids atomically.
    pub fn enqueue_batch(&self, qid: i64, track_ids: &[i64]) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let tx = self.conn.unchecked_transaction()?;
        for &tid in track_ids {
            enqueue_in(&tx, qid, tid, -1)?;
        }
        tx.commit()?;
        Ok(())
    }

    /// `Database::queueRemove`: removes the item at a zero-based index in playback order.
    ///
    /// The index is resolved to a position value first, because queue positions are sparse
    /// (`POSITION_GAP`) and the caller counts entries, not values. An index past the end is
    /// `NotFound`, as in C++, where `positionAtIndex` reports -1 and the delete never runs.
    pub fn remove_at_index(&self, qid: i64, index: i64) -> Result<()> {
        let qid = normalize_queue_id(qid);
        if index < 0 {
            return Err(DbError::invalid_arg("queue index below zero"));
        }
        let Some(position) = position_at_index(&self.conn, qid, index)? else {
            return Err(DbError::not_found(format!("queue index {index}")));
        };
        self.remove_at_position(qid, position)
    }

    /// Removes the item at an exact position value.
    pub fn remove_at_position(&self, qid: i64, position: i64) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let changed = self.conn.execute(
            "DELETE FROM queue WHERE queue_id=? AND position=?",
            params![qid, position],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(format!("queue position {position}")));
        }
        Ok(())
    }

    /// `Database::queueMove`: moves the item at index `from` to index `to`.
    ///
    /// Positions are sparse, so the reorder is written in two passes: the new order is first
    /// parked above the highest position in the queue and then renumbered from zero, because a
    /// single pass would write a value another row still holds. Out-of-range indexes are the
    /// C++'s `InvalidArg`; `from == to` succeeds without touching the table.
    pub fn queue_move(&self, qid: i64, from: usize, to: usize) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let tx = self.conn.unchecked_transaction()?;
        let mut ids = queue_row_ids(&tx, qid)?;
        if from >= ids.len() || to >= ids.len() {
            return Err(DbError::invalid_arg("queue move: index out of range"));
        }
        if from == to {
            return Ok(());
        }
        let moved = ids.remove(from);
        ids.insert(to, moved);
        let max_position: i64 = tx.query_row(
            "SELECT COALESCE(MAX(position), 0) FROM queue WHERE queue_id=?",
            [qid],
            |row| row.get(0),
        )?;
        let span = i64::try_from(ids.len())
            .ok()
            .and_then(|n| n.checked_add(1))
            .and_then(|n| n.checked_mul(POSITION_GAP))
            .ok_or_else(|| DbError::invalid_arg("queue move: size overflow"))?;
        let temp_base = match max_position.max(0).checked_add(span) {
            Some(base) if base.checked_add(span).is_some() => base,
            _ => {
                let min_position: i64 = tx.query_row(
                    "SELECT COALESCE(MIN(position), 0) FROM queue WHERE queue_id=?",
                    [qid],
                    |row| row.get(0),
                )?;
                min_position
                    .min(0)
                    .checked_sub(span)
                    .ok_or_else(|| DbError::invalid_arg("queue move: position overflow"))?
            }
        };
        assign_queue_positions(&tx, &ids, temp_base)?;
        assign_queue_positions(&tx, &ids, 0)?;
        tx.commit()?;
        Ok(())
    }

    /// Removes all items from a queue.
    pub fn clear_queue(&self, qid: i64) -> Result<()> {
        queue_clear_in(&self.conn, normalize_queue_id(qid))
    }

    /// Replaces all queue items atomically.
    pub fn replace_all(&self, qid: i64, track_ids: &[i64]) -> Result<()> {
        let qid = normalize_queue_id(qid);
        let tx = self.conn.unchecked_transaction()?;
        queue_clear_in(&tx, qid)?;
        for &tid in track_ids {
            enqueue_in(&tx, qid, tid, -1)?;
        }
        tx.commit()?;
        Ok(())
    }

    // ------------------------------------------------------------- playlists

    /// Creates a playlist and returns its id.
    pub fn create_playlist(
        &self,
        name: &str,
        playlist_type: i32,
        smart_query: &str,
    ) -> Result<i64> {
        create_playlist_in(&self.conn, name, playlist_type, smart_query)
    }

    /// Loads a playlist by id.
    pub fn get_playlist(&self, pid: i64) -> Result<Playlist> {
        if pid == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        self.conn
            .query_row(
                "SELECT id, name, type, smart_query, created, modified, library_id \
                 FROM playlists WHERE id=?",
                [pid],
                playlist_from_row,
            )
            .optional()?
            .ok_or_else(|| DbError::not_found(format!("playlist {pid}")))
    }

    /// Lists playlists ordered by id.
    pub fn list_playlists(&self) -> Result<Vec<Playlist>> {
        let mut stmt = self.conn.prepare(
            "SELECT id, name, type, smart_query, created, modified, library_id \
             FROM playlists ORDER BY id",
        )?;
        let rows = stmt.query_map([], playlist_from_row)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Appends a track, or inserts it at a zero-based index when `index >= 0`.
    pub fn playlist_add_track(&self, pid: i64, track_id: i64, index: i64) -> Result<()> {
        let tx = self.conn.unchecked_transaction()?;
        playlist_add_track_in(&tx, pid, track_id, index)?;
        tx.commit()?;
        Ok(())
    }

    /// Returns true if `track_id` is already in playlist `pid`.
    pub fn playlist_has_track(&self, pid: i64, track_id: i64) -> Result<bool> {
        let mut stmt = self.conn.prepare_cached(
            "SELECT 1 FROM playlist_items WHERE playlist_id=? AND track_id=? LIMIT 1",
        )?;
        Ok(stmt
            .query_row(params![pid, track_id], |_| Ok(()))
            .optional()?
            .is_some())
    }

    /// Lists the tracks of a manual playlist in position order.
    pub fn playlist_tracks(&self, pid: i64) -> Result<Vec<TrackRow>> {
        if pid == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        // The playlist row is resolved before the join, as `playlistGetTracks` does, so an
        // unknown id is `NotFound` rather than an empty list. Smart-playlist evaluation -- a
        // non-zero type with a query, which `parseSmartQuery` turns into a track query -- is not
        // ported; no command on this host can create one, so only a hand-written row reaches
        // this difference.
        self.get_playlist(pid)?;
        let mut stmt = self.conn.prepare_cached(PLAYLIST_TRACKS_SQL)?;
        let rows = stmt.query_map([pid], track_from_row)?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Moves a playlist item between zero-based positions.
    pub fn playlist_reorder(&self, pid: i64, from: i64, to: i64) -> Result<()> {
        if pid == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        if from == to {
            return Ok(());
        }
        let tx = self.conn.unchecked_transaction()?;
        let track_id: Option<i64> = tx
            .query_row(
                "SELECT track_id FROM playlist_items WHERE playlist_id=? AND position=?",
                params![pid, from],
                |row| row.get(0),
            )
            .optional()?;
        let track_id = track_id.ok_or_else(|| DbError::not_found(format!("position {from}")))?;
        if from < to {
            tx.execute(
                "UPDATE playlist_items SET position=position-1 \
                 WHERE playlist_id=? AND position>? AND position<=?",
                params![pid, from, to],
            )?;
        } else {
            tx.execute(
                "UPDATE playlist_items SET position=position+1 \
                 WHERE playlist_id=? AND position>=? AND position<?",
                params![pid, to, from],
            )?;
        }
        tx.execute(
            "UPDATE playlist_items SET position=? WHERE playlist_id=? AND track_id=?",
            params![to, pid, track_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// `Database::createPlaylistFromTracks`: the container and its rows in one transaction, so
    /// an import that fails halfway leaves no empty playlist behind.
    pub fn create_playlist_from_tracks(&self, name: &str, track_ids: &[i64]) -> Result<i64> {
        if name.is_empty() {
            return Err(DbError::invalid_arg(String::new()));
        }
        let tx = self.conn.unchecked_transaction()?;
        let pid = create_playlist_in(&tx, name, 0, "")?;
        for &track_id in track_ids {
            playlist_add_track_in(&tx, pid, track_id, -1)?;
        }
        tx.commit()?;
        Ok(pid)
    }

    /// Renames a playlist.
    pub fn rename_playlist(&self, pid: i64, new_name: &str) -> Result<()> {
        if pid == 0 || new_name.is_empty() {
            return Err(DbError::invalid_arg(String::new()));
        }
        let changed = self.conn.execute(
            "UPDATE playlists SET name=?, modified=? WHERE id=?",
            params![new_name, now_millis(), pid],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(format!("playlist {pid}")));
        }
        Ok(())
    }

    /// Deletes a playlist and its items.
    pub fn delete_playlist(&self, pid: i64) -> Result<()> {
        if pid == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        let changed = self
            .conn
            .execute("DELETE FROM playlists WHERE id=?", [pid])?;
        if changed == 0 {
            return Err(DbError::not_found(format!("playlist {pid}")));
        }
        Ok(())
    }

    // ------------------------------------------------------------- libraries

    /// Lists configured library roots ordered by id.
    pub fn list_libraries(&self) -> Result<Vec<Library>> {
        let mut stmt = self.conn.prepare(
            "SELECT id, path, name, date_added, last_scanned, auto_scan, recursive, extensions \
             FROM libraries ORDER BY id",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(Library {
                id: int_at(row, 0)?,
                path: text_at(row, 1)?,
                name: text_at(row, 2)?,
                date_added: int_at(row, 3)?,
                last_scanned: int_at(row, 4)?,
                auto_scan: int_at(row, 5)? != 0,
                recursive: int_at(row, 6)? != 0,
                extensions: text_at(row, 7)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// Number of stored tracks, for the configured scan's global count delta.
    pub fn count_tracks(&self) -> Result<u64> {
        let count: i64 = self
            .conn
            .query_row("SELECT COUNT(*) FROM tracks", [], |row| row.get(0))?;
        Ok(u64::try_from(count).unwrap_or(0))
    }

    /// Applies one configured-scanner batch, preserving the C++ upsert rules.
    pub fn apply_scan_batch(&self, tracks: &[TrackRow], library_id: i64) -> Result<ScanTotals> {
        if tracks.is_empty() {
            return Ok(ScanTotals::default());
        }
        let tx = self.conn.unchecked_transaction()?;
        let mut totals = ScanTotals::default();
        for discovered in tracks {
            totals.scanned += 1;
            if discovered.fingerprint == [0; 32] {
                totals.failed += 1;
                continue;
            }
            let existing_path = find_by_path_in(&tx, &discovered.path).ok().flatten();
            if existing_path
                .as_ref()
                .is_some_and(|row| row.size == discovered.size && row.mtime == discovered.mtime)
            {
                continue;
            }
            if let Some(mut updated) = find_by_fingerprint_in(&tx, &discovered.fingerprint)
                .ok()
                .flatten()
            {
                updated.path.clone_from(&discovered.path);
                updated.size = discovered.size;
                updated.mtime = discovered.mtime;
                updated.library_id = library_id;
                merge_scan_metadata(&mut updated, discovered);
                if update_track_in(&tx, &updated).is_ok() {
                    totals.updated += 1;
                } else {
                    totals.failed += 1;
                }
                if let Some(duplicate) = existing_path.as_ref().and_then(|row| {
                    (row.id != updated.id && row.fingerprint == discovered.fingerprint)
                        .then_some(row.id)
                }) {
                    let _ = delete_track_in(&tx, duplicate);
                }
            } else if let Some(mut updated) = existing_path {
                updated.fingerprint = discovered.fingerprint;
                updated.size = discovered.size;
                updated.mtime = discovered.mtime;
                updated.library_id = library_id;
                merge_scan_metadata(&mut updated, discovered);
                updated.dirty = false;
                if update_track_in(&tx, &updated).is_ok() {
                    totals.updated += 1;
                } else {
                    totals.failed += 1;
                }
            } else {
                let mut inserted = discovered.clone();
                inserted.library_id = library_id;
                inserted.date_added = now_millis();
                if insert_track_in(&tx, &inserted).is_ok() {
                    totals.added += 1;
                } else {
                    totals.failed += 1;
                }
            }
        }
        tx.commit()?;
        Ok(totals)
    }

    /// Records a completed configured scan; the C++ treats this write as best-effort.
    pub fn touch_library(&self, library_id: i64) -> Result<()> {
        let changed = self.conn.execute(
            "UPDATE libraries SET last_scanned=? WHERE id=?",
            params![now_millis(), library_id],
        )?;
        if changed == 0 {
            return Err(DbError::not_found(format!("library {library_id}")));
        }
        Ok(())
    }

    // --------------------------------------------------------------- history

    /// Records a play: increments the counter and inserts a history row.
    #[allow(clippy::too_many_arguments)]
    pub fn mark_played(
        &self,
        track_id: i64,
        started_at: i64,
        completed_at: i64,
        position_ms: i64,
        completion_pct: f64,
        queue_id: i64,
    ) -> Result<()> {
        let tx = self.conn.unchecked_transaction()?;
        let play_count: Option<i64> = tx
            .query_row(
                "SELECT play_count FROM tracks WHERE id=?",
                [track_id],
                |row| row.get(0),
            )
            .optional()?;
        let play_count = play_count.ok_or_else(|| DbError::not_found("track not found"))?;
        tx.execute(
            "UPDATE tracks SET play_count=?, last_played=? WHERE id=?",
            params![play_count + 1, completed_at, track_id],
        )?;
        tx.execute(
            "INSERT INTO history (track_id, started_at, completed_at, position_ms, completion_pct, \
             queue_id) VALUES (?,?,?,?,?,?)",
            params![
                track_id,
                started_at,
                completed_at,
                position_ms,
                completion_pct,
                normalize_queue_id(queue_id)
            ],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// Lists history newest-first, joined with track snapshots.
    pub fn history_list(&self, limit: i64) -> Result<Vec<HistoryEntry>> {
        let mut sql = String::from(
            "SELECT h.id, h.track_id, h.started_at, h.completed_at, h.position_ms, \
             h.completion_pct, h.queue_id, t.title, t.artist, t.path, t.duration \
             FROM history h JOIN tracks t ON t.id=h.track_id ORDER BY h.started_at DESC",
        );
        if limit > 0 {
            sql.push_str(" LIMIT ?");
        }
        let mut stmt = self.conn.prepare(&sql)?;
        let mut rows = if limit > 0 {
            stmt.query([limit])?
        } else {
            stmt.query([])?
        };
        let mut out = Vec::new();
        while let Some(row) = rows.next()? {
            out.push(HistoryEntry {
                id: int_at(row, 0)?,
                track_id: int_at(row, 1)?,
                started_at: int_at(row, 2)?,
                completed_at: int_at(row, 3)?,
                position_ms: int_at(row, 4)?,
                completion_pct: real_at(row, 5)?,
                queue_id: int_at(row, 6)?,
                title: text_at(row, 7)?,
                artist: text_at(row, 8)?,
                path: text_at(row, 9)?,
                duration: real_at(row, 10)?,
            });
        }
        Ok(out)
    }

    /// Clears playback history.
    pub fn history_clear(&self) -> Result<()> {
        self.conn.execute("DELETE FROM history", [])?;
        Ok(())
    }

    // ------------------------------------------------------------- bookmarks

    /// Adds a bookmark at a position in milliseconds.
    pub fn bookmark_add(&self, track_id: i64, position_ms: i64, note: &str) -> Result<()> {
        if track_id == 0 || position_ms < 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        self.conn.execute(
            "INSERT INTO bookmarks (track_id, position_ms, note, created) VALUES (?,?,?,?)",
            params![track_id, position_ms, note, now_millis()],
        )?;
        Ok(())
    }

    /// Lists bookmarks for a track ordered by position.
    pub fn list_bookmarks(&self, track_id: i64) -> Result<Vec<Bookmark>> {
        if track_id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        let mut stmt = self.conn.prepare(
            "SELECT id, track_id, position_ms, note, created FROM bookmarks \
             WHERE track_id=? ORDER BY created, id",
        )?;
        let rows = stmt.query_map([track_id], |row| {
            Ok(Bookmark {
                id: int_at(row, 0)?,
                track_id: int_at(row, 1)?,
                position_ms: int_at(row, 2)?,
                note: text_at(row, 3)?,
                created: int_at(row, 4)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<Vec<_>>>()?)
    }

    /// One bookmark by id. `Database::bookmarkGet`: a zero id is `InvalidArg` and a
    /// missing row is `NotFound`, both with the empty message that layer carries.
    pub fn bookmark_get(&self, id: i64) -> Result<Bookmark> {
        if id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        let mut stmt = self
            .conn
            .prepare("SELECT id, track_id, position_ms, note, created FROM bookmarks WHERE id=?")?;
        let mut rows = stmt.query_map([id], |row| {
            Ok(Bookmark {
                id: int_at(row, 0)?,
                track_id: int_at(row, 1)?,
                position_ms: int_at(row, 2)?,
                note: text_at(row, 3)?,
                created: int_at(row, 4)?,
            })
        })?;
        let found = rows.next().transpose()?;
        found.ok_or_else(|| DbError::not_found(String::new()))
    }

    /// Removes a bookmark by id.
    pub fn bookmark_remove(&self, id: i64) -> Result<()> {
        let changed = self
            .conn
            .execute("DELETE FROM bookmarks WHERE id=?", [id])?;
        if changed == 0 {
            return Err(DbError::not_found(format!("bookmark {id}")));
        }
        Ok(())
    }

    // ---------------------------------------------------------------- lyrics

    /// Upserts lyrics for a track.
    pub fn lyrics_set(
        &self,
        track_id: i64,
        lrc_text: &str,
        is_synced: bool,
        source: &str,
    ) -> Result<()> {
        if track_id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        let tx = self.conn.unchecked_transaction()?;
        tx.execute("DELETE FROM lyrics WHERE track_id=?", [track_id])?;
        tx.execute(
            "INSERT INTO lyrics (track_id, lrc_text, is_synced, source, fetched_at) \
             VALUES (?,?,?,?,?)",
            params![
                track_id,
                lrc_text,
                i64::from(is_synced),
                source,
                now_millis()
            ],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// Loads lyrics for a track.
    pub fn lyrics_get(&self, track_id: i64) -> Result<Lyrics> {
        if track_id == 0 {
            return Err(DbError::invalid_arg(String::new()));
        }
        self.conn
            .query_row(
                "SELECT id, track_id, lrc_text, is_synced, source, fetched_at \
                 FROM lyrics WHERE track_id=?",
                [track_id],
                |row| {
                    Ok(Lyrics {
                        id: int_at(row, 0)?,
                        track_id: int_at(row, 1)?,
                        lrc_text: text_at(row, 2)?,
                        is_synced: int_at(row, 3)? != 0,
                        source: text_at(row, 4)?,
                        fetched_at: int_at(row, 5)?,
                    })
                },
            )
            .optional()?
            // The one NotFound text the C++ db layer carries.
            .ok_or_else(|| DbError::not_found("no lyrics for track"))
    }

    /// Removes lyrics for a track.
    pub fn lyrics_remove(&self, track_id: i64) -> Result<()> {
        let changed = self
            .conn
            .execute("DELETE FROM lyrics WHERE track_id=?", [track_id])?;
        if changed == 0 {
            return Err(DbError::not_found("no lyrics for track"));
        }
        Ok(())
    }

    // ----------------------------------------------------------------- stats

    /// Returns aggregate database statistics in a single query.
    pub fn stats(&self) -> Result<PlaybackStats> {
        let mut stmt = self.conn.prepare_cached(
            "SELECT \
                (SELECT COUNT(*) FROM tracks), \
                (SELECT COUNT(*) FROM playlists), \
                (SELECT COUNT(*) FROM queue), \
                (SELECT COUNT(*) FROM history), \
                (SELECT COUNT(*) FROM bookmarks), \
                (SELECT COUNT(*) FROM libraries), \
                (SELECT COALESCE(SUM(duration), 0) FROM tracks)",
        )?;
        Ok(stmt.query_row([], |row| {
            let seconds: f64 = row.get(6)?;
            Ok(PlaybackStats {
                num_tracks: row.get(0)?,
                num_playlists: row.get(1)?,
                num_queue_items: row.get(2)?,
                num_history: row.get(3)?,
                num_bookmarks: row.get(4)?,
                num_libraries: row.get(5)?,
                total_duration_ms: (seconds * 1000.0) as i64,
            })
        })?)
    }
    /// `Database::libraryStats`: the five counts plus the top-N groups that were
    /// asked for. A group is engaged only when requested, and `top_tracks` is
    /// engaged even for a zero request, exactly as the C++ branches differ.
    pub fn library_stats(
        &self,
        top_tracks: Option<i32>,
        top_albums: Option<i32>,
        top_genres: Option<i32>,
        top_artists: Option<i32>,
    ) -> Result<LibraryReport> {
        let count = |sql: &str| -> Result<u64> {
            Ok(
                u64::try_from(self.conn.query_row(sql, [], |row| row.get::<_, i64>(0))?)
                    .unwrap_or(0),
            )
        };
        let sum_seconds = |sql: &str| -> Result<i64> {
            let seconds: f64 = self.conn.query_row(sql, [], |row| row.get(0))?;
            Ok((seconds * 1000.0) as i64)
        };
        let mut report = LibraryReport {
            tracks: count("SELECT COUNT(*) FROM tracks")?,
            queues: count("SELECT COUNT(*) FROM queue")?,
            playlists: count("SELECT COUNT(*) FROM playlists")?,
            total_duration_ms: sum_seconds("SELECT COALESCE(SUM(duration),0) FROM tracks")?,
            total_play_time_ms: sum_seconds(
                "SELECT COALESCE(SUM(play_count * duration),0) FROM tracks",
            )?,
            ..LibraryReport::default()
        };

        if let Some(limit) = top_tracks {
            let mut rows = Vec::new();
            if limit > 0 {
                let sql = format!(
                    "SELECT {TRACK_FIELDS} FROM tracks WHERE play_count > 0 \
                     ORDER BY play_count DESC LIMIT {limit}"
                );
                let mut stmt = self.conn.prepare(&sql)?;
                rows = stmt
                    .query_map([], track_from_row)?
                    .collect::<rusqlite::Result<Vec<_>>>()?;
            }
            report.top_tracks = Some(rows);
        }
        report.top_albums = self.top_by_group("album", top_albums)?;
        report.top_genres = self.top_by_group("genre", top_genres)?;
        report.top_artists = self.top_artists(top_artists)?;
        Ok(report)
    }

    /// Top albums and genres share one shape: group, count the rows, sum the plays.
    fn top_by_group(&self, column: &str, limit: Option<i32>) -> Result<Option<Vec<TopRow>>> {
        let Some(limit) = limit.filter(|n| *n > 0) else {
            return Ok(None);
        };
        let sql = format!(
            "SELECT {column}, COUNT(*), COALESCE(SUM(play_count),0) FROM tracks \
             WHERE {column} IS NOT NULL AND {column} != '' GROUP BY {column} \
             ORDER BY SUM(play_count) DESC, {column} ASC LIMIT {limit}"
        );
        let mut stmt = self.conn.prepare(&sql)?;
        let rows = stmt
            .query_map([], top_row_from_row)?
            .collect::<rusqlite::Result<Vec<_>>>()?;
        Ok(Some(rows))
    }

    /// Top artists, which the C++ computes in memory because one track's artist
    /// string can name several artists. The delimiter scan and the one-character
    /// advance (`start = next + 1`) are the C++'s own, and they are why a
    /// `"A feat. B"` credit splits into `"A"` and `"feat. B"` rather than two names:
    /// the advance is right for `";"` and harmless for `", "` because the trim
    /// removes the leftover space, but it leaves the rest of a longer delimiter.
    /// Reproducing that is the point -- a "fixed" splitter would disagree with the
    /// daemon the CLI has always talked to.
    fn top_artists(&self, limit: Option<i32>) -> Result<Option<Vec<TopRow>>> {
        const DELIMITERS: [&str; 6] = [";", ", ", " feat. ", " ft. ", " featuring ", " & "];
        let Some(limit) = limit.filter(|n| *n > 0) else {
            return Ok(None);
        };
        let mut stmt = self.conn.prepare(
            "SELECT artist, play_count FROM tracks WHERE artist IS NOT NULL AND artist != '' \
             AND play_count > 0",
        )?;
        let rows = stmt
            .query_map([], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?))
            })?
            .collect::<rusqlite::Result<Vec<_>>>()?;

        let mut tally: std::collections::BTreeMap<String, (u64, i64)> =
            std::collections::BTreeMap::new();
        for (artist, plays) in rows {
            let mut start = 0usize;
            while start < artist.len() {
                let next = DELIMITERS
                    .into_iter()
                    .filter_map(|delim| artist[start..].find(delim).map(|at| at + start))
                    .min()
                    .unwrap_or(artist.len());
                let part = artist[start..next].trim_matches([' ', '\t']);
                if !part.is_empty() {
                    let entry = tally.entry(part.to_string()).or_insert((0, 0));
                    entry.0 += 1;
                    entry.1 += plays;
                }
                if next == artist.len() {
                    break;
                }
                start = next + 1;
            }
        }

        // The C++ comparator is plays DESC then name ASC, which is what makes its
        // `std::sort` deterministic; the same tie-break is required here.
        let mut sorted: Vec<TopRow> = tally
            .into_iter()
            .map(|(name, (track_count, total_plays))| TopRow {
                name,
                track_count,
                total_plays,
            })
            .collect();
        sorted.sort_by(|a, b| {
            b.total_plays
                .cmp(&a.total_plays)
                .then_with(|| a.name.cmp(&b.name))
        });
        sorted.truncate(usize::try_from(limit).unwrap_or(usize::MAX));
        Ok(Some(sorted))
    }
}

// ------------------------------------------------------------- helpers

fn insert_track_in(conn: &Connection, t: &TrackRow) -> Result<i64> {
    let source = t.source.normalized(&t.path);
    let date_added = (t.date_added != 0).then_some(t.date_added);
    let stored = conn.prepare_cached(INSERT_TRACK)?.execute(params![
        &t.fingerprint[..],
        t.path,
        t.size,
        t.mtime,
        t.duration,
        i64::from(t.sample_rate),
        i64::from(t.channels),
        i64::from(t.bitrate),
        t.title,
        t.artist,
        t.album,
        t.album_artist,
        t.genre,
        i64::from(t.year),
        i64::from(t.track_num),
        i64::from(t.disc_num),
        t.cover_art_path,
        i64::from(t.rating),
        t.play_count,
        t.last_played,
        date_added,
        t.last_scanned,
        i64::from(t.dirty),
        t.normalized_library_id(),
        source.kind as i64,
        source.key,
        i64::from(source.available),
        source.display_name,
    ]);
    match stored {
        Ok(_) => Ok(conn.last_insert_rowid()),
        Err(err) if is_unique_violation(&err) => Err(DbError::AlreadyExists(err.to_string())),
        Err(err) => Err(err.into()),
    }
}

fn update_track_in(conn: &Connection, t: &TrackRow) -> Result<()> {
    if t.id == 0 {
        return Err(DbError::invalid_arg(String::new()));
    }
    let source = t.source.normalized(&t.path);
    let changed = conn.prepare_cached(UPDATE_TRACK)?.execute(params![
        &t.fingerprint[..],
        t.path,
        t.size,
        t.mtime,
        t.duration,
        i64::from(t.sample_rate),
        i64::from(t.channels),
        i64::from(t.bitrate),
        t.title,
        t.artist,
        t.album,
        t.album_artist,
        t.genre,
        i64::from(t.year),
        i64::from(t.track_num),
        i64::from(t.disc_num),
        t.cover_art_path,
        i64::from(t.rating),
        t.play_count,
        t.last_played,
        t.date_added,
        t.last_scanned,
        i64::from(t.dirty),
        t.normalized_library_id(),
        source.kind as i64,
        source.key,
        i64::from(source.available),
        source.display_name,
        t.id,
    ])?;
    if changed == 0 {
        return Err(DbError::not_found(format!("track {}", t.id)));
    }
    Ok(())
}

fn find_by_path_in(conn: &Connection, path: &str) -> Result<Option<TrackRow>> {
    let mut stmt = conn.prepare_cached(FIND_BY_PATH_SQL)?;
    Ok(stmt.query_row([path], track_from_row).optional()?)
}

fn find_by_fingerprint_in(conn: &Connection, fingerprint: &[u8; 32]) -> Result<Option<TrackRow>> {
    let mut stmt = conn.prepare_cached(FIND_BY_FINGERPRINT_SQL)?;
    Ok(stmt
        .query_row([&fingerprint[..]], track_from_row)
        .optional()?)
}

fn delete_track_in(conn: &Connection, id: i64) -> Result<()> {
    if id == 0 {
        return Err(DbError::invalid_arg(String::new()));
    }
    let changed = conn.execute("DELETE FROM tracks WHERE id=?", [id])?;
    if changed == 0 {
        return Err(DbError::not_found(format!("track {id}")));
    }
    Ok(())
}

fn merge_scan_metadata(target: &mut TrackRow, discovered: &TrackRow) {
    let has_metadata = !discovered.title.is_empty()
        || !discovered.artist.is_empty()
        || !discovered.album.is_empty()
        || !discovered.album_artist.is_empty()
        || !discovered.genre.is_empty()
        || discovered.year != 0
        || discovered.track_num != 0
        || discovered.disc_num != 0
        || discovered.duration > 0.0
        || discovered.sample_rate != 0
        || discovered.channels != 0
        || discovered.bitrate != 0;
    if !has_metadata {
        target.title.clear();
        target.artist.clear();
        target.album.clear();
        target.album_artist.clear();
        target.genre.clear();
        target.year = 0;
        target.track_num = 0;
        target.disc_num = 0;
        target.cover_art_path.clear();
        target.duration = 0.0;
        target.sample_rate = 0;
        target.channels = 0;
        target.bitrate = 0;
        return;
    }
    if !discovered.title.is_empty() {
        target.title.clone_from(&discovered.title);
    }
    if !discovered.artist.is_empty() {
        target.artist.clone_from(&discovered.artist);
    }
    if !discovered.album.is_empty() {
        target.album.clone_from(&discovered.album);
    }
    if !discovered.album_artist.is_empty() {
        target.album_artist.clone_from(&discovered.album_artist);
    }
    if !discovered.genre.is_empty() {
        target.genre.clone_from(&discovered.genre);
    }
    if discovered.year != 0 {
        target.year = discovered.year;
    }
    if discovered.track_num != 0 {
        target.track_num = discovered.track_num;
    }
    if discovered.disc_num != 0 {
        target.disc_num = discovered.disc_num;
    }
    if discovered.duration > 0.0 {
        target.duration = discovered.duration;
    }
    if discovered.sample_rate != 0 {
        target.sample_rate = discovered.sample_rate;
    }
    if discovered.channels != 0 {
        target.channels = discovered.channels;
    }
    if discovered.bitrate != 0 {
        target.bitrate = discovered.bitrate;
    }
}

/// `top_*` row: name, how many tracks carry it, and their summed plays.
fn top_row_from_row(row: &Row<'_>) -> rusqlite::Result<TopRow> {
    Ok(TopRow {
        name: text_at(row, 0)?,
        track_count: u64::try_from(int_at(row, 1)?).unwrap_or(0),
        total_plays: int_at(row, 2)?,
    })
}

/// Wall-clock time as Unix milliseconds, matching `utils::unixMillis`; every
/// timestamp column in the schema holds this unit.
fn now_millis() -> i64 {
    use std::time::{SystemTime, UNIX_EPOCH};
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |elapsed| {
            i64::try_from(elapsed.as_millis()).unwrap_or(i64::MAX)
        })
}

fn normalize_queue_id(qid: i64) -> i64 {
    if qid == 0 {
        1
    } else {
        qid
    }
}

fn is_unique_violation(err: &rusqlite::Error) -> bool {
    matches!(
        err,
        rusqlite::Error::SqliteFailure(code, _)
            if code.code == rusqlite::ErrorCode::ConstraintViolation
    ) && err.to_string().contains("UNIQUE")
}

fn int_at(row: &Row<'_>, index: usize) -> rusqlite::Result<i64> {
    match row.get_ref(index)? {
        ValueRef::Integer(value) => Ok(value),
        ValueRef::Real(value) => Ok(value as i64),
        ValueRef::Text(bytes) => Ok(std::str::from_utf8(bytes)
            .ok()
            .and_then(|text| text.trim().parse().ok())
            .unwrap_or(0)),
        ValueRef::Null | ValueRef::Blob(_) => Ok(0),
    }
}

fn real_at(row: &Row<'_>, index: usize) -> rusqlite::Result<f64> {
    match row.get_ref(index)? {
        ValueRef::Integer(value) => Ok(value as f64),
        ValueRef::Real(value) => Ok(value),
        ValueRef::Text(bytes) => Ok(std::str::from_utf8(bytes)
            .ok()
            .and_then(|text| text.trim().parse().ok())
            .unwrap_or(0.0)),
        ValueRef::Null | ValueRef::Blob(_) => Ok(0.0),
    }
}

fn text_at(row: &Row<'_>, index: usize) -> rusqlite::Result<String> {
    match row.get_ref(index)? {
        ValueRef::Text(bytes) => Ok(String::from_utf8_lossy(bytes).into_owned()),
        _ => Ok(String::new()),
    }
}

fn fingerprint_at(row: &Row<'_>, index: usize) -> rusqlite::Result<[u8; 32]> {
    let mut out = [0_u8; 32];
    if let ValueRef::Blob(bytes) = row.get_ref(index)? {
        if bytes.len() == out.len() {
            out.copy_from_slice(bytes);
        }
    }
    Ok(out)
}

fn track_from_row(row: &Row<'_>) -> rusqlite::Result<TrackRow> {
    Ok(TrackRow {
        id: int_at(row, 0)?,
        fingerprint: fingerprint_at(row, 1)?,
        path: text_at(row, 2)?,
        size: int_at(row, 3)?,
        mtime: int_at(row, 4)?,
        duration: real_at(row, 5)?,
        sample_rate: u32::try_from(int_at(row, 6)?).unwrap_or(0),
        channels: u32::try_from(int_at(row, 7)?).unwrap_or(0),
        bitrate: i32::try_from(int_at(row, 8)?).unwrap_or(0),
        title: text_at(row, 9)?,
        artist: text_at(row, 10)?,
        album: text_at(row, 11)?,
        album_artist: text_at(row, 12)?,
        genre: text_at(row, 13)?,
        year: i32::try_from(int_at(row, 14)?).unwrap_or(0),
        track_num: i32::try_from(int_at(row, 15)?).unwrap_or(0),
        disc_num: i32::try_from(int_at(row, 16)?).unwrap_or(0),
        cover_art_path: text_at(row, 17)?,
        rating: i32::try_from(int_at(row, 18)?).unwrap_or(0),
        play_count: int_at(row, 19)?,
        last_played: int_at(row, 20)?,
        date_added: int_at(row, 21)?,
        last_scanned: int_at(row, 22)?,
        dirty: int_at(row, 23)? != 0,
        library_id: int_at(row, 24)?,
        source: SourceRef {
            kind: crate::model::SourceKind::from_db(int_at(row, 25)?),
            key: text_at(row, 26)?,
            available: int_at(row, 27)? != 0,
            display_name: text_at(row, 28)?,
        },
        replay_gain_track: real_at(row, 29)?,
        replay_gain_album: real_at(row, 30)?,
    })
}

fn queue_item_from_row(row: &Row<'_>) -> rusqlite::Result<QueueItem> {
    Ok(QueueItem {
        id: int_at(row, 0)?,
        queue_id: int_at(row, 1)?,
        track_id: int_at(row, 2)?,
        position: int_at(row, 3)?,
        added: int_at(row, 4)?,
    })
}

fn playlist_from_row(row: &Row<'_>) -> rusqlite::Result<Playlist> {
    Ok(Playlist {
        id: int_at(row, 0)?,
        name: text_at(row, 1)?,
        playlist_type: i32::try_from(int_at(row, 2)?).unwrap_or(0),
        smart_query: text_at(row, 3)?,
        created: int_at(row, 4)?,
        modified: int_at(row, 5)?,
        library_id: int_at(row, 6)?,
    })
}

/// `createPlaylistLocked`, against any connection or transaction.
fn create_playlist_in(
    conn: &Connection,
    name: &str,
    playlist_type: i32,
    smart_query: &str,
) -> Result<i64> {
    if name.is_empty() {
        return Err(DbError::invalid_arg(String::new()));
    }
    let now = now_millis();
    conn.execute(
        "INSERT INTO playlists (name, type, smart_query, created, modified) VALUES (?,?,?,?,?)",
        params![name, playlist_type, smart_query, now, now],
    )?;
    Ok(conn.last_insert_rowid())
}

/// `playlistAddTrackLocked`: append when `index < 0`, otherwise shift the tail and insert.
fn playlist_add_track_in(conn: &Connection, pid: i64, track_id: i64, index: i64) -> Result<()> {
    if pid == 0 || track_id == 0 {
        return Err(DbError::invalid_arg(String::new()));
    }
    let position = if index < 0 {
        let next: i64 = conn.query_row(
            "SELECT COALESCE(MAX(position), -1)+1 FROM playlist_items WHERE playlist_id=?",
            [pid],
            |row| row.get(0),
        )?;
        next.max(0)
    } else {
        conn.execute(
            "UPDATE playlist_items SET position=position+1 \
             WHERE playlist_id=? AND position>=?",
            params![pid, index],
        )?;
        index
    };
    conn.execute(
        "INSERT INTO playlist_items (playlist_id, track_id, position, added) VALUES (?,?,?,?)",
        params![pid, track_id, position, now_millis()],
    )?;
    Ok(())
}

fn position_at_index(conn: &Connection, qid: i64, index: i64) -> Result<Option<i64>> {
    let mut stmt = conn.prepare_cached(
        "SELECT position FROM queue WHERE queue_id=? ORDER BY position LIMIT 1 OFFSET ?",
    )?;
    Ok(stmt
        .query_row(params![qid, index], |row| row.get(0))
        .optional()?)
}

fn queue_row_ids(conn: &Connection, qid: i64) -> Result<Vec<i64>> {
    let mut stmt =
        conn.prepare_cached("SELECT id FROM queue WHERE queue_id=? ORDER BY position")?;
    let ids = stmt
        .query_map([qid], |row| row.get::<_, i64>(0))?
        .collect::<rusqlite::Result<Vec<_>>>()?;
    Ok(ids)
}

/// `assignQueuePositions`: rewrites the listed row ids with `base + i * POSITION_GAP`.
fn assign_queue_positions(conn: &Connection, ids: &[i64], base: i64) -> Result<()> {
    let mut stmt = conn.prepare_cached("UPDATE queue SET position=? WHERE id=?")?;
    for (index, id) in ids.iter().enumerate() {
        let idx = i64::try_from(index).map_err(|_| DbError::invalid_arg("queue index overflow"))?;
        let pos = idx
            .checked_mul(POSITION_GAP)
            .and_then(|offset| base.checked_add(offset))
            .ok_or_else(|| DbError::invalid_arg("queue position overflow"))?;
        stmt.execute(params![pos, id])?;
    }
    Ok(())
}

fn renormalize_queue(conn: &Connection, qid: i64) -> Result<()> {
    let ids = queue_row_ids(conn, qid)?;
    assign_queue_positions(conn, &ids, 0)
}

fn enqueue_in(conn: &Connection, qid: i64, track_id: i64, index: i64) -> Result<()> {
    if track_id == 0 {
        return Err(DbError::invalid_arg(String::new()));
    }
    let position = if index < 0 {
        let max: i64 = conn.query_row(
            "SELECT COALESCE(MAX(position), -1) FROM queue WHERE queue_id=?",
            [qid],
            |row| row.get(0),
        )?;
        if max < 0 {
            0
        } else {
            max.checked_add(POSITION_GAP)
                .ok_or_else(|| DbError::invalid_arg("queue position overflow"))?
        }
    } else {
        let mut prev = if index > 0 {
            position_at_index(conn, qid, index - 1)?
        } else {
            None
        };
        let mut next = position_at_index(conn, qid, index)?;
        if matches!((prev, next), (Some(a), Some(b)) if b - a <= 1) {
            renormalize_queue(conn, qid)?;
            prev = if index > 0 {
                position_at_index(conn, qid, index - 1)?
            } else {
                None
            };
            next = position_at_index(conn, qid, index)?;
        }
        match (prev, next) {
            (Some(prev), Some(next)) => i64::midpoint(prev, next),
            (Some(prev), None) => prev
                .checked_add(POSITION_GAP)
                .ok_or_else(|| DbError::invalid_arg("queue position overflow"))?,
            (None, Some(next)) => next
                .checked_sub(POSITION_GAP)
                .ok_or_else(|| DbError::invalid_arg("queue position overflow"))?,
            (None, None) => 0,
        }
    };
    conn.execute(
        "INSERT INTO queue (queue_id, track_id, position, added) VALUES (?,?,?,?)",
        params![qid, track_id, position, now_millis()],
    )?;
    Ok(())
}

fn queue_clear_in(conn: &Connection, qid: i64) -> Result<()> {
    conn.execute("DELETE FROM queue WHERE queue_id=?", [qid])?;
    Ok(())
}

/// Port of `internal::escapeLike`.
fn escape_like(term: &str) -> String {
    let mut out = String::with_capacity(term.len() + 4);
    for ch in term.chars() {
        if matches!(ch, '%' | '_' | '\\') {
            out.push('\\');
        }
        out.push(ch);
    }
    out
}

/// Port of `internal::sanitizeFtsTerm`.
fn sanitize_fts_term(term: &str) -> String {
    if term.is_empty() {
        return String::new();
    }
    let mut cleaned = String::with_capacity(term.len());
    for ch in term.chars() {
        if matches!(ch, '\'' | '*' | ':' | '-' | '(' | ')' | '^' | '~') {
            continue;
        }
        if ch == '"' {
            cleaned.push_str("\"\"");
        } else {
            cleaned.push(ch);
        }
    }
    let mut upper = cleaned.to_ascii_uppercase();
    for op in [" AND ", " OR ", " NOT ", " NEAR "] {
        let mut pos = 0;
        while let Some(rel) = upper[pos..].find(op) {
            let abs = pos + rel;
            upper.replace_range(abs..abs + op.len(), &" ".repeat(op.len()));
            cleaned.replace_range(abs..abs + op.len(), &" ".repeat(op.len()));
            pos = abs + op.len();
        }
    }
    for op in ["AND ", "OR ", "NOT ", "NEAR "] {
        if upper.starts_with(op) {
            upper.replace_range(0..op.len(), &" ".repeat(op.len()));
            cleaned.replace_range(0..op.len(), &" ".repeat(op.len()));
        }
    }
    for op in [" AND", " OR", " NOT", " NEAR"] {
        if upper.ends_with(op) {
            let start = upper.len() - op.len();
            upper.replace_range(start.., &" ".repeat(op.len()));
            cleaned.replace_range(start.., &" ".repeat(op.len()));
        }
    }
    let mut collapsed = String::with_capacity(cleaned.len());
    let mut last_space = false;
    for ch in cleaned.chars() {
        if ch == ' ' {
            if !last_space {
                collapsed.push(' ');
                last_space = true;
            }
        } else {
            collapsed.push(ch);
            last_space = false;
        }
    }
    collapsed.trim().to_string()
}
