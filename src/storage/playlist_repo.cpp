/**
 * @file playlist_repo.cpp
 * @brief Playlist CRUD and membership ordering.
 * @ingroup kanariv_storage
 */

#include <sqlite3.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/storage/smart.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/utils/time.hpp>
#include <optional>
#include <span>
#include <storage/statement.hpp>
#include <storage/stmt_helpers.hpp>
#include <storage/transaction.hpp>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "storage_impl.hpp"

namespace kanariv::storage {

PlaylistStore::PlaylistStore(std::shared_ptr<SqliteConnection> conn) : conn_(std::move(conn)) {}
PlaylistStore::~PlaylistStore() = default;

bool PlaylistStore::isOpen() const noexcept {
    return conn_ && conn_->handle() != nullptr;
}

kanariv::utils::Expected<int64_t> PlaylistStore::createPlaylist(std::string_view name, int type,
                                                                std::string_view smart_query) {
    if (name.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), "INSERT INTO playlists "
                                              "(name, type, smart_query, created, modified) "
                                              "VALUES (?,?,?,?,?)");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, name);
    st.bindInt(2, type);
    if (smart_query.empty())
        st.bindNull(3);
    else
        st.bindText(3, smart_query);
    const auto now = kanariv::utils::unixMillis();
    st.bindInt(4, now);
    st.bindInt(5, now);
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    return sqlite3_last_insert_rowid(conn_->db_.get());
}

kanariv::utils::Expected<kanariv::types::Playlist> PlaylistStore::getPlaylist(int64_t id) {
    if (id == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e =
            st.prepare(conn_->db_.get(), "SELECT id, name, type, smart_query, created, modified, "
                                         "library_id FROM playlists WHERE id=?");
        !e)
        return std::unexpected{e.error()};
    st.bindInt(1, id);
    if (!st.step())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    kanariv::types::Playlist p;
    p.id = st.columnInt(0);
    p.name = st.columnText(1);
    p.type = static_cast<int>(st.columnInt(2));
    p.smart_query = st.columnText(3);
    p.created = st.columnInt(4);
    p.modified = st.columnInt(5);
    p.library_id = st.columnInt(6);
    return p;
}

kanariv::utils::Expected<void> PlaylistStore::deletePlaylist(int64_t id) {
    if (id == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), "DELETE FROM playlists WHERE id=?"); !e)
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

kanariv::utils::Expected<void> PlaylistStore::renamePlaylist(int64_t id, std::string_view newName) {
    if (id == 0 || newName.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), "UPDATE playlists SET name=?, modified=? WHERE id=?");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, newName);
    st.bindInt(2, kanariv::utils::unixMillis());
    st.bindInt(3, id);
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    if (sqlite3_changes(conn_->db_.get()) == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    return {};
}

kanariv::utils::Expected<int64_t>
PlaylistStore::createPlaylistFromTracks(std::string_view name, std::span<const int64_t> trackIds) {
    if (name.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    auto txRes = kanariv::storage::DbTransaction::begin(conn_->db_.get());
    if (!txRes)
        return std::unexpected{txRes.error()};
    auto tx = std::move(*txRes);
    auto pidRes = conn_->createPlaylistLocked(name);
    if (!pidRes)
        return std::unexpected{pidRes.error()};
    int64_t pid = *pidRes;
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), "INSERT INTO playlist_items "
                                              "(playlist_id, track_id, position, added) "
                                              "VALUES (?,?,?,?)");
        !e) {
        return std::unexpected{e.error()};
    }
    const int64_t now = kanariv::utils::unixMillis();
    int64_t pos = 0;
    for (int64_t tid : trackIds) {
        if (tid == 0)
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
        st.reset();
        st.bindInt(1, pid);
        st.bindInt(2, tid);
        st.bindInt(3, pos++);
        st.bindInt(4, now);
        if (st.stepDone() != SQLITE_DONE) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                             sqlite3_errmsg(conn_->db_.get()))};
        }
    }
    if (auto c = tx.commit(); !c)
        return std::unexpected{c.error()};
    return pid;
}

kanariv::utils::Expected<int64_t>
SqliteConnection::createPlaylistLocked(std::string_view name, int type,
                                       std::string_view smart_query) {
    if (name.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    if (!db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(db_.get(), "INSERT INTO playlists "
                                       "(name, type, smart_query, created, modified) "
                                       "VALUES (?,?,?,?,?)");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, name);
    st.bindInt(2, type);
    if (smart_query.empty())
        st.bindNull(3);
    else
        st.bindText(3, smart_query);
    const auto now = kanariv::utils::unixMillis();
    st.bindInt(4, now);
    st.bindInt(5, now);
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(db_.get()))};
    return sqlite3_last_insert_rowid(db_.get());
}

namespace {

kanariv::utils::Expected<void> touchPlaylistModifiedLocked(sqlite3* db, int64_t pid) {
    SqliteStatement st;
    if (auto e = st.prepare(db, "UPDATE playlists SET modified=? WHERE id=?"); !e)
        return std::unexpected{e.error()};
    st.bindInt(1, kanariv::utils::unixMillis());
    st.bindInt(2, pid);
    if (st.stepDone() != SQLITE_DONE)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, sqlite3_errmsg(db))};
    return {};
}

kanariv::utils::Expected<void> requireManualPlaylistLocked(sqlite3* db, int64_t pid) {
    SqliteStatement st;
    if (auto e = st.prepare(db, "SELECT type FROM playlists WHERE id=?"); !e)
        return std::unexpected{e.error()};
    st.bindInt(1, pid);
    if (!st.step())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "playlist not found")};
    if (st.columnInt(0) != 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "cannot modify a smart playlist")};
    return {};
}

} // namespace

kanariv::utils::Expected<void> SqliteConnection::playlistAddTrackLocked(int64_t pid, int64_t tid,
                                                                        int64_t pos) {
    if (pid == 0 || tid == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    if (!db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    if (auto manual = requireManualPlaylistLocked(db_.get(), pid); !manual)
        return manual;
    if (pos < 0) {
        SqliteStatement ms;
        auto e =
            ms.prepare(db_.get(), "SELECT COALESCE(MAX(position), -1)+1 FROM playlist_items WHERE "
                                  "playlist_id=?");
        if (!e)
            return std::unexpected{e.error()};
        ms.bindInt(1, pid);
        if (ms.step())
            pos = ms.columnInt(0);
        if (pos < 0)
            pos = 0;
    } else {
        SqliteStatement ss;
        auto e = ss.prepare(db_.get(), "UPDATE playlist_items SET position=position+1 WHERE "
                                       "playlist_id=? AND position>=?");
        if (!e)
            return std::unexpected{e.error()};
        ss.bindInt(1, pid);
        ss.bindInt(2, pos);
        if (ss.stepDone() != SQLITE_DONE)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                             sqlite3_errmsg(db_.get()))};
    }
    SqliteStatement st;
    if (auto e = st.prepare(db_.get(), "INSERT INTO playlist_items "
                                       "(playlist_id, track_id, position, added) "
                                       "VALUES (?,?,?,?)");
        !e)
        return std::unexpected{e.error()};
    st.bindInt(1, pid);
    st.bindInt(2, tid);
    st.bindInt(3, pos);
    st.bindInt(4, kanariv::utils::unixMillis());
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(db_.get()))};
    return touchPlaylistModifiedLocked(db_.get(), pid);
}

kanariv::utils::Expected<std::vector<kanariv::types::Playlist>> PlaylistStore::listPlaylists() {
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e =
            st.prepare(conn_->db_.get(), "SELECT id, name, type, smart_query, created, modified, "
                                         "library_id FROM playlists ORDER BY id");
        !e)
        return std::unexpected{e.error()};
    std::vector<kanariv::types::Playlist> out;
    while (st.step()) {
        kanariv::types::Playlist p;
        p.id = st.columnInt(0);
        p.name = st.columnText(1);
        p.type = static_cast<int>(st.columnInt(2));
        p.smart_query = st.columnText(3);
        p.created = st.columnInt(4);
        p.modified = st.columnInt(5);
        p.library_id = st.columnInt(6);
        out.push_back(std::move(p));
    }
    return out;
}

kanariv::utils::Expected<void> PlaylistStore::playlistAddTrack(int64_t pid, int64_t tid,
                                                               int64_t pos) {
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    auto tx = DbTransaction::begin(conn_->db_.get());
    if (!tx)
        return std::unexpected{tx.error()};
    auto r = conn_->playlistAddTrackLocked(pid, tid, pos);
    if (!r)
        return r;
    return tx->commit();
}

kanariv::utils::Expected<void> PlaylistStore::removeTrackFromPlaylist(int64_t pid, int64_t tid) {
    if (pid == 0 || tid == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    auto tx = DbTransaction::begin(conn_->db_.get());
    if (!tx)
        return std::unexpected{tx.error()};
    if (auto manual = requireManualPlaylistLocked(conn_->db_.get(), pid); !manual)
        return manual;
    SqliteStatement sel;
    if (auto e =
            sel.prepare(conn_->db_.get(),
                        "SELECT position FROM playlist_items WHERE playlist_id=? AND track_id=?");
        !e)
        return std::unexpected{e.error()};
    sel.bindInt(1, pid);
    sel.bindInt(2, tid);
    if (!sel.step())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    const int64_t removedPos = sel.columnInt(0);
    sel.reset();

    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(),
                            "DELETE FROM playlist_items WHERE playlist_id=? AND track_id=?");
        !e)
        return std::unexpected{e.error()};
    st.bindInt(1, pid);
    st.bindInt(2, tid);
    int rc = st.stepDone();
    if (rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    if (sqlite3_changes(conn_->db_.get()) == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};

    SqliteStatement shift;
    if (auto e =
            shift.prepare(conn_->db_.get(), "UPDATE playlist_items SET position=position-1 WHERE "
                                            "playlist_id=? AND position>?");
        !e)
        return std::unexpected{e.error()};
    shift.bindInt(1, pid);
    shift.bindInt(2, removedPos);
    if (shift.stepDone() != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    if (auto touched = touchPlaylistModifiedLocked(conn_->db_.get(), pid); !touched)
        return touched;
    return tx->commit();
}

kanariv::utils::Expected<void> PlaylistStore::reorderPlaylistTrack(int64_t pid, int64_t from,
                                                                   int64_t to) {
    if (pid == 0 || from < 0 || to < 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    if (auto manual = requireManualPlaylistLocked(conn_->db_.get(), pid); !manual)
        return manual;
    SqliteStatement cnt;
    if (auto e = cnt.prepare(conn_->db_.get(),
                             "SELECT COUNT(*) FROM playlist_items WHERE playlist_id=?");
        !e)
        return std::unexpected{e.error()};
    cnt.bindInt(1, pid);
    if (!cnt.step())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    const int64_t total = cnt.columnInt(0);
    if (from >= total || to >= total)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    if (from == to)
        return {};
    auto tx = DbTransaction::begin(conn_->db_.get());
    if (!tx)
        return std::unexpected{tx.error()};
    SqliteStatement sel;
    if (auto e =
            sel.prepare(conn_->db_.get(),
                        "SELECT track_id FROM playlist_items WHERE playlist_id=? AND position=?");
        !e)
        return std::unexpected{e.error()};
    sel.bindInt(1, pid);
    sel.bindInt(2, from);
    if (!sel.step())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound)};
    int64_t track_id = sel.columnInt(0);
    const bool forward = from < to;
    SqliteStatement shift;
    if (auto e = shift.prepare(conn_->db_.get(),
                               forward ? "UPDATE playlist_items SET position=position-1 WHERE "
                                         "playlist_id=? AND position>? AND position<=?"
                                       : "UPDATE playlist_items SET position=position+1 WHERE "
                                         "playlist_id=? AND position>=? AND position<?");
        !e)
        return std::unexpected{e.error()};
    shift.bindInt(1, pid);
    shift.bindInt(2, forward ? from : to);
    shift.bindInt(3, forward ? to : from);
    if (int rc = shift.stepDone(); rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    SqliteStatement us;
    if (auto e =
            us.prepare(conn_->db_.get(),
                       "UPDATE playlist_items SET position=? WHERE playlist_id=? AND track_id=?");
        !e)
        return std::unexpected{e.error()};
    us.bindInt(1, to);
    us.bindInt(2, pid);
    us.bindInt(3, track_id);
    if (int rc = us.stepDone(); rc != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    if (auto touched = touchPlaylistModifiedLocked(conn_->db_.get(), pid); !touched)
        return touched;
    auto committed = tx->commit();
    if (!committed)
        return std::unexpected{committed.error()};
    return {};
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
PlaylistStore::listPlaylistTracks(int64_t pid) {
    if (pid == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    // Resolve the playlist row first (acquires its own shared lock). Manual
    // playlists fall through to the playlist_items join below; smart
    // playlists (non-zero type with a smart_query) are evaluated against the
    // library via listTracks().
    auto pl = getPlaylist(pid);
    if (!pl)
        return std::unexpected{pl.error()};
    if (pl->type != 0 && !pl->smart_query.empty()) {
        auto q = parseSmartQuery(pl->smart_query);
        if (!q)
            return std::unexpected{q.error()};
        std::unique_lock lk{conn_->dbMutex_};
        return conn_->listTracksLocked(*q);
    }
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    std::string sql = std::string(internal::selectTracksCols) +
                      " JOIN playlist_items pi ON pi.track_id=tracks.id "
                      "WHERE pi.playlist_id=? ORDER BY pi.position";
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), sql); !e)
        return std::unexpected{e.error()};
    st.bindInt(1, pid);
    std::vector<kanariv::types::TrackRow> out;
    while (st.step()) {
        kanariv::types::TrackRow t;
        internal::fillTrackFromStmt(st.get(), t);
        out.push_back(std::move(t));
    }
    return out;
}
} // namespace kanariv::storage
