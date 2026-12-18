#pragma once

#include <cstdint>
#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils.hpp>
#include <memory>
#include <optional>
#include <storage/statement.hpp>
#include <string>
#include <string_view>
#include <vector>

/**
 * @file queue.hpp
 * @brief kanariv::types::Queue table helpers (single-writer invariant).
 * @ingroup kanariv_storage
 * @details All helpers are `*Locked` -- the caller must hold the
 * Database mutex (dbMutex_) exclusively for mutating ops and at least
 * shared for reads. The `queue` table enforces UNIQUE(queue_id, position)
 * (see migration.hpp).
 *
 * Position contract: `kanariv::types::QueueItem::position` is the stored,
 * gap-based ordering value (0, GAP, 2*GAP, ... with holes after removals). It
 * is an implementation detail and is only valid for ordering the listing.
 * Every public parameter or return value named `index`/`ordinal` is a
 * zero-based index into that ordering. `appendIndex` (-1) is accepted only by
 * insertion helpers and means "append after the last item".
 *
 * Positions use gap-based indexing: enqueue computes a midpoint between
 * neighbours instead of shifting all subsequent items, and dequeue/remove
 * leave gaps (ordering is by position value, so gaps are harmless). A rare
 * renormalization restores full gaps when midpoint space is exhausted
 * (~30 insertions between the same two items). Every function normalizes
 * qid == 0 to `defaultQueueId` (the default queue).
 */

// Forward declarations for SQLite handles (sqlite3.h stays in .cpp files).
struct sqlite3;
struct sqlite3_stmt;

namespace kanariv::storage {

/// Queue used when a caller passes 0 (the `queues` table's default row).
inline constexpr int64_t defaultQueueId = kanariv::types::defaultQueueId;

/// Insertion index meaning "after the last item".
inline constexpr int64_t appendIndex = -1;

/**
 * @brief Maps a caller-supplied queue id to the default queue when 0.
 * @ingroup kanariv_storage
 */
[[nodiscard]] inline constexpr int64_t normalizeQueueId(int64_t qid) noexcept {
    return qid == 0 ? defaultQueueId : qid;
}

/**
 * @brief Reports whether an insertion index requests an append.
 * @ingroup kanariv_storage
 */
[[nodiscard]] inline constexpr bool isAppendIndex(int64_t index) noexcept {
    return index == appendIndex;
}

/**
 * @brief Enqueues a track (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> defaultQueueId).
 * @param tid TrackRow id (must be non-zero).
 * @param index Zero-based insertion index in `[0, count]`, or `appendIndex`
 * (-1) to append after the last item.
 * @return Success or Error with StatusCode::InvalidArg if tid==0 or the index
 * is out of range, StatusCode::Internal if no handle or a SQLite error.
 * @details The stored position is computed from the neighbours at indices
 * `index-1` and `index`: midpoint insertion, append after the predecessor, or
 * prepend before the successor. No existing positions are shifted -- gaps are
 * intentional. Renormalizes (0, GAP, 2*GAP, ...) when midpoint space runs out.
 * The UNIQUE invariant requires exclusive lock (caller must hold dbMutex_).
 * @par Thread safety
 * Caller must hold Database::mutex().
 */
kanariv::utils::Expected<void> queueEnqueueLocked(sqlite3* db, int64_t qid, int64_t tid,
                                                  int64_t index = appendIndex);

/**
 * @brief Appends a batch of tracks using a single prepared statement.
 * @ingroup kanariv_storage
 */
kanariv::utils::Expected<void> queueEnqueueBatchLocked(sqlite3* db, int64_t qid,
                                                       std::span<const int64_t> tids);

/**
 * @brief Removes the item at a zero-based index (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> defaultQueueId).
 * @param index Zero-based index of the item to remove (must be >= 0).
 * @return Success or Error InvalidArg for a negative index, NotFound when the
 * index is outside the queue, Internal for SQLite errors.
 * @details Resolves the index to its stored position, then deletes that row.
 * Remaining positions are left as-is (gaps are intentional; ordering is by
 * value).
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<void> queueRemoveLocked(sqlite3* db, int64_t qid, int64_t index);

/**
 * @brief Clears all items in a queue (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @return Success or Error Internal.
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<void> queueClearLocked(sqlite3* db, int64_t qid);

/**
 * @brief Lists all items in a queue ordered by position (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @return Vector of QueueItems or Error Internal.
 * @par Thread safety
 * Caller must hold Database::mutex() (shared or exclusive).
 */
kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>> queueListLocked(sqlite3* db,
                                                                                 int64_t qid);

/**
 * @brief Lists the tracks of a queue in position order (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @return Tracks ordered by queue position, or Error Internal.
 * @details One join statement; matches queueListLocked row for row, so a track
 * queued twice appears twice and an item with no track row is skipped.
 * @par Thread safety
 * Caller must hold Database::mutex() (shared or exclusive).
 */
kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>> queueTracksLocked(sqlite3* db,
                                                                                  int64_t qid);

/**
 * @brief Moves an item to another zero-based index (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> defaultQueueId).
 * @param from Zero-based index of the item to move.
 * @param to Zero-based destination index, in `[0, count)`.
 * @return Success or Error InvalidArg when an index is out of range, Internal
 * for SQLite errors.
 * @details Reorders the ordered id list and rewrites positions
 * (0, GAP, 2*GAP, ...) in the same two-phase scheme as renormalization, so row
 * ids and `added` timestamps survive. The caller wraps the call in a
 * transaction; UNIQUE(queue_id, position) requires exclusive lock.
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<void> queueMoveLocked(sqlite3* db, int64_t qid, std::size_t from,
                                               std::size_t to);

/**
 * @brief Counts items in a queue (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @return Count (0 if no db or on prepare failure).
 * @par Thread safety
 * Caller must hold Database::mutex() (shared or exclusive).
 */
kanariv::utils::Expected<size_t> queueCountLocked(sqlite3* db, int64_t qid);

/**
 * @brief Finds the 0-based index of a track in a queue (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @param trackId TrackRow id to locate (first occurrence by position).
 * @return 0-based index into the ORDER BY position listing, `std::nullopt`
 * if absent, or an Error on SQLite failure.
 */
kanariv::utils::Expected<std::optional<size_t>> queueIndexOfLocked(sqlite3* db, int64_t qid,
                                                                   int64_t trackId);

/**
 * @brief Gets a queue container row (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @return kanariv::types::Queue or Error NotFound/Internal.
 * @par Thread safety
 * Caller must hold Database::mutex().
 */
kanariv::utils::Expected<kanariv::types::Queue> getQueueLocked(sqlite3* db, int64_t qid);

/**
 * @brief Lists all queue containers (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @return Vector of Queues or Error.
 * @par Thread safety
 * Caller must hold Database::mutex().
 */
kanariv::utils::Expected<std::vector<kanariv::types::Queue>> listQueuesLocked(sqlite3* db);

/**
 * @brief Creates a queue container (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param name kanariv::types::Queue name (must be non-empty).
 * @param library_id Owning library.
 * @return New row id or Error InvalidArg/Internal.
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<int64_t> createQueueLocked(sqlite3* db, std::string_view name,
                                                    int64_t library_id = 1);

/**
 * @brief Deletes a queue container and its items (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @return Success or Error NotFound/Internal.
 * @details First deletes from queue (items), then from queues (container).
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<void> deleteQueueLocked(sqlite3* db, int64_t qid);

/**
 * @brief Sets the repeat mode for a queue (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @param repeat_mode New mode.
 * @return Success or Error NotFound/Internal.
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<void> setQueueRepeatLocked(sqlite3* db, int64_t qid, int repeat_mode);

/**
 * @brief Sets the temporary flag for a queue (caller holds DB mutex).
 * @ingroup kanariv_storage
 * @param db SQLite handle.
 * @param qid kanariv::types::Queue id (0 -> 1).
 * @param temp New flag (temporary queues are purged on daemon shutdown).
 * @return Success or Error NotFound/Internal.
 * @par Thread safety
 * Caller must hold Database::mutex() exclusively.
 */
kanariv::utils::Expected<void> setQueueTempLocked(sqlite3* db, int64_t qid, bool temp);

kanariv::utils::Expected<kanariv::types::QueuePlaybackState> getQueueStateLocked(sqlite3* db,
                                                                                 int64_t qid);

kanariv::utils::Expected<void>
saveQueueStateLocked(sqlite3* db, int64_t qid, const kanariv::types::QueuePlaybackState& state);

kanariv::utils::Expected<kanariv::types::QueueItem> getQueueEntryLocked(sqlite3* db, int64_t qid,
                                                                        int64_t entryId);

kanariv::utils::Expected<kanariv::types::TrackRow> getTrackForEntryLocked(sqlite3* db, int64_t qid,
                                                                          int64_t entryId);

kanariv::utils::Expected<std::vector<int64_t>>
queueInsertReturningIdsLocked(sqlite3* db, int64_t qid, std::span<const int64_t> tids,
                              int64_t index = appendIndex);

kanariv::utils::Expected<void> queueMoveByEntryIdLocked(sqlite3* db, int64_t qid, int64_t entryId,
                                                        std::size_t to);

kanariv::utils::Expected<void> queueRemoveByEntryIdLocked(sqlite3* db, int64_t qid,
                                                          int64_t entryId);

} // namespace kanariv::storage
