#pragma once

/**
 * @file storage.hpp
 * @brief Database value types shared across kanariv components.
 * @ingroup kanariv_types
 * @details Defines database rows, filters and aggregate statistics without
 * coupling consumers to the SQLite database implementation.
 * All are default-initialised aggregates; no invariants beyond those
 * documented per-field.
 */

#include <cstddef>
#include <cstdint>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <optional>
#include <string>
#include <vector>

namespace kanariv::types {

/**
 * @brief Queue container row.
 * @ingroup kanariv_types
 * @details Maps to `queues`. Separate from `queue` (items) table.
 * The default id is zero until persisted; `library_id` defaults to the
 * built-in library (1). This is a value type only and performs no database
 * I/O.
 */
struct Queue {
    int64_t id{};                            ///< Row id (PK).
    std::string name;                        ///< Display name.
    RepeatMode repeat_mode{RepeatMode::Off}; ///< Repeat mode.
    bool temp{};                             ///< Ephemeral direct-play queue (purged on shutdown).
    int64_t library_id{defaultLibraryId};    ///< Owning library id.
};

/**
 * @brief Per-queue persisted playback state.
 * @ingroup kanariv_types
 * @details Stored independently for each queue so switching or restarting
 * preserves every queue's cursor, track offset, shuffle permutation, repeat
 * mode, and shuffle-cycle policy.
 */
struct QueuePlaybackState {
    int64_t current_entry_id{0}; ///< Stable QueueItem::id of selected/current entry (0 = unset).
    int64_t position_ms{0};      ///< Saved playback offset in the current entry (ms).
    bool shuffle_enabled{false}; ///< Whether shuffle is active for this queue.
    bool shuffle_pending_next_cycle{false}; ///< NextCycle shuffle deferred until wrap/start.
    ShuffleCyclePolicy shuffle_cycle_policy{ShuffleCyclePolicy::Reshuffle}; ///< Cycle wrap policy.
    RepeatMode repeat_mode{RepeatMode::Off}; ///< Per-queue repeat mode.
    std::vector<int64_t> shuffle_perm{};     ///< Persisted playback order of stable entry IDs.

    bool operator==(const QueuePlaybackState&) const = default;
};

/**
 * @brief Read-only summary of a queue for listing operations.
 * @ingroup kanariv_types
 */
struct QueueSummary {
    Queue queue{};              ///< Queue metadata.
    std::size_t entry_count{0}; ///< Number of entries in the queue.
    bool is_active{false};      ///< True if this is the active queue.
    QueuePlaybackState state{}; ///< Persisted per-queue playback state.
};

/**
 * @brief Read-only full inspection snapshot of a queue.
 * @ingroup kanariv_types
 */
struct QueueSnapshot {
    Queue queue{};                         ///< Queue metadata.
    bool is_active{false};                 ///< True if this is the active queue.
    QueuePlaybackState state{};            ///< Persisted per-queue playback state.
    std::vector<QueueItem> entries{};      ///< Entries in original insertion order.
    std::vector<TrackRow> tracks{};        ///< Track metadata aligned 1:1 with `entries`.
    std::vector<int64_t> playback_order{}; ///< Stable entry IDs in active playback order.
};

/**
 * @brief Library (scan root) row.
 * @ingroup kanariv_types
 * @details Maps to `libraries`. Id 1 is the default library with empty path.
 * Timestamps are Unix milliseconds. `extensions` is the comma-separated
 * allow-list consumed by the scanner; callers should preserve the spelling
 * expected by their scan policy.
 */
struct Library {
    int64_t id{};              ///< Row id (PK).
    std::string path;          ///< Root directory path (UNIQUE).
    std::string name;          ///< Display name.
    UnixMillis date_added{};   ///< Epoch milliseconds when created.
    UnixMillis last_scanned{}; ///< Epoch milliseconds of the last completed scan.
    bool auto_scan{true};      ///< Whether to auto-scan on startup.
    bool recursive{true};      ///< Whether to scan recursively.
    std::string extensions{"mp3,flac,ogg,wav,m4a"}; ///< Comma-separated allowed extensions.
};

/**
 * @brief Filter for listing tracks.
 * @ingroup kanariv_types
 * @details All fields are optional filters combined with AND. `search`
 * maps to a LIKE on title/artist/album/genre. an unset `limit` means no limit
 * (`limit == 0` returns no rows); an `offset` without a limit is supported. Range fields are
 * inclusive; omit either bound for a one-sided range.
 * @par Ownership
 * String filters are owned by the query object. Passing an empty string or
 * disengaged optional means that criterion is not applied.
 */
struct TrackQuery {
    std::string artist;                      ///< Exact artist filter (empty = no filter).
    std::string album;                       ///< Exact album filter.
    std::string genre;                       ///< Exact genre filter.
    std::optional<int32_t> year{};           ///< Exact year filter.
    std::optional<int32_t> year_min{};       ///< Minimum year (inclusive).
    std::optional<int32_t> year_max{};       ///< Maximum year (inclusive).
    std::optional<int64_t> library_id{};     ///< Exact library filter.
    std::optional<bool> dirty{};             ///< Dirty flag filter.
    std::optional<int32_t> rating{};         ///< Exact user rating filter (0..5).
    std::optional<int64_t> play_count_min{}; ///< Minimum play count (inclusive).
    std::optional<int64_t> play_count_max{}; ///< Maximum play count (inclusive).
    std::optional<double> duration_min{};    ///< Minimum duration in seconds (inclusive).
    std::optional<double> duration_max{};    ///< Maximum duration in seconds (inclusive).
    std::optional<std::size_t> limit{};      ///< Max rows (nullopt = unlimited).
    std::optional<std::size_t> offset{};     ///< Rows to skip (nullopt = none).
    std::string search;                      ///< Substring search across title/artist/album/genre.
    std::string sort;                        ///< Sort field: id, title, artist, album, year,
                                             ///< rating, play_count, duration, date_added.
                                             ///< Empty = default (id).
    std::string order;                       ///< Sort direction: "asc" or "desc". Default: asc.
};

/**
 * @brief Filter for listing history entries.
 * @ingroup kanariv_types
 * @details Filters are combined with AND. An unset `limit` means no limit;
 * `offset` is applied by the database listing operation.
 * @par Ownership
 * The query owns all filter values and can be reused for another listing call.
 */
struct HistoryQuery {
    std::optional<int64_t> track_id{};   ///< Filter by track.
    std::optional<int64_t> queue_id{};   ///< Filter by queue.
    std::optional<std::size_t> limit{};  ///< Max rows (nullopt = unlimited).
    std::optional<std::size_t> offset{}; ///< Rows to skip (nullopt = none).
};

/**
 * @brief Summary of a library reconciliation pass.
 * @ingroup kanariv_types
 * @details Neutral value type so persistence contracts can expose the
 * maintenance operations without depending on the concrete database layer.
 */
struct LibraryMaintenanceReport {
    std::size_t tracks_checked{};                           ///< Live rows examined.
    std::vector<kanariv::types::TrackRow> missing_tracks{}; ///< Rows whose paths no longer exist.
    std::vector<std::vector<kanariv::types::TrackRow>>
        duplicate_groups{}; ///< Groups sharing a path.

    /**
     * @brief Returns the number of missing-file rows.
     */
    std::size_t missingFiles() const noexcept {
        return missing_tracks.size();
    }

    /**
     * @brief Returns the number of redundant rows in duplicate groups.
     */
    std::size_t duplicateTracks() const noexcept {
        std::size_t count = 0;
        for (const auto& group : duplicate_groups)
            if (group.size() > 1)
                count += group.size() - 1;
        return count;
    }
};

/**
 * @brief Options for applying library maintenance actions.
 * @ingroup kanariv_types
 */
struct LibraryMaintenanceOptions {
    bool dry_run{true};        ///< Report planned actions without changing the database.
    bool prune_missing{false}; ///< Delete rows reported as missing when not dry-running.
};

} // namespace kanariv::types
