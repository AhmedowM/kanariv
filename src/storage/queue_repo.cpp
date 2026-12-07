/**
 * @file queue_repo.cpp
 * @brief Queue facade over the position-based queue helpers.
 * @ingroup kanariv_storage
 */

#include <cstddef>
#include <cstdint>
#include <storage/queue.hpp>
#include <storage/transaction.hpp>
#include <expected>
#include <kanariv/storage/storage.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/utils/error.hpp>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "storage_impl.hpp"

namespace kanariv::storage {

QueueStore::QueueStore(std::shared_ptr<SqliteConnection> conn) : conn_(std::move(conn)) {}
QueueStore::~QueueStore() = default;

bool QueueStore::isOpen() const noexcept {
    return conn_ && conn_->handle() != nullptr;
}

kanariv::utils::Expected<void> QueueStore::queueEnqueueBatch(int64_t qid,
                                                           std::span<const int64_t> tids) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    auto txRes = kanariv::storage::DbTransaction::begin(conn_->db_.get());
    if (!txRes)
        return std::unexpected{txRes.error()};
    auto tx = std::move(*txRes);
    if (auto r = kanariv::storage::queueEnqueueBatchLocked(conn_->db_.get(), qid, tids); !r)
        return std::unexpected{r.error()};
    return tx.commit();
}

kanariv::utils::Expected<void> QueueStore::queueEnqueue(int64_t qid, int64_t tid, int64_t index) {
    std::unique_lock lk{conn_->dbMutex_};
    return conn_->queueEnqueueLocked(qid, tid, index);
}

kanariv::utils::Expected<void> SqliteConnection::queueEnqueueLocked(int64_t qid, int64_t tid,
                                                                  int64_t index) {
    return kanariv::storage::queueEnqueueLocked(db_.get(), qid, tid, index);
}

kanariv::utils::Expected<void> QueueStore::queueRemove(int64_t qid, int64_t index) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::queueRemoveLocked(conn_->db_.get(), qid, index);
}

kanariv::utils::Expected<void> QueueStore::queueMove(int64_t qid, std::size_t from, std::size_t to) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    auto txRes = kanariv::storage::DbTransaction::begin(conn_->db_.get());
    if (!txRes)
        return std::unexpected{txRes.error()};
    auto tx = std::move(*txRes);
    auto moved = kanariv::storage::queueMoveLocked(conn_->db_.get(), qid, from, to);
    if (!moved)
        return std::unexpected{moved.error()};
    return tx.commit();
}

kanariv::utils::Expected<void> QueueStore::queueClear(int64_t qid) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::queueClearLocked(conn_->db_.get(), qid);
}

kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>>
QueueStore::listQueueItems(int64_t qid) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::queueListLocked(conn_->db_.get(), qid);
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
QueueStore::tracksForQueue(int64_t qid) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::queueTracksLocked(conn_->db_.get(), qid);
}

kanariv::utils::Expected<kanariv::types::Queue> QueueStore::getQueue(int64_t qid) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::getQueueLocked(conn_->db_.get(), qid);
}

kanariv::utils::Expected<std::vector<kanariv::types::Queue>> QueueStore::listQueues() {
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::listQueuesLocked(conn_->db_.get());
}

kanariv::utils::Expected<int64_t> QueueStore::createQueue(std::string_view name, int64_t library_id) {
    if (name.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::createQueueLocked(conn_->db_.get(), name, library_id);
}

kanariv::utils::Expected<void> QueueStore::deleteQueue(int64_t qid) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::deleteQueueLocked(conn_->db_.get(), qid);
}

kanariv::utils::Expected<void> QueueStore::setQueueRepeat(int64_t qid,
                                                        kanariv::types::RepeatMode mode) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::setQueueRepeatLocked(conn_->db_.get(), qid, static_cast<int>(mode));
}

kanariv::utils::Expected<void> QueueStore::setQueueTemp(int64_t qid, bool temp) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    return kanariv::storage::setQueueTempLocked(conn_->db_.get(), qid, temp);
}

kanariv::utils::Expected<std::size_t> QueueStore::queueCount(int64_t qid) {
    qid = kanariv::storage::normalizeQueueId(qid);
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    return conn_->queueCountLocked(qid);
}

std::size_t SqliteConnection::queueCountLocked(int64_t qid) {
    return kanariv::storage::queueCountLocked(db_.get(), qid);
}

kanariv::utils::Expected<std::optional<size_t>> QueueStore::queueIndexOf(int64_t qid,
                                                                       int64_t trackId) {
    qid = kanariv::storage::normalizeQueueId(qid);
    if (trackId == 0)
        return std::nullopt;
    std::unique_lock lk{conn_->dbMutex_};
    if (!conn_->db_)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
    return kanariv::storage::queueIndexOfLocked(conn_->db_.get(), qid, trackId);
}
} // namespace kanariv::storage
