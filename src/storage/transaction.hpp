#pragma once

#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/utils.hpp>
#include <string>
#include <string_view>
#include <utility>

/**
 * @file transaction.hpp
 * @brief RAII BEGIN IMMEDIATE / COMMIT / ROLLBACK helper.
 * @ingroup kanariv_storage
 * @details DbTransaction::begin() executes BEGIN IMMEDIATE; commit() or
 * rollback() finalizes. Destructor rolls back if not committed. Lock
 * ordering: caller must hold Database::mutex() before begin().
 * KANARIV_API: the scan component (kanariv::library) drives the same batched
 * transaction across a DLL boundary; the header itself stays src-private.
 */

// Forward declarations for SQLite handles (sqlite3.h stays in .cpp files).
struct sqlite3;
struct sqlite3_stmt;

namespace kanariv::storage {

/**
 * @brief RAII transaction guard.
 * @ingroup kanariv_storage
 * @details Begin with DbTransaction::begin(); commit() on success.
 * If neither commit() nor rollback() is called, destructor rolls back.
 * Not thread-safe; caller must hold the DB mutex.
 */
class KANARIV_API DbTransaction final {
  public:
    /**
     * @brief Begins a transaction with BEGIN IMMEDIATE.
     * @ingroup kanariv_storage
     * @param db SQLite handle (must not be null).
     * @return Transaction guard or Error with StatusCode::InvalidArg if db is null,
     * StatusCode::Internal if BEGIN fails.
     * @par Thread safety
     * Caller must hold Database::mutex().
     */
    static kanariv::utils::Expected<DbTransaction> begin(sqlite3* db);

    /**
     * @brief Rolls back if not yet committed.
     * @ingroup kanariv_storage
     */
    ~DbTransaction();
    DbTransaction(const DbTransaction&) = delete;
    DbTransaction& operator=(const DbTransaction&) = delete;
    /**
     * @brief Move-constructs, transferring ownership.
     * @ingroup kanariv_storage
     * @param o Source.
     */
    DbTransaction(DbTransaction&& o) noexcept;
    /**
     * @brief Move-assigns, rolling back any active transaction first.
     * @ingroup kanariv_storage
     * @param o Source.
     * @return *this
     */
    DbTransaction& operator=(DbTransaction&& o) noexcept;
    /**
     * @brief Commits the transaction.
     * @ingroup kanariv_storage
     * @return Success or Error with StatusCode::Internal if no active transaction or COMMIT fails.
     */
    [[nodiscard]] kanariv::utils::Expected<void> commit();
    /**
     * @brief Rolls back the transaction.
     * @ingroup kanariv_storage
     * @return Success or Error with StatusCode::Internal if no active transaction or ROLLBACK
     * fails.
     */
    [[nodiscard]] kanariv::utils::Expected<void> rollback();

  private:
    explicit DbTransaction(sqlite3* db, bool committed);

    sqlite3* db_{nullptr};  ///< Borrowed handle.
    bool committed_{false}; ///< True after commit/rollback or move.
};

} // namespace kanariv::storage
