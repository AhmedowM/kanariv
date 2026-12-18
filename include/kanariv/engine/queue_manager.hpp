#pragma once

/**
 * @file queue_manager.hpp
 * @brief Authoritative library queue management API owned by Engine.
 * @ingroup kanariv_engine
 */

#include <cstddef>
#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace kanariv::engine {

class Engine;

/**
 * @brief Authoritative, serialized manager for persistent multi-queue playback.
 * @ingroup kanariv_engine
 * @details Accessed via `Engine::queueManager()`. Every mutation synchronizes
 * storage and engine playback state under `queueMutex_` and returns errors on
 * lock contention (`StatusCode::Busy`) or backend failures without leaving
 * stale in-memory state.
 */
class KANARIV_API QueueManager final {
  public:
    using ExpectedVoid = kanariv::utils::Expected<void>;

    QueueManager(const QueueManager&) = delete;
    QueueManager& operator=(const QueueManager&) = delete;
    QueueManager(QueueManager&&) = delete;
    QueueManager& operator=(QueueManager&&) = delete;

    // -----------------------------------------------------------------------
    // Read-only inspection (never changes active queue or playback)
    // -----------------------------------------------------------------------

    /** @brief Lists all queues and their summaries without altering playback. */
    kanariv::utils::Expected<std::vector<kanariv::types::QueueSummary>> listQueues() const;

    /** @brief Returns a read-only snapshot of @p qid (0 -> default queue). */
    kanariv::utils::Expected<kanariv::types::QueueSnapshot> inspectQueue(int64_t qid) const;

    /** @brief Returns the currently active queue identifier (never 0). */
    int64_t activeQueueId() const noexcept;

    /** @brief Returns whether shuffle is enabled on the active queue. */
    bool activeShuffle() const noexcept;

    /** @brief Returns the repeat mode of the active queue. */
    kanariv::types::RepeatMode activeRepeat() const noexcept;

    // -----------------------------------------------------------------------
    // Lifecycle & activation
    // -----------------------------------------------------------------------

    /**
     * @brief Creates a new persistent (or temporary) queue.
     * @param name Non-empty display name.
     * @param temporary Opt-in ephemeral lifetime (purged on daemon shutdown).
     * @param repeat Initial repeat mode.
     * @param cyclePolicy Initial repeat-cycle shuffle policy.
     * @return New queue ID or error.
     */
    kanariv::utils::Expected<int64_t>
    createQueue(std::string_view name, bool temporary = false,
                kanariv::types::RepeatMode repeat = kanariv::types::RepeatMode::Off,
                kanariv::types::ShuffleCyclePolicy cyclePolicy =
                    kanariv::types::ShuffleCyclePolicy::Reshuffle);

    /**
     * @brief Deletes a non-active queue and all its entries.
     * @param qid Queue ID (0 is normalized to 1 before checking active queue).
     * @return Success, or `InvalidArg` if @p qid is the active queue.
     */
    ExpectedVoid deleteQueue(int64_t qid);

    /**
     * @brief Explicitly activates @p qid for playback.
     * @details Saves the outgoing queue's live position, stops active audio,
     * switches the active queue, and prepares @p position (`TrackStart` by
     * default, or `SavedPosition` to resume from the saved entry and offset).
     * Does not implicitly start audio; callers invoke `Engine::play()`.
     */
    ExpectedVoid activateQueue(int64_t qid, kanariv::types::TrackPosition position =
                                                kanariv::types::TrackPosition::TrackStart);

    // -----------------------------------------------------------------------
    // Editing (all operate on stable entry IDs; duplicate tracks are allowed)
    // -----------------------------------------------------------------------

    /**
     * @brief Inserts a single track into @p qid and returns its stable entry ID.
     */
    kanariv::utils::Expected<int64_t> insertTrack(
        int64_t qid, int64_t trackId,
        kanariv::types::QueueInsertTarget target = kanariv::types::QueueInsertTarget::Append,
        std::optional<std::size_t> position = std::nullopt);

    /**
     * @brief Inserts multiple tracks into @p qid and returns their stable entry IDs.
     */
    kanariv::utils::Expected<std::vector<int64_t>> insertTracks(
        int64_t qid, std::span<const int64_t> trackIds,
        kanariv::types::QueueInsertTarget target = kanariv::types::QueueInsertTarget::Append,
        std::optional<std::size_t> position = std::nullopt);

    /**
     * @brief Moves an existing entry (by stable @p entryId) to @p target/@p position.
     * @details When shuffle is active, reorders the playback permutation only and
     * leaves original order unchanged.
     */
    ExpectedVoid moveEntry(int64_t qid, int64_t entryId, kanariv::types::QueueInsertTarget target,
                           std::optional<std::size_t> position = std::nullopt);

    /**
     * @brief Removes an entry by stable @p entryId using @p policy if currently playing.
     */
    ExpectedVoid removeEntry(int64_t qid, int64_t entryId,
                             kanariv::types::PlayingEntryPolicy policy =
                                 kanariv::types::PlayingEntryPolicy::FinishCurrent);

    /**
     * @brief Clears all entries in @p qid using @p policy if a track is playing.
     */
    ExpectedVoid clearEntries(int64_t qid, kanariv::types::PlayingEntryPolicy policy =
                                               kanariv::types::PlayingEntryPolicy::FinishCurrent);

    /**
     * @brief Atomically replaces all entries in @p qid with @p trackIds.
     */
    ExpectedVoid replaceEntries(
        int64_t qid, std::span<const int64_t> trackIds,
        kanariv::types::PlayingEntryPolicy policy = kanariv::types::PlayingEntryPolicy::Stop);

    // -----------------------------------------------------------------------
    // Shuffle & repeat policies (persisted per queue)
    // -----------------------------------------------------------------------

    /**
     * @brief Enables or disables shuffle for @p qid.
     * @param mode Applied when enabling shuffle mid-queue (`Upcoming` by default).
     */
    ExpectedVoid
    setShuffle(int64_t qid, bool enabled,
               kanariv::types::ShuffleMode mode = kanariv::types::ShuffleMode::Upcoming);

    /** @brief Sets the repeat-cycle shuffle policy (`Reshuffle` or `Reuse`) for @p qid. */
    ExpectedVoid setShuffleCyclePolicy(int64_t qid, kanariv::types::ShuffleCyclePolicy policy);

    /** @brief Sets the repeat mode (`Off`, `All`, `One`) for @p qid. */
    ExpectedVoid setRepeat(int64_t qid, kanariv::types::RepeatMode mode);

  private:
    friend class Engine;
    explicit QueueManager(Engine& engine) noexcept : engine_(engine) {}
    Engine& engine_;
};

} // namespace kanariv::engine
