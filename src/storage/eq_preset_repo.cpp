/**
 * @file eq_preset_repo.cpp
 * @brief Equalizer preset persistence backed by the SQLite `eq_presets` table.
 * @ingroup kanariv_storage
 */

#include <sqlite3.h>

#include <cstdint>
#include <expected>
#include <kanariv/storage/eq_preset_store.hpp>
#include <kanariv/utils/error.hpp>
#include <storage/statement.hpp>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "storage_impl.hpp"

namespace kanariv::storage {

EqPresetStore::EqPresetStore(std::shared_ptr<SqliteConnection> conn) : conn_(std::move(conn)) {}
EqPresetStore::~EqPresetStore() = default;

bool EqPresetStore::isOpen() const noexcept {
    return conn_ && conn_->handle() != nullptr;
}

kanariv::utils::Expected<int64_t> EqPresetStore::save(std::string_view name,
                                                      std::string_view bandsJson) {
    if (name.empty())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "empty preset name")};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e =
            st.prepare(conn_->db_.get(),
                       "INSERT INTO eq_presets (name, bands_json) VALUES (?, ?) "
                       "ON CONFLICT(name) DO UPDATE SET bands_json = excluded.bands_json");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, name);
    st.bindText(2, bandsJson);
    if (st.stepDone() != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};

    SqliteStatement q;
    if (auto e = q.prepare(conn_->db_.get(), "SELECT id FROM eq_presets WHERE name=?"); !e)
        return std::unexpected{e.error()};
    q.bindText(1, name);
    if (q.step())
        return q.columnInt(0);
    return sqlite3_last_insert_rowid(conn_->db_.get());
}

kanariv::utils::Expected<EqPreset> EqPresetStore::get(std::string_view name) {
    if (name.empty())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "empty preset name")};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e =
            st.prepare(conn_->db_.get(),
                       "SELECT id, name, bands_json FROM eq_presets WHERE name=?");
        !e)
        return std::unexpected{e.error()};
    st.bindText(1, name);
    if (!st.step())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "eq preset not found")};
    return EqPreset{
        .id = st.columnInt(0),
        .name = st.columnText(1),
        .bandsJson = st.columnText(2),
    };
}

kanariv::utils::Expected<std::vector<EqPreset>> EqPresetStore::list() {
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(),
                            "SELECT id, name, bands_json FROM eq_presets ORDER BY name ASC");
        !e)
        return std::unexpected{e.error()};
    std::vector<EqPreset> out;
    while (st.step()) {
        out.push_back(EqPreset{
            .id = st.columnInt(0),
            .name = st.columnText(1),
            .bandsJson = st.columnText(2),
        });
    }
    return out;
}

kanariv::utils::Expected<void> EqPresetStore::remove(std::string_view name) {
    if (name.empty())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "empty preset name")};
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    SqliteStatement st;
    if (auto e = st.prepare(conn_->db_.get(), "DELETE FROM eq_presets WHERE name=?"); !e)
        return std::unexpected{e.error()};
    st.bindText(1, name);
    if (st.stepDone() != SQLITE_DONE)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         sqlite3_errmsg(conn_->db_.get()))};
    if (sqlite3_changes(conn_->db_.get()) == 0)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "eq preset not found")};
    return {};
}

} // namespace kanariv::storage
