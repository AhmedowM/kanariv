#pragma once

/**
 * @file storage.hpp
 * @brief Composition of the persistence ports.
 * @ingroup kanariv_contracts
 * @details Exposes the two polymorphic boundaries (`IQueueStore` and
 * `IPlaybackStateStore`, enabling in-memory vs SQLite backends) plus an optional
 * opaque handle to the full database (`database`) when `KANARIV_ENABLE_DATABASE`
 * is active.
 */

#include <kanariv/contracts/playback_state_store.hpp>
#include <kanariv/contracts/queue_store.hpp>
#include <kanariv/contracts/store.hpp>
#include <memory>

namespace kanariv::contracts {

/**
 * @brief The persistence ports a process was configured with.
 * @ingroup kanariv_contracts
 */
struct Storage {
    std::shared_ptr<IQueueStore> queues;        ///< Queues and their items (SQLite or in-memory).
    std::shared_ptr<IPlaybackStateStore> state; ///< Engine state sidecar (optional / no-op).
    std::shared_ptr<void> database;             ///< Optional opaque `kanariv::storage::Storage` handle.

    /// True when queue operations are available (either SQLite or in-memory).
    [[nodiscard]] bool hasQueues() const noexcept {
        return static_cast<bool>(queues);
    }

    /// True when a full SQLite database is attached.
    [[nodiscard]] bool hasDatabase() const noexcept {
        return static_cast<bool>(database);
    }

    /// True when full database persistence is populated.
    [[nodiscard]] bool complete() const noexcept {
        return queues && state && database;
    }
};

} // namespace kanariv::contracts
