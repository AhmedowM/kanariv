#include <sqlite3.h>

#include <array>
#include <expected>
#include <format>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <storage/migration.hpp>
#include <storage/stmt_helpers.hpp>
#include <storage/transaction.hpp>
#include <string>
#include <string_view>
#include <tuple>
#include <utility>

namespace kanariv::storage::internal {

namespace {

using kanariv::utils::makeError;
using kanariv::utils::StatusCode;

/**
 * @brief Connection-level pragmas applied before any migration transaction.
 * @details `journal_mode` and `page_size` cannot change inside a transaction,
 * so these run once on the raw handle in `Storage::open()`.
 */
inline constexpr std::string_view connectionPragmas =
#ifndef __EMSCRIPTEN__
    "PRAGMA journal_mode=WAL;"
#endif
    "PRAGMA synchronous=NORMAL;"
    "PRAGMA cache_size=-2000;"
    "PRAGMA busy_timeout=5000;"
    "PRAGMA page_size=4096;"
    "PRAGMA foreign_keys=ON;";

/**
 * @brief Base schema: every table, index and trigger that exists in version 1.
 * @details `CREATE ... IF NOT EXISTS` makes this step safe for databases that
 * were created before versioning: tables missing because the old single-script
 * initialisation aborted are created here. The queue uniqueness index is not
 * part of this step -- legacy rows may hold duplicate positions and are
 * normalised by version 2 first. The row-update trigger is created by version 4.
 * Timestamp columns are INTEGER epoch milliseconds and every writer binds them;
 * version 10 converts the values older files already stored.
 */
inline constexpr std::string_view baseSchema =
    "CREATE TABLE IF NOT EXISTS libraries ("
    "id INTEGER PRIMARY KEY,"
    "path TEXT NOT NULL UNIQUE,"
    "name TEXT,"
    "date_added INTEGER NOT NULL DEFAULT 0,"
    "last_scanned INTEGER,"
    "auto_scan BOOLEAN DEFAULT 1,"
    "recursive BOOLEAN DEFAULT 1,"
    "extensions TEXT DEFAULT 'mp3,flac,ogg,wav,m4a'"
    ");"
    "CREATE TABLE IF NOT EXISTS tracks ("
    "id INTEGER PRIMARY KEY,"
    "fingerprint BLOB(32) NOT NULL UNIQUE,"
    "path TEXT NOT NULL,"
    "size INTEGER,"
    "mtime INTEGER,"
    "duration REAL,"
    "sample_rate INTEGER,"
    "channels INTEGER,"
    "bitrate INTEGER,"
    "title TEXT,"
    "artist TEXT,"
    "album TEXT,"
    "album_artist TEXT,"
    "genre TEXT,"
    "year INTEGER,"
    "track_num INTEGER,"
    "disc_num INTEGER,"
    "cover_art_path TEXT,"
    "rating INTEGER DEFAULT 0,"
    "play_count INTEGER DEFAULT 0,"
    "last_played INTEGER NOT NULL DEFAULT 0,"
    "date_added INTEGER,"
    "last_scanned INTEGER NOT NULL DEFAULT 0,"
    "dirty BOOLEAN DEFAULT 0,"
    "library_id INTEGER DEFAULT 1 REFERENCES libraries(id),"
    "source_kind INTEGER NOT NULL DEFAULT 0,"
    "source_key TEXT NOT NULL DEFAULT '',"
    "source_available BOOLEAN NOT NULL DEFAULT 1,"
    "source_display_name TEXT,"
    "replay_gain_track REAL DEFAULT 0,"
    "replay_gain_album REAL DEFAULT 0"
    ");"
    "CREATE INDEX IF NOT EXISTS idx_tracks_path ON tracks(path);"
    "CREATE INDEX IF NOT EXISTS idx_tracks_artist_album ON tracks(artist, album);"
    "CREATE INDEX IF NOT EXISTS idx_tracks_library ON tracks(library_id);"
    "CREATE TABLE IF NOT EXISTS playlists ("
    "id INTEGER PRIMARY KEY,"
    "name TEXT NOT NULL,"
    "type INTEGER NOT NULL DEFAULT 0,"
    "smart_query TEXT,"
    "created INTEGER NOT NULL DEFAULT 0,"
    "modified INTEGER NOT NULL DEFAULT 0,"
    "library_id INTEGER DEFAULT 1 REFERENCES libraries(id)"
    ");"
    "CREATE TABLE IF NOT EXISTS playlist_items ("
    "playlist_id INTEGER REFERENCES playlists(id) ON DELETE CASCADE,"
    "track_id INTEGER REFERENCES tracks(id) ON DELETE CASCADE,"
    "position INTEGER NOT NULL,"
    "added INTEGER NOT NULL DEFAULT 0,"
    "PRIMARY KEY (playlist_id, track_id)"
    ");"
    "CREATE INDEX IF NOT EXISTS idx_playlist_items_pos ON playlist_items(playlist_id, position);"
    "CREATE TABLE IF NOT EXISTS queue ("
    "id INTEGER PRIMARY KEY,"
    "queue_id INTEGER NOT NULL DEFAULT 1,"
    "track_id INTEGER REFERENCES tracks(id) ON DELETE CASCADE,"
    "position INTEGER NOT NULL,"
    "added INTEGER NOT NULL DEFAULT 0,"
    "UNIQUE(queue_id, position)"
    ");"
    "INSERT OR IGNORE INTO libraries (id, path, name) VALUES (1, '', 'default');"
    "CREATE TABLE IF NOT EXISTS queues ("
    "id INTEGER PRIMARY KEY,"
    "name TEXT NOT NULL,"
    "repeat_mode INTEGER DEFAULT 0,"
    "temp INTEGER DEFAULT 0,"
    "library_id INTEGER DEFAULT 1 REFERENCES libraries(id)"
    ");"
    "INSERT OR IGNORE INTO queues (id, name, repeat_mode, library_id) VALUES (1, 'default', 0, 1);"
    "CREATE TABLE IF NOT EXISTS history ("
    "id INTEGER PRIMARY KEY,"
    "track_id INTEGER REFERENCES tracks(id) ON DELETE CASCADE,"
    "started_at INTEGER NOT NULL,"
    "completed_at INTEGER,"
    "position_ms INTEGER,"
    "completion_pct REAL,"
    "queue_id INTEGER DEFAULT 1"
    ");"
    "CREATE INDEX IF NOT EXISTS idx_history_track_started ON history(track_id, started_at);"
    "CREATE TABLE IF NOT EXISTS bookmarks ("
    "id INTEGER PRIMARY KEY,"
    "track_id INTEGER REFERENCES tracks(id) ON DELETE CASCADE,"
    "position_ms INTEGER NOT NULL,"
    "note TEXT,"
    "created INTEGER NOT NULL DEFAULT 0"
    ");"
    "CREATE TABLE IF NOT EXISTS lyrics ("
    "id INTEGER PRIMARY KEY,"
    "track_id INTEGER REFERENCES tracks(id) ON DELETE CASCADE,"
    "lrc_text TEXT,"
    "is_synced BOOLEAN DEFAULT 0,"
    "source TEXT,"
    "fetched_at INTEGER NOT NULL DEFAULT 0"
    ");"
    "CREATE TABLE IF NOT EXISTS eq_presets ("
    "id INTEGER PRIMARY KEY,"
    "name TEXT NOT NULL UNIQUE,"
    "bands_json TEXT NOT NULL"
    ");"
    "CREATE VIRTUAL TABLE IF NOT EXISTS tracks_fts USING fts5("
    "title, artist, album, album_artist, genre,"
    "content='tracks', content_rowid='id', tokenize='porter unicode61'"
    ");"
    "CREATE TRIGGER IF NOT EXISTS tracks_ai AFTER INSERT ON tracks BEGIN "
    "INSERT INTO tracks_fts(rowid, title, artist, album, album_artist, genre) "
    "VALUES (new.id, new.title, new.artist, new.album, new.album_artist, new.genre);"
    "END;"
    "CREATE TRIGGER IF NOT EXISTS tracks_ad AFTER DELETE ON tracks BEGIN "
    "INSERT INTO tracks_fts(tracks_fts, rowid, title, artist, album, album_artist, genre) "
    "VALUES ('delete', old.id, old.title, old.artist, old.album, old.album_artist, old.genre);"
    "END;";

/**
 * @brief Renumbers every queue to full gap positions, then enforces uniqueness.
 * @details The stored ordering value is internal (public queue APIs take
 * zero-based indices), so renumbering preserves observable order while giving
 * every row a unique `(queue_id, position)`. The rank is computed once into a
 * temporary table so the correlated UPDATE cannot see its own intermediate rows.
 */
inline constexpr std::string_view queuePositionUniqueness =
    "CREATE TEMP TABLE IF NOT EXISTS queue_rank AS "
    "SELECT id, (ROW_NUMBER() OVER (PARTITION BY queue_id ORDER BY position, id) - 1) * 1000000000 "
    "AS pos FROM queue;"
    "UPDATE queue SET position = COALESCE((SELECT MAX(ABS(position)) FROM queue), 0) + 1000000000 "
    "+ id;"
    "UPDATE queue SET position = (SELECT pos FROM queue_rank WHERE queue_rank.id = queue.id);"
    "DROP TABLE queue_rank;"
    "CREATE UNIQUE INDEX IF NOT EXISTS idx_queue_queue_pos ON queue(queue_id, position);";

/**
 * @brief Row-update trigger scoped to the columns `tracks_fts` indexes.
 * @details `UPDATE OF` fires only when a statement names one of these columns,
 * so play-count, rating, dirty and scan writes no longer rewrite FTS rows.
 * The trigger is dropped first because `CREATE TRIGGER IF NOT EXISTS` would
 * keep an older, unscoped definition on an existing database.
 */
inline constexpr std::string_view scopedFtsUpdateTrigger =
    "DROP TRIGGER IF EXISTS tracks_au;"
    "CREATE TRIGGER tracks_au AFTER UPDATE OF title, artist, album, album_artist, genre ON tracks "
    "BEGIN "
    "INSERT INTO tracks_fts(tracks_fts, rowid, title, artist, album, album_artist, genre) "
    "VALUES ('delete', old.id, old.title, old.artist, old.album, old.album_artist, old.genre);"
    "INSERT INTO tracks_fts(rowid, title, artist, album, album_artist, genre) "
    "VALUES (new.id, new.title, new.artist, new.album, new.album_artist, new.genre);"
    "END;";

/**
 * @brief Version 6: drops indexes that duplicate a table constraint.
 * @details `tracks.fingerprint` and `queue(queue_id, position)` already carry
 * `UNIQUE` constraints, so their separate indexes only add write
 * amplification. `idx_tracks_path` stays non-unique on purpose: identity is
 * `(source_kind, source_key)` since version 3, and making path unique would
 * reject rows instead of letting the scanner resolve them.
 */
inline constexpr std::string_view dropRedundantIndexes =
    "DROP INDEX IF EXISTS idx_tracks_fingerprint;"
    "DROP INDEX IF EXISTS idx_queue_queue_pos;";

kanariv::utils::Expected<void> execSql(sqlite3* db, std::string_view sql,
                                       std::string_view context) {
    char* err = nullptr;
    SqliteErrGuard guard{err};
    int rc = sqlite3_exec(db, std::string(sql).c_str(), nullptr, nullptr, &err);
    if (rc != SQLITE_OK)
        return std::unexpected{makeError(
            StatusCode::Corrupt, std::string(context) + ": " + (err ? err : sqlite3_errmsg(db)))};
    return {};
}

kanariv::utils::Expected<void> setUserVersion(sqlite3* db, int version, std::string_view context) {
    return execSql(db, "PRAGMA user_version = " + std::to_string(version), context);
}

kanariv::utils::Expected<bool> hasColumn(sqlite3* db, std::string_view table,
                                         std::string_view column) {
    std::string sql = "PRAGMA table_info(" + std::string(table) + ")";
    sqlite3_stmt* raw = nullptr;
    if (sqlite3_prepare_v2(db, sql.c_str(), -1, &raw, nullptr) != SQLITE_OK)
        return std::unexpected{makeError(StatusCode::Corrupt, sqlite3_errmsg(db))};
    StmtGuard guard{raw};
    while (sqlite3_step(raw) == SQLITE_ROW) {
        const auto* name = reinterpret_cast<const char*>(sqlite3_column_text(raw, 1));
        if (name && column == name)
            return true;
    }
    return false;
}

kanariv::utils::Expected<void> ensureColumn(sqlite3* db, std::string_view table,
                                            std::string_view column, std::string_view alterSql) {
    auto exists = hasColumn(db, table, column);
    if (!exists)
        return std::unexpected{exists.error()};
    if (*exists)
        return {};
    return execSql(db, alterSql, "add column " + std::string(table) + '.' + std::string(column));
}

/**
 * @brief Version 3: columns and identity backfill for pre-source-identity files.
 * @details Idempotent because legacy databases at `user_version == 0` may
 * already hold any subset of these columns from the old unconditional ALTERs.
 */
kanariv::utils::Expected<void> migrateSourceIdentity(sqlite3* db) {
    for (const auto& [table, column, alter] :
         std::array<std::tuple<std::string_view, std::string_view, std::string_view>, 7>{
             {std::tuple{"queues", "temp", "ALTER TABLE queues ADD COLUMN temp INTEGER DEFAULT 0"},
              std::tuple{"tracks", "source_kind",
                         "ALTER TABLE tracks ADD COLUMN source_kind INTEGER NOT NULL DEFAULT 0"},
              std::tuple{"tracks", "source_key",
                         "ALTER TABLE tracks ADD COLUMN source_key TEXT NOT NULL DEFAULT ''"},
              std::tuple{
                  "tracks", "source_available",
                  "ALTER TABLE tracks ADD COLUMN source_available BOOLEAN NOT NULL DEFAULT 1"},
              std::tuple{"tracks", "source_display_name",
                         "ALTER TABLE tracks ADD COLUMN source_display_name TEXT"},
              std::tuple{"tracks", "replay_gain_track",
                         "ALTER TABLE tracks ADD COLUMN replay_gain_track REAL DEFAULT 0"},
              std::tuple{"tracks", "replay_gain_album",
                         "ALTER TABLE tracks ADD COLUMN replay_gain_album REAL DEFAULT 0"}}}) {
        if (auto r = ensureColumn(db, table, column, alter); !r)
            return r;
    }
    // Existing rows were path-only. Give them an explicit source identity so
    // (source_kind, source_key) deduplication works without rewriting paths.
    if (auto r = execSql(db,
                         "UPDATE tracks SET source_key=path, source_display_name=path "
                         "WHERE source_kind=0 AND source_key=''",
                         "backfill track source identity");
        !r) {
        return r;
    }
    return execSql(
        db, "CREATE INDEX IF NOT EXISTS idx_tracks_source ON tracks(source_kind, source_key)",
        "create track source index");
}

/**
 * @brief Version 7: drops the unused soft-delete column.
 * @details Deleting a track is remove-and-forget, so no row ever had a
 * non-null `deleted_at`. A database created by version 1 of this schema never
 * had the column, hence the guard; it is neither indexed nor named by any
 * trigger or view, which is the prerequisite for `DROP COLUMN`.
 */
kanariv::utils::Expected<void> dropDeletedAt(sqlite3* db) {
    auto exists = hasColumn(db, "tracks", "deleted_at");
    if (!exists)
        return std::unexpected{exists.error()};
    if (!*exists)
        return {};
    return execSql(db, "ALTER TABLE tracks DROP COLUMN deleted_at", "drop tracks.deleted_at");
}

/**
 * @brief Version 10: one timestamp unit across the schema.
 * @details Every timestamp column holds epoch milliseconds (`types::UnixMillis`).
 * Older files mixed three encodings: TEXT from `CURRENT_TIMESTAMP` defaults,
 * epoch seconds from the scanner, and epoch milliseconds for the columns the
 * engine already stamped (history, `tracks.last_played`). The CASE preserves
 * NULL and the 0 "unset" sentinel, parses TEXT through SQLite's date functions,
 * and multiplies anything below 1e11 by 1000 -- a seconds value stays below
 * that boundary until year 5138, while any millisecond value since 1973 is
 * larger.
 */
kanariv::utils::Expected<void> migrateTimestampsToMillis(sqlite3* db) {
    static constexpr std::array<std::pair<std::string_view, std::string_view>, 13> columns{{
        {"libraries", "date_added"},
        {"libraries", "last_scanned"},
        {"tracks", "last_played"},
        {"tracks", "date_added"},
        {"tracks", "last_scanned"},
        {"playlists", "created"},
        {"playlists", "modified"},
        {"playlist_items", "added"},
        {"queue", "added"},
        {"history", "started_at"},
        {"history", "completed_at"},
        {"bookmarks", "created"},
        {"lyrics", "fetched_at"},
    }};
    for (const auto& [table, column] : columns) {
        const std::string sql = std::format(
            "UPDATE {} SET {}=CASE WHEN {} IS NULL THEN NULL "
            "WHEN typeof({})='text' THEN CAST(COALESCE(strftime('%s', {}), '0') AS INTEGER)*1000 "
            "WHEN {}<100000000000 THEN {}*1000 ELSE {} END",
            table, column, column, column, column, column, column, column);
        if (auto r = execSql(db, sql, "timestamp unit"); !r)
            return r;
    }
    return {};
}

kanariv::utils::Expected<void> migrateQueuePlaybackState(sqlite3* db) {
    if (auto r = ensureColumn(
            db, "queues", "current_entry_id",
            "ALTER TABLE queues ADD COLUMN current_entry_id INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r =
            ensureColumn(db, "queues", "position_ms",
                         "ALTER TABLE queues ADD COLUMN position_ms INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_enabled",
            "ALTER TABLE queues ADD COLUMN shuffle_enabled INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_pending_next_cycle",
            "ALTER TABLE queues ADD COLUMN shuffle_pending_next_cycle INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_cycle_policy",
            "ALTER TABLE queues ADD COLUMN shuffle_cycle_policy INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_perm_json",
            "ALTER TABLE queues ADD COLUMN shuffle_perm_json TEXT NOT NULL DEFAULT '[]'");
        !r)
        return r;
    return {};
}

} // namespace

kanariv::utils::Expected<void> configureConnection(sqlite3* db) {
    if (!db)
        return std::unexpected{makeError(StatusCode::InvalidArg, "null db")};
    return execSql(db, connectionPragmas, "connection pragmas");
}

kanariv::utils::Expected<void> migrateResumeAndFolderPrefs(sqlite3* db) {
    if (auto r = ensureColumn(
            db, "tracks", "resume_position_ms",
            "ALTER TABLE tracks ADD COLUMN resume_position_ms INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    return execSql(db,
                   "CREATE TABLE IF NOT EXISTS folder_prefs ("
                   "path TEXT PRIMARY KEY, "
                   "remember_position BOOLEAN NOT NULL DEFAULT 0, "
                   "excluded BOOLEAN NOT NULL DEFAULT 0);",
                   "create folder_prefs");
}

kanariv::utils::Expected<void> migrateDeviceProfiles(sqlite3* db) {
    return execSql(db,
                   "CREATE TABLE IF NOT EXISTS device_profiles ("
                   "device_key TEXT PRIMARY KEY, "
                   "display_name TEXT NOT NULL DEFAULT '', "
                   "eq_preset TEXT NOT NULL DEFAULT '', "
                   "preamp_db REAL NOT NULL DEFAULT 0.0, "
                   "crossfeed_preset INTEGER NOT NULL DEFAULT 0, "
                   "volume REAL NOT NULL DEFAULT -1.0, "
                   "auto_apply BOOLEAN NOT NULL DEFAULT 1);",
                   "create device_profiles");
}

kanariv::utils::Expected<void> migrateCueTracks(sqlite3* db) {
    if (auto r = ensureColumn(
            db, "tracks", "cue_sheet_path",
            "ALTER TABLE tracks ADD COLUMN cue_sheet_path TEXT NOT NULL DEFAULT ''");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "tracks", "cue_start_ms",
            "ALTER TABLE tracks ADD COLUMN cue_start_ms INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    return ensureColumn(db, "tracks", "cue_end_ms",
                        "ALTER TABLE tracks ADD COLUMN cue_end_ms INTEGER NOT NULL DEFAULT 0");
}

std::span<const MigrationStep> schemaMigrations() noexcept {
    static constexpr std::array<MigrationStep, 15> steps{{
        MigrationStep{1, "base schema", baseSchema, nullptr},
        MigrationStep{2, "queue position uniqueness", queuePositionUniqueness, nullptr},
        MigrationStep{3, "track source identity", {}, &migrateSourceIdentity},
        MigrationStep{4, "scoped fts update trigger", scopedFtsUpdateTrigger, nullptr},
        // Older scans wrote a mis-scaled loudness heuristic into both gain
        // columns; the scanner no longer produces gain values at all (M10), so
        // the stale numbers are cleared rather than reinterpreted. The explicit
        // analyze pass is the only writer now (setReplayGainLocked).
        MigrationStep{5, "clear mis-scaled replay gain",
                      "UPDATE tracks SET replay_gain_track=0, replay_gain_album=0", nullptr},
        MigrationStep{6, "drop redundant indexes", dropRedundantIndexes, nullptr},
        MigrationStep{7, "drop soft-delete column", {}, &dropDeletedAt},
        // Per-track history lookups already walk idx_history_track_started; the
        // global "recently played" query had no index and scanned the table.
        MigrationStep{8, "history timeline index",
                      "CREATE INDEX IF NOT EXISTS idx_history_started ON history(started_at DESC)",
                      nullptr},
        // The single-row `engine_state` table was replaced by the JSON sidecar
        // and only pre-versioning databases still carry it. Readers are gone,
        // so this step retires the data instead of importing it.
        MigrationStep{9, "drop legacy engine state table", "DROP TABLE IF EXISTS engine_state;",
                      nullptr},
        MigrationStep{10, "timestamps as unix milliseconds", {}, &migrateTimestampsToMillis},
        MigrationStep{
            11, "missing query indexes",
            "CREATE INDEX IF NOT EXISTS idx_bookmarks_track ON bookmarks(track_id);"
            "CREATE INDEX IF NOT EXISTS idx_lyrics_track ON lyrics(track_id);"
            "CREATE INDEX IF NOT EXISTS idx_queue_qid_track ON queue(queue_id, track_id);"
            "CREATE INDEX IF NOT EXISTS idx_playlist_items_track ON playlist_items(track_id);"
            "CREATE INDEX IF NOT EXISTS idx_tracks_play_count ON tracks(play_count);",
            nullptr},
        MigrationStep{12, "per-queue playback state", {}, &migrateQueuePlaybackState},
        MigrationStep{13, "track resume position and folder prefs", {},
                      &migrateResumeAndFolderPrefs},
        MigrationStep{14, "per-device audio profiles", {}, &migrateDeviceProfiles},
        MigrationStep{15, "cue sheet virtual track bounds", {}, &migrateCueTracks},
    }};
    return steps;
}

kanariv::utils::Expected<int> readUserVersion(sqlite3* db) {
    if (!db)
        return std::unexpected{makeError(StatusCode::InvalidArg, "null db")};
    sqlite3_stmt* raw = nullptr;
    if (sqlite3_prepare_v2(db, "PRAGMA user_version", -1, &raw, nullptr) != SQLITE_OK)
        return std::unexpected{makeError(StatusCode::Corrupt, sqlite3_errmsg(db))};
    StmtGuard guard{raw};
    if (sqlite3_step(raw) != SQLITE_ROW)
        return std::unexpected{makeError(StatusCode::Corrupt, "cannot read user_version")};
    return sqlite3_column_int(raw, 0);
}

kanariv::utils::Expected<void> applyMigrations(sqlite3* db, std::span<const MigrationStep> steps) {
    if (!db)
        return std::unexpected{makeError(StatusCode::InvalidArg, "null db")};
    auto stored = readUserVersion(db);
    if (!stored)
        return std::unexpected{stored.error()};
    int current = *stored;
    const int latest = steps.empty() ? 0 : steps.back().version;
    if (current > latest) {
        return std::unexpected{makeError(
            StatusCode::Corrupt, "database schema version " + std::to_string(current) +
                                     " is newer than supported version " + std::to_string(latest))};
    }
    for (const auto& step : steps) {
        if (step.version <= current)
            continue;
        const std::string context = "schema migration " + std::to_string(step.version) + " (" +
                                    std::string(step.name) + ")";
        auto tx = DbTransaction::begin(db);
        if (!tx) {
            return std::unexpected{makeError(tx.error().code, context + ": " + tx.error().message)};
        }
        // Any error return below destroys `tx`, which rolls the step back.
        if (step.apply) {
            if (auto r = step.apply(db); !r)
                return std::unexpected{
                    makeError(StatusCode::Corrupt, context + ": " + r.error().message)};
        } else if (!step.sql.empty()) {
            if (auto r = execSql(db, step.sql, context); !r)
                return std::unexpected{r.error()};
        }
        if (auto r = setUserVersion(db, step.version, context); !r)
            return std::unexpected{r.error()};
        if (auto committed = tx->commit(); !committed) {
            return std::unexpected{
                makeError(committed.error().code, context + ": " + committed.error().message)};
        }
        current = step.version;
    }
    return {};
}

kanariv::utils::Expected<void> migrateQueuePlaybackState(sqlite3* db) {
    if (auto r = ensureColumn(
            db, "queues", "current_entry_id",
            "ALTER TABLE queues ADD COLUMN current_entry_id INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r =
            ensureColumn(db, "queues", "position_ms",
                         "ALTER TABLE queues ADD COLUMN position_ms INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_enabled",
            "ALTER TABLE queues ADD COLUMN shuffle_enabled INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_pending_next_cycle",
            "ALTER TABLE queues ADD COLUMN shuffle_pending_next_cycle INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_cycle_policy",
            "ALTER TABLE queues ADD COLUMN shuffle_cycle_policy INTEGER NOT NULL DEFAULT 0");
        !r)
        return r;
    if (auto r = ensureColumn(
            db, "queues", "shuffle_perm_json",
            "ALTER TABLE queues ADD COLUMN shuffle_perm_json TEXT NOT NULL DEFAULT '[]'");
        !r)
        return r;
    return {};
}

} // namespace kanariv::storage::internal
