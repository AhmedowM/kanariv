#pragma once

/**
 * @file history_store.hpp
 * @brief SQLite-backed playback history persistence store.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Playback history persistence over a shared SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API HistoryStore final {
  public:
    explicit HistoryStore(std::shared_ptr<SqliteConnection> conn);
    ~HistoryStore();
    HistoryStore(const HistoryStore&) = delete;
    HistoryStore& operator=(const HistoryStore&) = delete;

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Records a completed or threshold-reached playback event for a track.
    kanariv::utils::Expected<void> markPlayed(int64_t track_id, int64_t started_at,
                                              int64_t completed_at, int64_t position_ms,
                                              double completion_pct, int64_t queue_id);
    /// Returns the most recent playback history entries up to @p limit.
    kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>>
    listHistory(int limit);
    /// Removes all playback history records from storage.
    kanariv::utils::Expected<void> clearHistory();

    /// Queries playback history entries matching the optional filter criteria in @p q.
    kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>>
    queryHistory(const kanariv::types::HistoryQuery* q);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
