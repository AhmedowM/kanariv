#pragma once

/**
 * @file memory_queue.hpp
 * @brief In-memory queue and no-op state store for DB-less minimal playback.
 * @ingroup kanariv_service
 */

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <kanariv/contracts/playback_state_store.hpp>
#include <kanariv/contracts/queue_store.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/types/engine.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/time.hpp>
#include <mutex>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

namespace kanariv::service::detail {

class NullPlaybackStateStore final : public kanariv::contracts::IPlaybackStateStore {
  public:
    bool isOpen() const noexcept override {
        return true;
    }
    kanariv::utils::Expected<kanariv::types::EngineState> load() override {
        return kanariv::types::EngineState{};
    }
    kanariv::utils::Expected<void> save(const kanariv::types::EngineState&) override {
        return {};
    }
};

class MemoryQueueStore final : public kanariv::contracts::IQueueStore {
  public:
    MemoryQueueStore() {
        QueueData def;
        def.meta.id = 1;
        def.meta.name = "default";
        def.meta.library_id = 1;
        queues_.emplace(1, std::move(def));
    }

    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::types::TrackRow registerEphemeralTrack(kanariv::types::TrackRow row) {
        std::lock_guard<std::mutex> lk(mtx_);
        if (!row.path.empty()) {
            if (auto it = idByPath_.find(row.path); it != idByPath_.end()) {
                if (auto tr = tracksById_.find(it->second); tr != tracksById_.end())
                    return tr->second;
            }
        }
        const int64_t id = nextTrackId_--;
        row.id = id;
        if (!row.path.empty())
            idByPath_[row.path] = id;
        tracksById_[id] = row;
        return row;
    }

    std::optional<kanariv::types::TrackRow> findTrack(int64_t tid) const {
        std::lock_guard<std::mutex> lk(mtx_);
        auto it = tracksById_.find(tid);
        if (it == tracksById_.end())
            return std::nullopt;
        return it->second;
    }

    kanariv::utils::Expected<kanariv::types::Queue> getQueue(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        return it->second.meta;
    }

    kanariv::utils::Expected<bool> queueExists(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        return queues_.contains(norm(qid));
    }

    kanariv::utils::Expected<std::vector<kanariv::types::Queue>> listQueues() override {
        std::lock_guard<std::mutex> lk(mtx_);
        std::vector<kanariv::types::Queue> out;
        out.reserve(queues_.size());
        for (const auto& [id, q] : queues_) {
            (void)id;
            out.push_back(q.meta);
        }
        std::sort(out.begin(), out.end(),
                  [](const auto& a, const auto& b) { return a.id < b.id; });
        return out;
    }

    kanariv::utils::Expected<std::size_t> queueCount(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        return it->second.trackIds.size();
    }

    kanariv::utils::Expected<std::optional<std::size_t>> queueIndexOf(int64_t qid,
                                                                      int64_t trackId) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        const auto& ids = it->second.trackIds;
        for (std::size_t i = 0; i < ids.size(); ++i) {
            if (ids[i] == trackId)
                return i;
        }
        return std::optional<std::size_t>{std::nullopt};
    }

    kanariv::utils::Expected<kanariv::types::TrackRow> queueTrackAt(int64_t qid,
                                                                    int64_t index) override {
        std::lock_guard<std::mutex> lk(mtx_);
        if (index < 0)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "negative queue index")};
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        const auto uidx = static_cast<std::size_t>(index);
        if (uidx >= it->second.trackIds.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue index out of range")};
        const int64_t tid = it->second.trackIds[uidx];
        const auto trIt = tracksById_.find(tid);
        if (trIt == tracksById_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "track not found")};
        return trIt->second;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>>
    listQueueItems(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        const auto it = queues_.find(nqid);
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        std::vector<kanariv::types::QueueItem> out;
        out.reserve(it->second.trackIds.size());
        for (std::size_t i = 0; i < it->second.trackIds.size(); ++i) {
            kanariv::types::QueueItem qi{};
            qi.id = static_cast<int64_t>(i + 1);
            qi.queue_id = nqid;
            qi.track_id = it->second.trackIds[i];
            qi.position = static_cast<int64_t>(i + 1);
            out.push_back(qi);
        }
        return out;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    tracksForQueue(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        std::vector<kanariv::types::TrackRow> out;
        out.reserve(it->second.trackIds.size());
        for (int64_t tid : it->second.trackIds) {
            if (auto tr = tracksById_.find(tid); tr != tracksById_.end())
                out.push_back(tr->second);
        }
        return out;
    }

    kanariv::utils::Expected<int64_t> createQueue(std::string_view name,
                                                  int64_t library_id = 1) override {
        if (name.empty())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "empty queue name")};
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t id = nextQueueId_++;
        QueueData q;
        q.meta.id = id;
        q.meta.name = std::string(name);
        q.meta.library_id = library_id;
        queues_.emplace(id, std::move(q));
        return id;
    }

    kanariv::utils::Expected<void> deleteQueue(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        if (!queues_.erase(nqid))
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        return {};
    }

    kanariv::utils::Expected<void> setQueueTemp(int64_t qid, bool temp) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        it->second.meta.temp = temp;
        return {};
    }

    kanariv::utils::Expected<void> setQueueRepeat(int64_t qid,
                                                  kanariv::types::RepeatMode mode) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        it->second.meta.repeat_mode = mode;
        return {};
    }

    kanariv::utils::Expected<void> queueEnqueueBatch(int64_t qid,
                                                     std::span<const int64_t> tids) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        it->second.trackIds.insert(it->second.trackIds.end(), tids.begin(), tids.end());
        return {};
    }

    kanariv::utils::Expected<void> queueEnqueue(int64_t qid, int64_t tid,
                                                int64_t index = -1) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        auto& ids = it->second.trackIds;
        if (index < 0 || static_cast<std::size_t>(index) == ids.size()) {
            ids.push_back(tid);
            return {};
        }
        if (static_cast<std::size_t>(index) > ids.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue index out of range")};
        ids.insert(ids.begin() + static_cast<std::ptrdiff_t>(index), tid);
        return {};
    }

    kanariv::utils::Expected<void> queueRemove(int64_t qid, int64_t index) override {
        std::lock_guard<std::mutex> lk(mtx_);
        if (index < 0)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "negative queue index")};
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        auto& ids = it->second.trackIds;
        const auto uidx = static_cast<std::size_t>(index);
        if (uidx >= ids.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue index out of range")};
        ids.erase(ids.begin() + static_cast<std::ptrdiff_t>(uidx));
        return {};
    }

    kanariv::utils::Expected<void> queueMove(int64_t qid, std::size_t from,
                                             std::size_t to) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        auto& ids = it->second.trackIds;
        if (from >= ids.size() || to >= ids.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue move index out of range")};
        if (from == to)
            return {};
        const int64_t tid = ids[from];
        ids.erase(ids.begin() + static_cast<std::ptrdiff_t>(from));
        ids.insert(ids.begin() + static_cast<std::ptrdiff_t>(to), tid);
        return {};
    }

    kanariv::utils::Expected<void> queueClear(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue not found")};
        it->second.trackIds.clear();
        return {};
    }

  private:
    struct QueueData {
        kanariv::types::Queue meta;
        std::vector<int64_t> trackIds;
    };

    static constexpr int64_t norm(int64_t qid) noexcept {
        return qid == 0 ? 1 : qid;
    }

    mutable std::mutex mtx_;
    std::unordered_map<int64_t, kanariv::types::TrackRow> tracksById_;
    std::unordered_map<std::string, int64_t> idByPath_;
    std::unordered_map<int64_t, QueueData> queues_;
    int64_t nextTrackId_{-1};
    int64_t nextQueueId_{2};
};

} // namespace kanariv::service::detail
