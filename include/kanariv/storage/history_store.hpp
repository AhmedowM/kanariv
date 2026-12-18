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

    bool isOpen() const noexcept;

    kanariv::utils::Expected<void> markPlayed(int64_t track_id, int64_t started_at,
                                              int64_t completed_at, int64_t position_ms,
                                              double completion_pct, int64_t queue_id);
    kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>>
    listHistory(int limit);
    kanariv::utils::Expected<void> clearHistory();

    kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>>
    queryHistory(const kanariv::types::HistoryQuery* q);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
