#include <sqlite3.h>

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <expected>
#include <filesystem>
#include <format>
#include <kanariv/fwd.hpp>
#include <kanariv/storage/json.hpp>
#include <kanariv/storage/json_state_store.hpp>
#include <kanariv/storage/maintenance.hpp>
#include <kanariv/storage/search.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/utils/time.hpp>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <span>
#include <storage/fts.hpp>
#include <storage/migration.hpp>
#include <storage/queue.hpp>
#include <storage/statement.hpp>
#include <storage/stmt_helpers.hpp>
#include <storage/storage_access.hpp>
#include <storage/transaction.hpp>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#include "storage_impl.hpp"

namespace kanariv::storage {

void SqliteCloser::operator()(sqlite3* db) const noexcept {
    if (db)
        sqlite3_close(db);
}

Storage::Storage()
    : conn_(std::make_shared<SqliteConnection>()), tracks_(std::make_shared<TrackStore>(conn_)),
      playlists_(std::make_shared<PlaylistStore>(conn_)),
      queues_(std::make_shared<QueueStore>(conn_)), library_(std::make_shared<LibraryStore>(conn_)),
      history_(std::make_shared<HistoryStore>(conn_)),
      bookmarks_(std::make_shared<BookmarkStore>(conn_)),
      lyrics_(std::make_shared<LyricsStore>(conn_)),
      eqPresets_(std::make_shared<EqPresetStore>(conn_)) {}

Storage::Storage(const StorageOptions& opts) : Storage() {
    conn_->logger_ = opts.logger;
}

Storage::~Storage() = default;

Storage::Storage(Storage&& o) noexcept = default;

Storage& Storage::operator=(Storage&& o) noexcept = default;

bool Storage::isOpen() const noexcept {
    return conn_ && conn_->handle() != nullptr;
}

kanariv::utils::Logger* Storage::logger() const noexcept {
    return conn_ ? conn_->logger_ : nullptr;
}

const std::filesystem::path& Storage::path() const noexcept {
    static const std::filesystem::path empty;
    return conn_ ? conn_->path_ : empty;
}

kanariv::utils::Expected<SqliteStatement*>
SqliteConnectionBase::getCachedForUse(std::string_view sql) const {
    // Caller must hold dbMutex_; see method docs.
    auto it = stmtCache_.find(sql);
    if (it != stmtCache_.end()) {
        it->second->reset();
        return it->second.get();
    }
    if (stmtCache_.size() >= 64) {
        stmtCache_.clear();
    }
    auto up = std::make_unique<SqliteStatement>();
    if (auto e = up->prepare(db_.get(), sql); !e)
        return std::unexpected(e.error());
    SqliteStatement* raw = up.get();
    stmtCache_.emplace(std::string(sql), std::move(up));
    return raw;
}

kanariv::utils::Expected<std::unique_ptr<Storage>> Storage::open(std::string_view path,
                                                                 const StorageOptions& opts) {
    std::string dbPath = path.empty() ? ":memory:" : std::string(path);
    sqlite3* raw = nullptr;
    int flags = SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE;
    // A configured path must name the file it looks like: only an explicit
    // opt-in may turn `file:...?mode=ro` into connection flags.
    if (opts.allowUri)
        flags |= SQLITE_OPEN_URI;
    int rc = sqlite3_open_v2(dbPath.c_str(), &raw, flags, nullptr);
    if (rc != SQLITE_OK) {
        std::string msg = raw ? sqlite3_errmsg(raw) : "open failed";
        if (raw)
            sqlite3_close(raw);
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Io, msg)};
    }
    if (auto configured = internal::configureConnection(raw); !configured) {
        sqlite3_close(raw);
        return std::unexpected{
            kanariv::utils::makeError(configured.error().code, "database configuration failed: " +
                                                                   configured.error().message)};
    }
    // Versioned schema ladder: each step runs in its own transaction and a
    // failure is returned to the caller instead of being tolerated.
    if (auto migrated = internal::applyMigrations(raw, internal::schemaMigrations()); !migrated) {
        sqlite3_close(raw);
        return std::unexpected{kanariv::utils::makeError(
            migrated.error().code, "database migration failed: " + migrated.error().message)};
    }
    auto db = std::make_unique<Storage>(opts);
    db->conn_->db_.reset(raw);
    // A URI is connection syntax, not a sibling-file location; in-memory
    // databases have no directory to keep the state sidecar in.
    if (dbPath != ":memory:" && !(opts.allowUri && dbPath.starts_with("file:")))
        db->conn_->path_ = std::filesystem::path(dbPath);
    if (db->conn_->logger_)
        db->conn_->logger_->info("database opened path={}", dbPath);
    return db;
}

sqlite3* SqliteConnectionBase::handle() const noexcept {
    return db_.get();
}

std::mutex& SqliteConnectionBase::mutex() const noexcept {
    return dbMutex_;
}

sqlite3* SqliteConnectionBase::handleLocked() const noexcept {
    return db_.get();
}

kanariv::utils::Expected<std::vector<kanariv::types::Library>>
SqliteConnection::libraryListLocked() {
    if (!db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e =
            st.prepare(db_.get(), "SELECT id, path, name, date_added, last_scanned, auto_scan, "
                                  "recursive, extensions FROM libraries ORDER BY id");
        !e)
        return std::unexpected{e.error()};
    std::vector<kanariv::types::Library> out;
    while (st.step()) {
        kanariv::types::Library l;
        l.id = st.columnInt(0);
        l.path = st.columnText(1);
        l.name = st.columnText(2);
        l.date_added = st.columnInt(3);
        l.last_scanned = st.columnInt(4);
        l.auto_scan = st.columnInt(5) != 0;
        l.recursive = st.columnInt(6) != 0;
        l.extensions = st.columnText(7);
        out.push_back(std::move(l));
    }
    return out;
}

kanariv::utils::Expected<void>
SqliteConnection::libraryUpdateLocked(const kanariv::types::Library& l) {
    if (l.id == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    if (!db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(db_.get(), "UPDATE libraries SET path=?, name=?, last_scanned=?, "
                                       "auto_scan=?, recursive=?, extensions=? WHERE id=?");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, l.path);
    if (l.name.empty())
        st.bindNull(2);
    else
        st.bindText(2, l.name);
    st.bindInt(3, l.last_scanned);
    st.bindInt(4, l.auto_scan ? 1 : 0);
    st.bindInt(5, l.recursive ? 1 : 0);
    st.bindText(6, l.extensions);
    st.bindInt(7, l.id);
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(db_.get()))};
    if (sqlite3_changes(db_.get()) == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    return {};
}

LibraryStore::LibraryStore(std::shared_ptr<SqliteConnection> conn) : conn_(std::move(conn)) {}
LibraryStore::~LibraryStore() = default;

bool LibraryStore::isOpen() const noexcept {
    return conn_ && conn_->handle() != nullptr;
}

kanariv::utils::Expected<int64_t> LibraryStore::libraryAdd(std::string_view path,
                                                           std::string_view name) {
    if (path.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(),
                            "INSERT INTO libraries (path, name, date_added) VALUES (?,?,?)");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, path);
    if (name.empty())
        st.bindNull(2);
    else
        st.bindText(2, name);
    st.bindInt(3, kanariv::utils::unixMillis());
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::storage::internal::sqliteError(conn_->db_.get(), rc)};
    return sqlite3_last_insert_rowid(conn_->db_.get());
}

kanariv::utils::Expected<std::vector<kanariv::types::Library>> LibraryStore::listLibraries() {
    std::unique_lock lk{conn_->dbMutex_};
    return conn_->libraryListLocked();
}

kanariv::utils::Expected<void> LibraryStore::updateLibrary(const kanariv::types::Library& l) {
    std::unique_lock lk{conn_->dbMutex_};
    return conn_->libraryUpdateLocked(l);
}

kanariv::utils::Expected<void> LibraryStore::deleteLibrary(int64_t id) {
    if (id == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), "DELETE FROM libraries WHERE id=?"); !e)
        return std::unexpected{e.error()};
    st.bindInt(1, id);
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    if (sqlite3_changes(conn_->db_.get()) == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    return {};
}

kanariv::utils::Expected<kanariv::types::LibraryStats>
LibraryStore::libraryStats(std::optional<int> topTracks, std::optional<int> topAlbums,
                           std::optional<int> topGenres, std::optional<int> topArtists,
                           std::optional<int64_t> sinceMs) {
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    kanariv::types::LibraryStats d{};
    const bool windowed = sinceMs.has_value() && *sinceMs > 0;
    const int64_t cutoffMs = windowed ? *sinceMs : 0;

    // Total tracks, queues, playlists
    auto one = [&](std::string_view sql, auto& out) {
        auto sRes = conn_->getCachedForUse(sql);
        if (!sRes)
            return;
        SqliteStatement& st = *(*sRes);
        if (st.step())
            out = static_cast<std::size_t>(st.columnInt(0));
        st.reset();
    };

    one("SELECT COUNT(*) FROM tracks", d.tracks);
    one("SELECT COUNT(*) FROM queues", d.queues);
    one("SELECT COUNT(*) FROM playlists", d.playlists);

    // Total duration
    if (auto sRes = conn_->getCachedForUse("SELECT COALESCE(SUM(duration),0) FROM tracks"); sRes) {
        SqliteStatement& st = *(*sRes);
        if (st.step())
            d.total_duration_ms = static_cast<int64_t>((st.columnDouble(0) * 1000));
        st.reset();
    }

    // Total play time (windowed over history when sinceMs is set, else all-time tracks sum).
    if (windowed) {
        if (auto sRes = conn_->getCachedForUse(
                "SELECT COALESCE(SUM(CASE WHEN h.position_ms > 0 THEN h.position_ms "
                "ELSE CAST(t.duration * 1000 AS INTEGER) END), 0) "
                "FROM history h JOIN tracks t ON t.id = h.track_id WHERE h.started_at >= ?");
            sRes) {
            SqliteStatement& st = *(*sRes);
            st.bindInt(1, cutoffMs);
            if (st.step())
                d.total_play_time_ms = st.columnInt(0);
            st.reset();
        }
    } else {
        if (auto sRes =
                conn_->getCachedForUse("SELECT COALESCE(SUM(play_count * duration),0) FROM tracks");
            sRes) {
            SqliteStatement& st = *(*sRes);
            if (st.step())
                d.total_play_time_ms = static_cast<int64_t>((st.columnDouble(0) * 1000));
            st.reset();
        }
    }

    // ------------------------------------------------------------------
    // Top-N listening reports
    // ------------------------------------------------------------------

    // Top tracks by play count (play_count DESC).
    if (topTracks) {
        d.top_tracks.emplace();
        if (*topTracks > 0) {
            if (windowed) {
                auto sRes = conn_->getCachedForUse(
                    "SELECT t.id, t.fingerprint, t.path, t.size, t.mtime, t.duration, "
                    "t.sample_rate, t.channels, t.bitrate, t.title, t.artist, t.album, "
                    "t.album_artist, t.genre, t.year, t.track_num, t.disc_num, "
                    "t.cover_art_path, t.rating, COUNT(h.id), MAX(h.started_at), t.date_added, "
                    "t.last_scanned, t.dirty, t.library_id, t.source_kind, t.source_key, "
                    "t.source_available, t.source_display_name, t.replay_gain_track, "
                    "t.replay_gain_album "
                    "FROM history h JOIN tracks t ON t.id = h.track_id "
                    "WHERE h.started_at >= ? "
                    "GROUP BY t.id "
                    "ORDER BY COUNT(h.id) DESC, MAX(h.started_at) DESC LIMIT ?");
                if (sRes) {
                    SqliteStatement& st = *(*sRes);
                    st.bindInt(1, cutoffMs);
                    st.bindInt(2, static_cast<int64_t>(*topTracks));
                    while (st.step()) {
                        kanariv::types::TrackRow t;
                        internal::fillTrackFromStmt(st.get(), t);
                        d.top_tracks->push_back(std::move(t));
                    }
                    st.reset();
                }
            } else {
                std::string sql = std::string(internal::selectTracksCols) +
                                  " WHERE play_count > 0 ORDER BY play_count DESC LIMIT " +
                                  std::to_string(*topTracks);
                auto sRes = conn_->getCachedForUse(sql);
                if (sRes) {
                    SqliteStatement& st = *(*sRes);
                    while (st.step()) {
                        kanariv::types::TrackRow t;
                        internal::fillTrackFromStmt(st.get(), t);
                        d.top_tracks->push_back(std::move(t));
                    }
                    st.reset();
                }
            }
        }
    }

    // Top albums by total plays (GROUP BY album, excluding unplayed albums).
    if (topAlbums && *topAlbums > 0) {
        d.top_albums.emplace();
        auto sRes =
            windowed ? conn_->getCachedForUse(
                           "SELECT t.album, COUNT(DISTINCT t.id), COUNT(h.id) "
                           "FROM history h JOIN tracks t ON t.id = h.track_id "
                           "WHERE h.started_at >= ? AND t.album IS NOT NULL AND t.album != '' "
                           "GROUP BY t.album "
                           "ORDER BY COUNT(h.id) DESC, t.album ASC LIMIT ?")
                     : conn_->getCachedForUse("SELECT album, COUNT(*), COALESCE(SUM(play_count),0) "
                                              "FROM tracks WHERE album IS NOT NULL AND album != '' "
                                              "GROUP BY album "
                                              "HAVING COALESCE(SUM(play_count),0) > 0 "
                                              "ORDER BY SUM(play_count) DESC, album ASC LIMIT ?");
        if (sRes) {
            SqliteStatement& st = *(*sRes);
            if (windowed) {
                st.bindInt(1, cutoffMs);
                st.bindInt(2, static_cast<int64_t>(*topAlbums));
            } else {
                st.bindInt(1, static_cast<int64_t>(*topAlbums));
            }
            while (st.step()) {
                kanariv::types::TopEntity e;
                e.name = st.columnText(0);
                e.track_count = static_cast<std::size_t>(st.columnInt(1));
                e.total_plays = st.columnInt(2);
                d.top_albums->push_back(std::move(e));
            }
            st.reset();
        }
    }

    // Top genres by total plays (GROUP BY genre, excluding unplayed genres).
    if (topGenres && *topGenres > 0) {
        d.top_genres.emplace();
        auto sRes =
            windowed ? conn_->getCachedForUse(
                           "SELECT t.genre, COUNT(DISTINCT t.id), COUNT(h.id) "
                           "FROM history h JOIN tracks t ON t.id = h.track_id "
                           "WHERE h.started_at >= ? AND t.genre IS NOT NULL AND t.genre != '' "
                           "GROUP BY t.genre "
                           "ORDER BY COUNT(h.id) DESC, t.genre ASC LIMIT ?")
                     : conn_->getCachedForUse("SELECT genre, COUNT(*), COALESCE(SUM(play_count),0) "
                                              "FROM tracks WHERE genre IS NOT NULL AND genre != '' "
                                              "GROUP BY genre "
                                              "HAVING COALESCE(SUM(play_count),0) > 0 "
                                              "ORDER BY SUM(play_count) DESC, genre ASC LIMIT ?");
        if (sRes) {
            SqliteStatement& st = *(*sRes);
            if (windowed) {
                st.bindInt(1, cutoffMs);
                st.bindInt(2, static_cast<int64_t>(*topGenres));
            } else {
                st.bindInt(1, static_cast<int64_t>(*topGenres));
            }
            while (st.step()) {
                kanariv::types::TopEntity e;
                e.name = st.columnText(0);
                e.track_count = static_cast<std::size_t>(st.columnInt(1));
                e.total_plays = st.columnInt(2);
                d.top_genres->push_back(std::move(e));
            }
            st.reset();
        }
    }

    // Top artists by total plays.
    // Multi-artist tracks are split so each individual artist is counted
    // separately with the full play_count of the track.
    if (topArtists && *topArtists > 0) {
        d.top_artists.emplace();
        auto sRes = windowed
                        ? conn_->getCachedForUse(
                              "SELECT t.artist, COUNT(h.id) "
                              "FROM history h JOIN tracks t ON t.id = h.track_id "
                              "WHERE h.started_at >= ? AND t.artist IS NOT NULL AND t.artist != '' "
                              "GROUP BY t.id")
                        : conn_->getCachedForUse(
                              "SELECT artist, play_count FROM tracks "
                              "WHERE artist IS NOT NULL AND artist != '' AND play_count > 0");
        if (sRes) {
            SqliteStatement& st = *(*sRes);
            if (windowed)
                st.bindInt(1, cutoffMs);
            // Accumulate per-artist play counts.
            std::map<std::string, std::pair<std::size_t, std::int64_t>> artistStats;
            while (st.step()) {
                std::string artistStr = st.columnText(0);
                if (artistStr.empty())
                    continue;
                std::int64_t playCount = st.columnInt(1);

                // Split multi-artist strings. Delimiters (safest first):
                //   ";"        semicolon (most common tag separator)
                //   ", "       comma+space (avoids breaking names like "The Beatles, The")
                //   " feat. ", " ft. ", " featuring ", " & "   surrounded by spaces
                std::size_t start = 0;
                while (start < artistStr.size()) {
                    // Find the next delimiter position.
                    std::size_t next = artistStr.size();
                    std::size_t delimLen = 0;
                    auto tryFind = [&](std::string_view delim) {
                        std::size_t p = artistStr.find(delim, start);
                        if (p != std::string::npos && p < next) {
                            next = p;
                            delimLen = delim.size();
                        }
                    };
                    tryFind(";");
                    tryFind(", ");
                    tryFind(" feat. ");
                    tryFind(" ft. ");
                    tryFind(" featuring ");
                    tryFind(" & ");

                    std::string part = artistStr.substr(start, next - start);
                    // Trim whitespace.
                    while (!part.empty() && (part.front() == ' ' || part.front() == '\t'))
                        part.erase(0, 1);
                    while (!part.empty() && (part.back() == ' ' || part.back() == '\t'))
                        part.pop_back();
                    if (!part.empty()) {
                        auto& acc = artistStats[part];
                        acc.first += 1;
                        acc.second += playCount;
                    }
                    if (next == artistStr.size())
                        break;
                    start = next + delimLen;
                }
            }
            st.reset();

            // Sort by total_plays DESC, then name ASC.
            std::vector<std::pair<std::string, std::pair<std::size_t, std::int64_t>>> sorted(
                artistStats.begin(), artistStats.end());
            std::sort(sorted.begin(), sorted.end(), [](const auto& a, const auto& b) {
                if (a.second.second != b.second.second)
                    return a.second.second > b.second.second;
                return a.first < b.first;
            });

            std::size_t limit = static_cast<std::size_t>(*topArtists);
            for (std::size_t i = 0; i < sorted.size() && i < limit; ++i) {
                kanariv::types::TopEntity e;
                e.name = sorted[i].first;
                e.track_count = sorted[i].second.first;
                e.total_plays = sorted[i].second.second;
                d.top_artists->push_back(std::move(e));
            }
        }
    }

    return d;
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
LibraryStore::listTracks(std::optional<kanariv::types::TrackQuery> q) {
    std::unique_lock lk{conn_->dbMutex_};
    return conn_->listTracksLocked(std::move(q));
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
LibraryStore::searchTracks(std::string_view query, int limit) {
    return internal::searchFtsConn(*conn_, query, limit);
}

kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
LibraryStore::generateMaintenanceReport(int64_t libraryId) {
    return internal::libraryReportConn(*conn_, libraryId);
}

kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
LibraryStore::libraryApplyMaintenance(int64_t libraryId,
                                      const kanariv::types::LibraryMaintenanceOptions& options) {
    return internal::libraryApplyMaintenanceConn(*conn_, libraryId, options);
}

kanariv::utils::Expected<void>
LibraryStore::exportLibraryJson(const std::filesystem::path& outPath) {
    return internal::exportJsonConn(*conn_, outPath);
}

kanariv::utils::Expected<void>
LibraryStore::importLibraryJson(const std::filesystem::path& inPath) {
    return internal::importJsonConn(*conn_, inPath);
}

// StorageAccess forwarders -- defined here where SqliteConnection is complete.
sqlite3* StorageAccess::handle(Storage& db) noexcept {
    return db.conn_->handle();
}

sqlite3* StorageAccess::handleLocked(Storage& db) noexcept {
    return db.conn_->handleLocked();
}

std::mutex& StorageAccess::mutex(Storage& db) noexcept {
    return db.conn_->mutex();
}

kanariv::utils::Expected<kanariv::types::TrackRow>
StorageAccess::findByPathLocked(Storage& db, std::string_view path) {
    return db.conn_->findByPathLocked(path);
}

kanariv::utils::Expected<kanariv::types::TrackRow>
StorageAccess::findByFingerprintLocked(Storage& db, const std::array<uint8_t, 32>& fp) {
    return db.conn_->findByFingerprintLocked(fp);
}

kanariv::utils::Expected<int64_t>
StorageAccess::insertTrackLocked(Storage& db, const kanariv::types::TrackRow& t) {
    return db.conn_->insertTrackLocked(t);
}

kanariv::utils::Expected<void> StorageAccess::updateTrackLocked(Storage& db,
                                                                const kanariv::types::TrackRow& t) {
    return db.conn_->updateTrackLocked(t);
}

kanariv::utils::Expected<void> StorageAccess::setReplayGainLocked(Storage& db, int64_t id,
                                                                  double trackGainDb,
                                                                  double albumGainDb) {
    return db.conn_->setReplayGainLocked(id, trackGainDb, albumGainDb);
}

kanariv::utils::Expected<void> StorageAccess::deleteTrackLocked(Storage& db, int64_t id) {
    return db.conn_->deleteTrackLocked(id);
}

kanariv::utils::Expected<void>
StorageAccess::libraryUpdateLocked(Storage& db, const kanariv::types::Library& l) {
    return db.conn_->libraryUpdateLocked(l);
}

kanariv::utils::Expected<void>
StorageAccess::withTransactionLocked(Storage& db, const std::function<void()>& fn) {
    if (!db.conn_ || !db.conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    auto txRes = DbTransaction::begin(db.conn_->db_.get());
    if (!txRes)
        return std::unexpected{txRes.error()};
    fn();
    return txRes->commit();
}

contracts::Storage Storage::contracts() const {
    return contracts::Storage{
        .queues = queues_,
        .state = std::make_shared<JsonPlaybackStateStore>(
            path().empty() ? std::filesystem::path{}
                           : std::filesystem::path(path().string() + ".state.json"),
            logger()),
        .database = nullptr,
    };
}

contracts::Storage makeStorage(std::shared_ptr<Storage> db) {
    if (!db)
        return {};
    auto c = db->contracts();
    c.database = std::move(db);
    return c;
}

kanariv::utils::Expected<void> Storage::setTrackResumePosition(int64_t trackId,
                                                               int64_t positionMs) {
    if (!isOpen() || !conn_ || !conn_->db_)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3* db = conn_->db_.get();
    sqlite3_stmt* stmt = nullptr;
    const char* sql = "UPDATE tracks SET resume_position_ms = ? WHERE id = ?;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    sqlite3_bind_int64(stmt, 1, std::max<int64_t>(0, positionMs));
    sqlite3_bind_int64(stmt, 2, trackId);
    const int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, rc)};
    return {};
}

kanariv::utils::Expected<int64_t> Storage::getTrackResumePosition(int64_t trackId) {
    if (!isOpen() || !conn_ || !conn_->db_)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3* db = conn_->db_.get();
    sqlite3_stmt* stmt = nullptr;
    const char* sql = "SELECT resume_position_ms FROM tracks WHERE id = ?;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    sqlite3_bind_int64(stmt, 1, trackId);
    int64_t pos = 0;
    const int rc = sqlite3_step(stmt);
    if (rc == SQLITE_ROW)
        pos = sqlite3_column_int64(stmt, 0);
    sqlite3_finalize(stmt);
    if (rc != SQLITE_ROW && rc != SQLITE_DONE)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, rc)};
    return pos;
}

kanariv::utils::Expected<void>
Storage::setFolderPrefs(const kanariv::types::FolderPrefs& prefs) {
    if (!isOpen() || !conn_ || !conn_->db_)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3* db = conn_->db_.get();
    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "INSERT INTO folder_prefs (path, remember_position, excluded) VALUES (?, ?, ?) "
        "ON CONFLICT(path) DO UPDATE SET "
        "remember_position = excluded.remember_position, excluded = excluded.excluded;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    sqlite3_bind_text(stmt, 1, prefs.path.c_str(), static_cast<int>(prefs.path.size()),
                      SQLITE_TRANSIENT);
    sqlite3_bind_int(stmt, 2, prefs.remember_position ? 1 : 0);
    sqlite3_bind_int(stmt, 3, prefs.excluded ? 1 : 0);
    const int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, rc)};
    return {};
}

kanariv::utils::Expected<std::vector<kanariv::types::FolderPrefs>> Storage::listFolderPrefs() {
    if (!isOpen() || !conn_ || !conn_->db_)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3* db = conn_->db_.get();
    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "SELECT path, remember_position, excluded FROM folder_prefs ORDER BY path ASC;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    std::vector<kanariv::types::FolderPrefs> out;
    while (sqlite3_step(stmt) == SQLITE_ROW) {
        kanariv::types::FolderPrefs p;
        const auto* txt = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 0));
        p.path = txt ? txt : "";
        p.remember_position = sqlite3_column_int(stmt, 1) != 0;
        p.excluded = sqlite3_column_int(stmt, 2) != 0;
        out.push_back(std::move(p));
    }
    sqlite3_finalize(stmt);
    return out;
}

kanariv::utils::Expected<std::vector<kanariv::types::DuplicateGroup>> Storage::findDuplicates() {
    if (!isOpen() || !conn_ || !conn_->db_)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3* db = conn_->db_.get();
    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "SELECT id, path, title, artist, album, duration, size "
        "FROM tracks "
        "WHERE length(trim(title)) > 0 AND length(trim(artist)) > 0 "
        "ORDER BY lower(trim(title)), lower(trim(artist)), duration;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};

    auto toLowerTrim = [](const unsigned char* s) {
        std::string r = s ? reinterpret_cast<const char*>(s) : "";
        while (!r.empty() && std::isspace(static_cast<unsigned char>(r.front())))
            r.erase(r.begin());
        while (!r.empty() && std::isspace(static_cast<unsigned char>(r.back())))
            r.pop_back();
        for (char& c : r)
            c = static_cast<char>(std::tolower(static_cast<unsigned char>(c)));
        return r;
    };

    std::vector<kanariv::types::TrackRow> all;
    while (sqlite3_step(stmt) == SQLITE_ROW) {
        kanariv::types::TrackRow row;
        row.id = sqlite3_column_int64(stmt, 0);
        const auto* p = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 1));
        const auto* t = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 2));
        const auto* a = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 3));
        const auto* al = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 4));
        row.path = p ? p : "";
        row.title = t ? t : "";
        row.artist = a ? a : "";
        row.album = al ? al : "";
        row.duration = sqlite3_column_double(stmt, 5);
        row.size = sqlite3_column_int64(stmt, 6);
        all.push_back(std::move(row));
    }
    sqlite3_finalize(stmt);

    std::vector<kanariv::types::DuplicateGroup> groups;
    std::size_t i = 0;
    while (i < all.size()) {
        const std::string key =
            toLowerTrim(reinterpret_cast<const unsigned char*>(all[i].title.c_str())) + " — " +
            toLowerTrim(reinterpret_cast<const unsigned char*>(all[i].artist.c_str()));
        const double baseDur = all[i].duration;
        kanariv::types::DuplicateGroup grp;
        grp.key = key;
        grp.tracks.push_back(all[i]);
        std::size_t j = i + 1;
        while (j < all.size()) {
            const std::string k2 =
                toLowerTrim(reinterpret_cast<const unsigned char*>(all[j].title.c_str())) + " — " +
                toLowerTrim(reinterpret_cast<const unsigned char*>(all[j].artist.c_str()));
            if (k2 != key || std::abs(all[j].duration - baseDur) > 2.0)
                break;
            grp.tracks.push_back(all[j]);
            ++j;
        }
        if (grp.tracks.size() >= 2)
            groups.push_back(std::move(grp));
        i = j;
    }
    return groups;
}

kanariv::utils::Expected<kanariv::types::ListeningRecap>
Storage::listeningRecap(int64_t fromMs, int64_t toMs, int topN) {
    std::lock_guard<std::mutex> lk(conn_->dbMutex_);
    auto* db = conn_->db_.get();
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};

    const int limit = std::clamp(topN, 1, 50);
    kanariv::types::ListeningRecap recap{};
    recap.from_ms = fromMs;
    recap.to_ms = toMs;

    constexpr int64_t kDayMs = 86400000LL;
    std::map<int64_t, kanariv::types::DailyListeningBucket> dayMap;
    std::array<int32_t, 24> hourCounts{};
    std::unordered_map<int64_t, int32_t> trackPlays;
    std::unordered_map<int64_t, kanariv::types::TrackRow> trackMeta;
    std::unordered_map<std::string, int64_t> artistCounts;
    std::unordered_map<std::string, int64_t> albumCounts;
    std::unordered_map<std::string, int64_t> genreCounts;

    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "SELECT h.track_id, h.started_at, h.position_ms, "
        "       t.path, t.title, t.artist, t.album, t.genre, t.duration "
        "FROM history h "
        "JOIN tracks t ON t.id = h.track_id "
        "WHERE (?1 <= 0 OR h.started_at >= ?1) "
        "  AND (?2 <= 0 OR h.started_at <= ?2) "
        "ORDER BY h.started_at ASC;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};

    sqlite3_bind_int64(stmt, 1, fromMs);
    sqlite3_bind_int64(stmt, 2, toMs);

    while (sqlite3_step(stmt) == SQLITE_ROW) {
        const int64_t tid = sqlite3_column_int64(stmt, 0);
        const int64_t startedAt = sqlite3_column_int64(stmt, 1);
        const int64_t posMs = sqlite3_column_int64(stmt, 2);
        const auto* pathC = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 3));
        const auto* titleC = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 4));
        const auto* artistC = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 5));
        const auto* albumC = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 6));
        const auto* genreC = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 7));
        const double durSec = sqlite3_column_double(stmt, 8);

        const int64_t listenMs =
            posMs > 0 ? posMs : static_cast<int64_t>(std::max(0.0, durSec) * 1000.0);
        recap.total_listen_ms += listenMs;
        recap.total_plays += 1;

        if (startedAt > 0) {
            const int64_t dayEpoch = (startedAt / kDayMs) * kDayMs;
            auto& bucket = dayMap[dayEpoch];
            bucket.day_epoch_ms = dayEpoch;
            bucket.listen_ms += listenMs;
            bucket.play_count += 1;
            const std::size_t hour =
                static_cast<std::size_t>((startedAt / 3600000LL) % 24LL);
            hourCounts[hour] += 1;
        }

        trackPlays[tid] += 1;
        if (!trackMeta.contains(tid)) {
            kanariv::types::TrackRow tr{};
            tr.id = tid;
            tr.path = pathC ? pathC : "";
            tr.title = titleC ? titleC : "";
            tr.artist = artistC ? artistC : "";
            tr.album = albumC ? albumC : "";
            tr.genre = genreC ? genreC : "";
            tr.duration = durSec;
            trackMeta.emplace(tid, std::move(tr));
        }

        if (artistC && artistC[0] != '\0')
            artistCounts[artistC] += 1;
        if (albumC && albumC[0] != '\0')
            albumCounts[albumC] += 1;
        if (genreC && genreC[0] != '\0')
            genreCounts[genreC] += 1;
    }
    sqlite3_finalize(stmt);

    recap.unique_tracks = static_cast<int32_t>(trackPlays.size());
    recap.unique_artists = static_cast<int32_t>(artistCounts.size());

    int32_t bestHour = 0;
    int32_t bestHourCount = -1;
    for (int32_t h = 0; h < 24; ++h) {
        if (hourCounts[static_cast<std::size_t>(h)] > bestHourCount) {
            bestHourCount = hourCounts[static_cast<std::size_t>(h)];
            bestHour = h;
        }
    }
    recap.peak_hour = bestHour;

    recap.daily.reserve(dayMap.size());
    int32_t runStreak = 0;
    int32_t longestStreak = 0;
    int64_t prevDay = -1;
    for (const auto& [dayEpoch, bucket] : dayMap) {
        recap.daily.push_back(bucket);
        if (prevDay >= 0 && dayEpoch == prevDay + kDayMs) {
            runStreak += 1;
        } else {
            runStreak = 1;
        }
        if (runStreak > longestStreak)
            longestStreak = runStreak;
        prevDay = dayEpoch;
    }
    recap.longest_streak_days = longestStreak;
    recap.current_streak_days = dayMap.empty() ? 0 : runStreak;

    auto topEntities = [limit](const std::unordered_map<std::string, int64_t>& counts) {
        std::vector<kanariv::types::TopEntity> out;
        out.reserve(counts.size());
        for (const auto& [name, plays] : counts) {
            out.push_back(kanariv::types::TopEntity{.name = name, .total_plays = plays});
        }
        std::sort(out.begin(), out.end(), [](const auto& a, const auto& b) {
            return a.total_plays != b.total_plays ? a.total_plays > b.total_plays : a.name < b.name;
        });
        if (static_cast<int>(out.size()) > limit)
            out.resize(static_cast<std::size_t>(limit));
        return out;
    };

    recap.top_artists = topEntities(artistCounts);
    recap.top_albums = topEntities(albumCounts);
    recap.top_genres = topEntities(genreCounts);

    std::vector<std::pair<int64_t, int32_t>> sortedTracks(trackPlays.begin(), trackPlays.end());
    std::sort(sortedTracks.begin(), sortedTracks.end(), [](const auto& a, const auto& b) {
        return a.second != b.second ? a.second > b.second : a.first < b.first;
    });
    if (static_cast<int>(sortedTracks.size()) > limit)
        sortedTracks.resize(static_cast<std::size_t>(limit));
    recap.top_tracks.reserve(sortedTracks.size());
    for (const auto& [tid, plays] : sortedTracks) {
        auto tr = trackMeta[tid];
        tr.play_count = plays;
        recap.top_tracks.push_back(std::move(tr));
    }

    return recap;
}

kanariv::utils::Expected<kanariv::types::FolderTree>
Storage::listFolderTree(std::string_view parentPath) {
    std::lock_guard<std::mutex> lk(conn_->dbMutex_);
    auto* db = conn_->db_.get();
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};

    auto normPath = [](std::string_view raw) {
        std::string s(raw);
        for (char& c : s)
            if (c == '\\')
                c = '/';
        while (s.size() > 1 && s.back() == '/')
            s.pop_back();
        return s;
    };

    const std::string parent = normPath(parentPath);

    // Load folder_prefs for quick lookup.
    std::unordered_map<std::string, kanariv::types::FolderPrefs> prefsMap;
    {
        sqlite3_stmt* ps = nullptr;
        if (sqlite3_prepare_v2(db, "SELECT path, remember_position, excluded FROM folder_prefs;",
                               -1, &ps, nullptr) == SQLITE_OK) {
            while (sqlite3_step(ps) == SQLITE_ROW) {
                const auto* p = reinterpret_cast<const char*>(sqlite3_column_text(ps, 0));
                if (!p)
                    continue;
                kanariv::types::FolderPrefs fp;
                fp.path = normPath(p);
                fp.remember_position = sqlite3_column_int(ps, 1) != 0;
                fp.excluded = sqlite3_column_int(ps, 2) != 0;
                prefsMap[fp.path] = std::move(fp);
            }
            sqlite3_finalize(ps);
        }
    }

    kanariv::types::FolderTree tree{};
    tree.parent_path = parent;

    std::map<std::string, kanariv::types::FolderEntry> childFolders;
    std::map<std::string, std::unordered_map<std::string, bool>> childSubfolders;

    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "SELECT id, path, title, artist, album, album_artist, genre, duration, track_num, "
        "       disc_num, year, play_count, rating, size, resume_position_ms "
        "FROM tracks ORDER BY path ASC;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};

    while (sqlite3_step(stmt) == SQLITE_ROW) {
        const auto* rawPathC = reinterpret_cast<const char*>(sqlite3_column_text(stmt, 1));
        if (!rawPathC || rawPathC[0] == '\0')
            continue;
        const std::string full = normPath(rawPathC);
        const std::size_t slash = full.rfind('/');
        const std::string dir = (slash == std::string::npos) ? "" : full.substr(0, slash);

        if (parent.empty()) {
            // Root view: show top-level parent directories containing tracks.
            if (!dir.empty()) {
                auto& entry = childFolders[dir];
                if (entry.path.empty()) {
                    entry.path = dir;
                    const std::size_t ls = dir.rfind('/');
                    entry.name = (ls == std::string::npos) ? dir : dir.substr(ls + 1);
                    if (auto it = prefsMap.find(dir); it != prefsMap.end()) {
                        entry.excluded = it->second.excluded;
                        entry.remember_position = it->second.remember_position;
                    }
                }
                entry.track_count += 1;
            }
            continue;
        }

        if (dir == parent) {
            kanariv::types::TrackRow tr{};
            tr.id = sqlite3_column_int64(stmt, 0);
            tr.path = rawPathC;
            const auto colStr = [&](int idx) -> std::string {
                const auto* c = reinterpret_cast<const char*>(sqlite3_column_text(stmt, idx));
                return c ? c : "";
            };
            tr.title = colStr(2);
            tr.artist = colStr(3);
            tr.album = colStr(4);
            tr.album_artist = colStr(5);
            tr.genre = colStr(6);
            tr.duration = sqlite3_column_double(stmt, 7);
            tr.track_num = sqlite3_column_int(stmt, 8);
            tr.disc_num = sqlite3_column_int(stmt, 9);
            tr.year = sqlite3_column_int(stmt, 10);
            tr.play_count = sqlite3_column_int64(stmt, 11);
            tr.rating = sqlite3_column_int(stmt, 12);
            tr.size = sqlite3_column_int64(stmt, 13);
            tr.resume_position_ms = sqlite3_column_int64(stmt, 14);
            tree.tracks.push_back(std::move(tr));
        } else if (dir.size() > parent.size() + 1 && dir.starts_with(parent) &&
                   dir[parent.size()] == '/') {
            const std::size_t nextSlash = dir.find('/', parent.size() + 1);
            const std::string immediate =
                (nextSlash == std::string::npos) ? dir : dir.substr(0, nextSlash);
            auto& entry = childFolders[immediate];
            if (entry.path.empty()) {
                entry.path = immediate;
                entry.name = immediate.substr(parent.size() + 1);
                if (auto it = prefsMap.find(immediate); it != prefsMap.end()) {
                    entry.excluded = it->second.excluded;
                    entry.remember_position = it->second.remember_position;
                }
            }
            entry.track_count += 1;
            if (nextSlash != std::string::npos) {
                childSubfolders[immediate][dir] = true;
            }
        }
    }
    sqlite3_finalize(stmt);

    tree.folders.reserve(childFolders.size());
    for (auto& [k, entry] : childFolders) {
        if (auto it = childSubfolders.find(k); it != childSubfolders.end())
            entry.subfolder_count = static_cast<int32_t>(it->second.size());
        tree.folders.push_back(std::move(entry));
    }
    return tree;
}

kanariv::utils::Expected<std::vector<kanariv::types::DeviceAudioProfile>>
Storage::listDeviceProfiles() {
    std::lock_guard<std::mutex> lk(conn_->dbMutex_);
    auto* db = conn_->db_.get();
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "SELECT device_key, display_name, eq_preset, preamp_db, crossfeed_preset, volume, auto_apply "
        "FROM device_profiles ORDER BY display_name ASC, device_key ASC;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    std::vector<kanariv::types::DeviceAudioProfile> out;
    while (sqlite3_step(stmt) == SQLITE_ROW) {
        kanariv::types::DeviceAudioProfile p{};
        const auto colStr = [&](int idx) -> std::string {
            const auto* c = reinterpret_cast<const char*>(sqlite3_column_text(stmt, idx));
            return c ? c : "";
        };
        p.device_key = colStr(0);
        p.display_name = colStr(1);
        p.eq_preset = colStr(2);
        p.preamp_db = sqlite3_column_double(stmt, 3);
        p.crossfeed_preset = sqlite3_column_int(stmt, 4);
        p.volume = static_cast<float>(sqlite3_column_double(stmt, 5));
        p.auto_apply = sqlite3_column_int(stmt, 6) != 0;
        out.push_back(std::move(p));
    }
    sqlite3_finalize(stmt);
    return out;
}

kanariv::utils::Expected<void>
Storage::saveDeviceProfile(const kanariv::types::DeviceAudioProfile& profile) {
    if (profile.device_key.empty())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "device_key empty")};
    std::lock_guard<std::mutex> lk(conn_->dbMutex_);
    auto* db = conn_->db_.get();
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3_stmt* stmt = nullptr;
    const char* sql =
        "INSERT INTO device_profiles (device_key, display_name, eq_preset, preamp_db, "
        "crossfeed_preset, volume, auto_apply) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7) "
        "ON CONFLICT(device_key) DO UPDATE SET "
        "display_name=excluded.display_name, eq_preset=excluded.eq_preset, "
        "preamp_db=excluded.preamp_db, crossfeed_preset=excluded.crossfeed_preset, "
        "volume=excluded.volume, auto_apply=excluded.auto_apply;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    sqlite3_bind_text(stmt, 1, profile.device_key.c_str(), -1, SQLITE_TRANSIENT);
    sqlite3_bind_text(stmt, 2, profile.display_name.c_str(), -1, SQLITE_TRANSIENT);
    sqlite3_bind_text(stmt, 3, profile.eq_preset.c_str(), -1, SQLITE_TRANSIENT);
    sqlite3_bind_double(stmt, 4, profile.preamp_db);
    sqlite3_bind_int(stmt, 5, profile.crossfeed_preset);
    sqlite3_bind_double(stmt, 6, static_cast<double>(profile.volume));
    sqlite3_bind_int(stmt, 7, profile.auto_apply ? 1 : 0);
    const int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, rc)};
    return {};
}

kanariv::utils::Expected<void> Storage::deleteDeviceProfile(std::string_view deviceKey) {
    std::lock_guard<std::mutex> lk(conn_->dbMutex_);
    auto* db = conn_->db_.get();
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "storage not open")};
    sqlite3_stmt* stmt = nullptr;
    const char* sql = "DELETE FROM device_profiles WHERE device_key = ?1;";
    if (sqlite3_prepare_v2(db, sql, -1, &stmt, nullptr) != SQLITE_OK)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, sqlite3_errcode(db))};
    sqlite3_bind_text(stmt, 1, deviceKey.data(), static_cast<int>(deviceKey.size()), SQLITE_TRANSIENT);
    const int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::storage::internal::sqliteError(db, rc)};
    return {};
}
} // namespace kanariv::storage
