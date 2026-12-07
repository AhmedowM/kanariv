#pragma once

/**
 * @file sqlite_connection.hpp
 * @brief Internal SQLite connection, mutex, and prepared-statement cache.
 * @ingroup kanariv_storage
 * @details Separated from `Database::Impl` repo methods so connection lifecycle,
 * synchronization (`dbMutex_`), and statement caching (`stmtCache_`) live in one
 * focused unit. Member order is load-bearing: cached statements are finalized
 * before the `sqlite3*` handle is closed.
 */

#include <cstddef>
#include <storage/statement.hpp>
#include <filesystem>
#include <functional>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <unordered_map>

namespace kanariv::storage {

/**
 * @brief Closes an owned SQLite handle (defined in core.cpp).
 * @ingroup kanariv_storage
 */
struct SqliteCloser {
    void operator()(sqlite3* db) const noexcept;
};

/**
 * @brief Owns the SQLite handle, serialization mutex, and statement cache.
 * @ingroup kanariv_storage
 */
struct SqliteConnectionBase {
    std::unique_ptr<sqlite3, SqliteCloser> db_;
    /// Filesystem path the database was opened with (empty for :memory:/URI).
    std::filesystem::path path_;
    /// Non-owning log sink from StorageOptions (null = silent).
    kanariv::utils::Logger* logger_{nullptr};
    // One mutex serialises the handle, the statement cache and every statement
    // taken from it: SQLite statements and the cache are not safe to touch
    // concurrently.
    mutable std::mutex dbMutex_;
    struct StringHash {
        using is_transparent = void;
        std::size_t operator()(std::string_view sv) const noexcept {
            return std::hash<std::string_view>{}(sv);
        }
    };
    mutable std::unordered_map<std::string, std::unique_ptr<SqliteStatement>, StringHash,
                               std::equal_to<>>
        stmtCache_;

    kanariv::utils::Expected<SqliteStatement*> getCachedForUse(std::string_view sql) const;
    sqlite3* handle() const noexcept;
    sqlite3* handleLocked() const noexcept;
    std::mutex& mutex() const noexcept;
};

} // namespace kanariv::storage
