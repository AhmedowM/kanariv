#pragma once

/**
 * @file queue_store.hpp
 * @brief SQLite-backed playback queue persistence store.
 * @ingroup kanariv_storage
 */

#include <cstddef>
#include <cstdint>
#include <kanariv/contracts/queue_store.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/engine.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <optional>
#include <span>
#include <string_view>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Queue persistence over a shared SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API QueueStore final : public kanariv::contracts::IQueueStore {
  public:
    explicit QueueStore(std::shared_ptr<SqliteConnection> conn);
    ~QueueStore() override;
    QueueStore(const QueueStore&) = delete;
    QueueStore& operator=(const QueueStore&) = delete;

    bool isOpen() const noexcept override;

    kanariv::utils::Expected<kanariv::types::Queue> getQueue(int64_t qid) override;
    kanariv::utils::Expected<bool> queueExists(int64_t qid) override;
    kanariv::utils::Expected<std::vector<kanariv::types::Queue>> listQueues() override;
    kanariv::utils::Expected<std::size_t> queueCount(int64_t qid) override;
    kanariv::utils::Expected<std::optional<std::size_t>> queueIndexOf(int64_t qid,
                                                                      int64_t trackId) override;
    kanariv::utils::Expected<kanariv::types::TrackRow> queueTrackAt(int64_t qid,
                                                                    int64_t index) override;
    kanariv::utils::Expected<int64_t> createQueue(std::string_view name,
                                                  int64_t library_id = 1) override;
    kanariv::utils::Expected<void> deleteQueue(int64_t qid) override;
    kanariv::utils::Expected<void> setQueueTemp(int64_t qid, bool temp) override;
    kanariv::utils::Expected<void> setQueueRepeat(int64_t qid,
                                                  kanariv::types::RepeatMode mode) override;
    kanariv::utils::Expected<void> queueEnqueueBatch(int64_t qid,
                                                     std::span<const int64_t> tids) override;
    kanariv::utils::Expected<void> queueEnqueue(int64_t qid, int64_t tid,
                                                int64_t index = -1) override;
    kanariv::utils::Expected<void> queueRemove(int64_t qid, int64_t index) override;
    kanariv::utils::Expected<void> queueMove(int64_t qid, std::size_t from,
                                             std::size_t to) override;
    kanariv::utils::Expected<void> queueClear(int64_t qid) override;
    kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>>
    listQueueItems(int64_t qid) override;
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    tracksForQueue(int64_t qid) override;

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
