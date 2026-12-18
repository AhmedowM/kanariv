#pragma once

/**
 * @file queue_store.hpp
 * @brief Queue persistence port.
 * @ingroup kanariv_contracts
 * @details Operations on queue containers and their ordered items. The engine
 * drives playback through this port; the service mutates it. No other
 * persistence concern belongs here.
 *
 * @par Queue index vocabulary
 * Every parameter named `index` is a zero-based index into the ordered queue
 * listing, in `[0, count]` for insertion and `[0, count)` for removal.
 * `QueueItem::position` is the backend-assigned gap-based ordering value; it
 * is an implementation detail and must never be passed back as an index.
 *
 * @par Thread safety
 * Implementations must serialize their own storage access. Callers may issue
 * operations from the engine's monitor/decode paths and from IPC handlers.
 *
 * @par Error behavior
 * Implementations use `StatusCode::NotFound` for absent queues or items,
 * `InvalidArg` for out-of-range indices and empty names, `State` for an
 * invalid lifecycle state, and `Io`, `Corrupt`, `Internal` or `Busy` for
 * backend failures.
 */

#include <cstddef>
#include <cstdint>
#include <expected>
#include <functional>
#include <kanariv/contracts/store.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace kanariv::contracts {

/**
 * @brief Largest identifier count one batch call should carry.
 * @ingroup kanariv_contracts
 * @details A batch call is atomic, so the whole span holds the backend write
 * lock. Callers adding more identifiers must split the span into chunks of at
 * most this size (K5): each chunk is atomic, a failure commits the chunks
 * before it, and a caller that needs partial results must report them.
 */
inline constexpr std::size_t queueBatchChunk = 500;

/**
 * @brief Queue container and item persistence.
 * @ingroup kanariv_contracts
 */
class IQueueStore : public IStore {
  public:
    /**
     * @brief Loads a queue container by identifier.
     * @param qid Queue identifier; implementations normalize zero to the
     * default queue.
     * @return Queue value, or `NotFound`/a backend error.
     */
    virtual kanariv::utils::Expected<kanariv::types::Queue> getQueue(int64_t qid) = 0;

    /**
     * @brief Reports whether a queue exists.
     * @param qid Queue id; implementations normalize zero to the default queue.
     * @return `true`/`false`, or a backend error.
     */
    virtual kanariv::utils::Expected<bool> queueExists(int64_t qid) = 0;

    /**
     * @brief Lists all queue containers.
     * @return Queue values, or a backend error.
     */
    virtual kanariv::utils::Expected<std::vector<kanariv::types::Queue>> listQueues() = 0;

    /**
     * @brief Returns the number of items in a queue.
     * @param qid Queue identifier; zero selects the default queue.
     * @return Item count (zero for an empty queue), or a backend error.
     */
    virtual kanariv::utils::Expected<std::size_t> queueCount(int64_t qid) = 0;

    /**
     * @brief Finds a track's zero-based index in a queue.
     * @param qid Queue identifier; zero selects the default queue.
     * @param trackId TrackRow id to locate (first occurrence by position).
     * @return Zero-based index of the first matching item, `std::nullopt` when
     * the track is absent, or a backend error.
     */
    virtual kanariv::utils::Expected<std::optional<std::size_t>> queueIndexOf(int64_t qid,
                                                                              int64_t trackId) = 0;

    /**
     * @brief Loads the track at a zero-based queue index.
     * @param qid Queue identifier; zero selects the default queue.
     * @param index Zero-based index into the ordered listing.
     * @return TrackRow on success, or `NotFound` when the index is beyond the
     * queue or the row is missing.
     */
    virtual kanariv::utils::Expected<kanariv::types::TrackRow> queueTrackAt(int64_t qid,
                                                                            int64_t index) = 0;

    /**
     * @brief Lists queue items in ascending position order.
     * @param qid Queue identifier; zero selects the default queue.
     * @return Queue items, or a backend error. Each item's `position` is the
     * stored gap-based ordering value, not its zero-based index.
     */
    virtual kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>>
    listQueueItems(int64_t qid) = 0;

    /**
     * @brief Lists the tracks of a queue in queue order.
     * @param qid Queue identifier; zero selects the default queue.
     * @return Tracks ordered by ascending position, or a backend error.
     * @details One statement (a join), so the result matches
     * `listQueueItems()` row for row: a track queued twice appears twice, and
     * an item whose track row is missing is skipped.
     */
    virtual kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    tracksForQueue(int64_t qid) = 0;

    /**
     * @brief Creates a queue container.
     * @param name Display name; implementations reject an empty name.
     * @param library_id Owning library identifier.
     * @return The new queue identifier, or `InvalidArg`/a backend error.
     */
    virtual kanariv::utils::Expected<int64_t> createQueue(std::string_view name,
                                                          int64_t library_id = 1) = 0;

    /**
     * @brief Deletes a queue container and its items.
     * @param qid Queue identifier; zero selects the default queue.
     * @return Success, or `NotFound`/a backend error.
     */
    virtual kanariv::utils::Expected<void> deleteQueue(int64_t qid) = 0;

    /**
     * @brief Sets whether a queue is temporary.
     * @param qid Queue identifier.
     * @param temp `true` to mark the queue temporary, otherwise `false`.
     * @return Success, or `NotFound`/a backend error.
     */
    virtual kanariv::utils::Expected<void> setQueueTemp(int64_t qid, bool temp) = 0;

    /**
     * @brief Sets the repeat mode stored for a queue.
     * @param qid Queue identifier; zero selects the default queue.
     * @param mode Repeat mode to store.
     * @return Success, or `NotFound`/a backend error.
     */
    virtual kanariv::utils::Expected<void> setQueueRepeat(int64_t qid,
                                                          kanariv::types::RepeatMode mode) = 0;

    /**
     * @brief Enqueues track identifiers atomically.
     * @param qid Queue identifier; zero selects the default queue.
     * @param tids Ordered track identifiers to append.
     * @return Success, or an error; no part of this call is committed.
     * @details Atomic per call. Callers passing more than `queueBatchChunk`
     * identifiers must chunk the span so each write transaction stays bounded.
     */
    virtual kanariv::utils::Expected<void> queueEnqueueBatch(int64_t qid,
                                                             std::span<const int64_t> tids) = 0;

    /**
     * @brief Enqueues one track at a zero-based insertion index.
     * @param qid Queue identifier; zero selects the default queue.
     * @param tid TrackRow identifier.
     * @param index Zero-based insertion index in `[0, count]`, or `-1` to
     * append.
     * @return Success, or `InvalidArg` for an out-of-range index, `NotFound`,
     * or a backend error.
     */
    virtual kanariv::utils::Expected<void> queueEnqueue(int64_t qid, int64_t tid,
                                                        int64_t index = -1) = 0;

    /**
     * @brief Removes the item at a zero-based queue index.
     * @param qid Queue identifier; zero selects the default queue.
     * @param index Zero-based index to remove (must be >= 0).
     * @return Success, or `InvalidArg` for a negative index, `NotFound` when
     * the index is beyond the queue, or a backend error.
     */
    virtual kanariv::utils::Expected<void> queueRemove(int64_t qid, int64_t index) = 0;

    /**
     * @brief Moves one queue item to another zero-based index atomically.
     * @param qid Queue identifier; zero selects the default queue.
     * @param from Zero-based index of the item to move.
     * @param to Zero-based index the item ends up at, in `[0, count)`.
     * @return Success, or `InvalidArg` when an index is out of range, or a
     * backend error.
     * @details One backend transaction: item identity (row id, added
     * timestamp) survives, only ordering changes. A no-op when
     * `from == to`. Playback order is engine state, so callers notify the
     * engine after a successful move.
     */
    virtual kanariv::utils::Expected<void> queueMove(int64_t qid, std::size_t from,
                                                     std::size_t to) = 0;

    /**
     * @brief Removes all items from a queue.
     * @param qid Queue identifier; zero selects the default queue.
     * @return Success, or a backend error.
     */
    virtual kanariv::utils::Expected<void> queueClear(int64_t qid) = 0;

    /**
     * @brief Loads the persisted playback state for a queue.
     * @param qid Queue identifier; zero selects the default queue.
     * @return QueuePlaybackState or `NotFound`/backend error.
     */
    virtual kanariv::utils::Expected<kanariv::types::QueuePlaybackState>
    getQueueState(int64_t qid) = 0;

    /**
     * @brief Persists the playback state for a queue.
     * @param qid Queue identifier; zero selects the default queue.
     * @param state State to store.
     * @return Success or `NotFound`/backend error.
     */
    virtual kanariv::utils::Expected<void>
    saveQueueState(int64_t qid, const kanariv::types::QueuePlaybackState& state) = 0;

    /**
     * @brief Loads a single queue entry by its stable entry ID.
     * @param qid Queue identifier; zero selects the default queue.
     * @param entryId Stable QueueItem::id.
     * @return QueueItem or `NotFound`/backend error.
     */
    virtual kanariv::utils::Expected<kanariv::types::QueueItem> getQueueEntry(int64_t qid,
                                                                              int64_t entryId) = 0;

    /**
     * @brief Loads the TrackRow referenced by a queue entry ID.
     * @param qid Queue identifier; zero selects the default queue.
     * @param entryId Stable QueueItem::id.
     * @return TrackRow or `NotFound`/backend error.
     */
    virtual kanariv::utils::Expected<kanariv::types::TrackRow>
    getTrackForEntry(int64_t qid, int64_t entryId) = 0;

    /**
     * @brief Callback building updated QueuePlaybackState from newly assigned entry IDs.
     */
    using InsertStateBuilder =
        std::function<kanariv::utils::Expected<kanariv::types::QueuePlaybackState>(
            std::span<const int64_t> newEntryIds)>;

    /**
     * @brief Atomically inserts tracks at @p originalIndex and updates per-queue state in one
     * transaction.
     * @param qid Queue identifier; zero selects the default queue.
     * @param tids Ordered track identifiers to insert.
     * @param originalIndex Zero-based original-order insertion index in `[0, count]`, or `-1` to
     * append.
     * @param buildState Optional callback invoked inside the transaction with the newly allocated
     * entry IDs.
     * @return Newly assigned stable entry IDs in insertion order, or error (rolled back).
     */
    virtual kanariv::utils::Expected<std::vector<int64_t>>
    commitQueueInsert(int64_t qid, std::span<const int64_t> tids, int64_t originalIndex,
                      const InsertStateBuilder& buildState = {}) = 0;

    /**
     * @brief Atomically moves an entry by stable entry ID and persists @p state in one transaction.
     * @param qid Queue identifier; zero selects the default queue.
     * @param entryId Stable QueueItem::id to move (must belong to @p qid).
     * @param toOriginalIndex Target zero-based index in original order (when `moveInOriginalOrder`
     * is true).
     * @param moveInOriginalOrder If true, reorders original order; if false, only persists @p state
     * (shuffled move).
     * @param state Updated per-queue playback state.
     * @return Success or error (rolled back).
     */
    virtual kanariv::utils::Expected<void>
    moveQueueEntry(int64_t qid, int64_t entryId, std::size_t toOriginalIndex,
                   bool moveInOriginalOrder, const kanariv::types::QueuePlaybackState& state) = 0;

    /**
     * @brief Atomically removes an entry by stable entry ID and persists @p state in one
     * transaction.
     */
    virtual kanariv::utils::Expected<void>
    removeQueueEntry(int64_t qid, int64_t entryId,
                     const kanariv::types::QueuePlaybackState& state) = 0;

    /**
     * @brief Atomically clears all entries in a queue and persists @p state in one transaction.
     */
    virtual kanariv::utils::Expected<void>
    clearQueueEntries(int64_t qid, const kanariv::types::QueuePlaybackState& state) = 0;

    /**
     * @brief Atomically replaces all entries in a queue and persists @p state in one transaction.
     */
    virtual kanariv::utils::Expected<std::vector<int64_t>>
    replaceQueueEntries(int64_t qid, std::span<const int64_t> tids,
                        const kanariv::types::QueuePlaybackState& state) = 0;
};

} // namespace kanariv::contracts
