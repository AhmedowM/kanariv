#include <sqlite3.h>

#include <storage/storage_access.hpp>
#include <storage/fts.hpp>
#include <storage/statement.hpp>
#include <storage/stmt_helpers.hpp>
#include <expected>
#include <kanariv/storage/storage.hpp>
#include <kanariv/storage/search.hpp>

#include "storage_impl.hpp"
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <mutex>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace kanariv::storage {

// TU-local single FTS5 MATCH query.
static kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
tryFtsQuery(sqlite3* h, std::string_view query, int limit) {
    const char* sql =
        "SELECT t.id, t.fingerprint, t.path, t.size, t.mtime, t.duration, "
        "t.sample_rate, t.channels, t.bitrate, t.title, t.artist, t.album, t.album_artist, "
        "t.genre, t.year, t.track_num, t.disc_num, t.cover_art_path, t.rating, t.play_count, "
        "t.last_played, t.date_added, t.last_scanned, t.dirty, t.library_id, t.source_kind, "
        "t.source_key, t.source_available, t.source_display_name, "
        "t.replay_gain_track, t.replay_gain_album "
        "FROM tracks t JOIN tracks_fts f ON t.id = f.rowid WHERE tracks_fts MATCH ? ORDER BY rank "
        "LIMIT ?";
    SqliteStatement st;
    if (auto e = st.prepare(h, sql); !e) {
        return std::unexpected{e.error()};
    }
    st.bindText(1, query);
    st.bindInt(2, limit > 0 ? limit : 50);
    std::vector<kanariv::types::TrackRow> out;
    while (st.step()) {
        kanariv::types::TrackRow t;
        internal::fillTrackFromStmt(st.get(), t);
        out.push_back(std::move(t));
    }
    return out;
}

namespace internal {

static kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
searchLikeConn(SqliteConnection& conn, std::string_view query, int limit) {
    if (query.empty())
        return std::vector<kanariv::types::TrackRow>{};
    std::string esc = internal::escapeLike(query);
    std::string pat = "%" + esc + "%";
    std::unique_lock lock(conn.mutex());
    sqlite3* h = conn.handle();
    if (!h)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    const std::string likeSql =
        std::string(internal::selectTracksCols) +
        " WHERE title LIKE ? ESCAPE '\\' COLLATE NOCASE OR artist LIKE ? ESCAPE '\\' "
        "COLLATE NOCASE OR album LIKE ? ESCAPE '\\' COLLATE NOCASE OR album_artist LIKE ? ESCAPE "
        "'\\' COLLATE NOCASE OR genre LIKE ? ESCAPE '\\' COLLATE NOCASE OR path LIKE ? ESCAPE '\\' "
        "COLLATE NOCASE LIMIT ?";
    SqliteStatement st;
    if (auto e = st.prepare(h, likeSql); !e)
        return std::unexpected{e.error()};
    st.bindText(1, pat);
    st.bindText(2, pat);
    st.bindText(3, pat);
    st.bindText(4, pat);
    st.bindText(5, pat);
    st.bindText(6, pat);
    st.bindInt(7, limit > 0 ? limit : 50);
    std::vector<kanariv::types::TrackRow> out;
    while (st.step()) {
        kanariv::types::TrackRow t;
        internal::fillTrackFromStmt(st.get(), t);
        out.push_back(std::move(t));
    }
    return out;
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
searchFtsConn(SqliteConnection& conn, std::string_view query, int limit) {
    if (query.empty())
        return std::vector<kanariv::types::TrackRow>{};
    std::string sanitized = internal::sanitizeFtsTerm(query);
    if (!sanitized.empty()) {
        std::string ftsQ = "\"" + sanitized + "\"";
        std::unique_lock lock(conn.mutex());
        sqlite3* h = conn.handle();
        if (!h)
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
        auto r = tryFtsQuery(h, ftsQ, limit);
        if (r && !r->empty())
            return r;
        std::string prefix = "\"" + sanitized + "\"*";
        auto r2 = tryFtsQuery(h, prefix, limit);
        if (r2 && !r2->empty())
            return r2;
    }
    return searchLikeConn(conn, query, limit);
}

} // namespace internal

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
searchFts(Storage& db, std::string_view query, int limit) {
    return db.library().searchTracks(query, limit);
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
searchLike(Storage& db, std::string_view query, int limit) {
    if (query.empty())
        return std::vector<kanariv::types::TrackRow>{};
    std::string esc = internal::escapeLike(query);
    std::string pat = "%" + esc + "%";
    std::unique_lock lock(StorageAccess::mutex(db));
    sqlite3* h = StorageAccess::handle(db);
    if (!h)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    const std::string likeSql =
        std::string(internal::selectTracksCols) +
        " WHERE title LIKE ? ESCAPE '\\' COLLATE NOCASE OR artist LIKE ? ESCAPE '\\' "
        "COLLATE NOCASE OR album LIKE ? ESCAPE '\\' COLLATE NOCASE OR album_artist LIKE ? ESCAPE "
        "'\\' COLLATE NOCASE OR genre LIKE ? ESCAPE '\\' COLLATE NOCASE OR path LIKE ? ESCAPE '\\' "
        "COLLATE NOCASE LIMIT ?";
    SqliteStatement st;
    if (auto e = st.prepare(h, likeSql); !e)
        return std::unexpected{e.error()};
    st.bindText(1, pat);
    st.bindText(2, pat);
    st.bindText(3, pat);
    st.bindText(4, pat);
    st.bindText(5, pat);
    st.bindText(6, pat);
    st.bindInt(7, limit > 0 ? limit : 50);
    std::vector<kanariv::types::TrackRow> out;
    while (st.step()) {
        kanariv::types::TrackRow t;
        internal::fillTrackFromStmt(st.get(), t);
        out.push_back(std::move(t));
    }
    return out;
}

std::string sanitizeFtsTerm(std::string_view term) {
    return internal::sanitizeFtsTerm(term);
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
search(Storage& db, std::string_view query, int limit) {
    return searchFts(db, query, limit);
}

} // namespace kanariv::storage
