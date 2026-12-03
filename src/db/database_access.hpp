#pragma once

/**
 * @file database_access.hpp
 * @brief Single friendship surface for `Database`'s private members.
 * @ingroup kanariv_db
 * @details `Database` keeps its raw locking surface (`handle`, `handleLocked`,
 * `mutex`, `getCachedForUse`) and its `*Locked` helpers private. This struct
 * is the sole `friend` of `Database` and exposes static forwarders so that
 * sibling translation units (json/search and the library scan component) can
 * reach those members without befriending individual functions or classes.
 *
 * Every forwarder only delegates; the locking contract stays with the
 * caller -- the `*Locked` helpers still require the caller to hold
 * `dbMutex_`, and `getCachedForUse` is only safe under that same lock.
 *
 * KANARIV_API: the scan orchestration lives in kanariv::library (W2), so the
 * forwarders cross a DLL boundary even though this header stays src-private.
 * Internal header: lives in `src/`, not installed.
 */

#include <array>
#include <cstddef>
#include <cstdint>
#include <db/queue.hpp>
#include <expected>
#include <kanariv/db/database.hpp>
#include <kanariv/fwd.hpp>
#include <mutex>
#include <string_view>
#include <vector>

namespace kanariv::db {

/**
 * @brief Static forwarders to the private members of `Database`.
 * @ingroup kanariv_db
 * @details Sole friend of `Database`. Each function forwards to the matching
 * private member one-for-one; see `Database` for the locking contract.
 */
struct KANARIV_API DatabaseAccess {
    // --- Raw locking surface ---
    /**
     * @brief Forwards to Database::handle().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @return Borrowed handle, may be null if not open.
     */
    static sqlite3* handle(Database& db) noexcept;
    /**
     * @brief Forwards to Database::handleLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @return Borrowed handle.
     */
    static sqlite3* handleLocked(Database& db) noexcept;
    /**
     * @brief Forwards to Database::mutex().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @return Reference to the mutex guarding the handle, statement cache and tables.
     */
    static std::mutex& mutex(Database& db) noexcept;

    // --- TrackRow / library locked helpers ---
    /**
     * @brief Forwards to Database::findByPathLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param path Exact path to search.
     * @return TrackRow or Error NotFound/Internal.
     */
    static kanariv::utils::Expected<kanariv::types::TrackRow>
    findByPathLocked(Database& db, std::string_view path);
    /**
     * @brief Forwards to Database::findByFingerprintLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param fp 32-byte fingerprint.
     * @return TrackRow or Error NotFound/Internal.
     */
    static kanariv::utils::Expected<kanariv::types::TrackRow>
    findByFingerprintLocked(Database& db, const std::array<uint8_t, 32>& fp);
    /**
     * @brief Forwards to Database::insertTrackLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param t TrackRow to insert.
     * @return New row id or Error AlreadyExists/Internal.
     */
    static kanariv::utils::Expected<int64_t> insertTrackLocked(Database& db,
                                                               const kanariv::types::TrackRow& t);
    /**
     * @brief Forwards to Database::updateTrackLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param t TrackRow with fields to persist.
     * @return Success or Error InvalidArg/NotFound/Internal.
     */
    static kanariv::utils::Expected<void> updateTrackLocked(Database& db,
                                                            const kanariv::types::TrackRow& t);
    /**
     * @brief Forwards to Database::setReplayGainLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param id TrackRow id.
     * @param trackGainDb ReplayGain 2.0 track gain in dB (0 = unanalyzed).
     * @param albumGainDb ReplayGain 2.0 album gain in dB (0 = unanalyzed or no album).
     * @return Success or Error NotFound/Internal.
     * @details Writes only the two gain columns so the analyze pass does not
     * rewrite (and cannot accidentally clobber) the rest of the row.
     */
    static kanariv::utils::Expected<void>
    setReplayGainLocked(Database& db, int64_t id, double trackGainDb, double albumGainDb);
    /**
     * @brief Forwards to Database::deleteTrackLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param id TrackRow id.
     * @return Success or Error NotFound/Internal.
     */
    static kanariv::utils::Expected<void> deleteTrackLocked(Database& db, int64_t id);
    /**
     * @brief Forwards to Database::libraryUpdateLocked().
     * @ingroup kanariv_db
     * @param db Database instance.
     * @param l kanariv::types::Library with updated fields.
     * @return Success or Error InvalidArg/NotFound/Internal.
     */
    static kanariv::utils::Expected<void> libraryUpdateLocked(Database& db,
                                                              const kanariv::types::Library& l);

    /**
     * @brief Executes @p fn inside a SQLite transaction while holding `mutex(db)`.
     * @ingroup kanariv_db
     */
    static kanariv::utils::Expected<void> withTransactionLocked(Database& db,
                                                                const std::function<void()>& fn);
};

} // namespace kanariv::db
