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
#include <kanariv/types/storage.hpp>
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
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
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
        std::sort(out.begin(), out.end(), [](const auto& a, const auto& b) { return a.id < b.id; });
        return out;
    }

    kanariv::utils::Expected<std::optional<std::size_t>> queueIndexOf(int64_t qid,
                                                                      int64_t trackId) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        const auto& entries = it->second.entries;
        for (std::size_t i = 0; i < entries.size(); ++i) {
            if (entries[i].track_id == trackId)
                return i;
        }
        return std::optional<std::size_t>{std::nullopt};
    }

    kanariv::utils::Expected<std::size_t> queueCount(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        return it->second.entries.size();
    }

    kanariv::utils::Expected<kanariv::types::TrackRow> queueTrackAt(int64_t qid,
                                                                    int64_t index) override {
        std::lock_guard<std::mutex> lk(mtx_);
        if (index < 0)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "negative queue index")};
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        const auto uidx = static_cast<std::size_t>(index);
        if (uidx >= it->second.entries.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue index out of range")};
        const int64_t tid = it->second.entries[uidx].track_id;
        const auto trIt = tracksById_.find(tid);
        if (trIt == tracksById_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "track not found")};
        return trIt->second;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>>
    listQueueItems(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        const auto it = queues_.find(nqid);
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        return it->second.entries;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    tracksForQueue(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        std::vector<kanariv::types::TrackRow> out;
        out.reserve(it->second.entries.size());
        for (const auto& entry : it->second.entries) {
            if (auto tr = tracksById_.find(entry.track_id); tr != tracksById_.end())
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
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        return {};
    }

    kanariv::utils::Expected<void> setQueueTemp(int64_t qid, bool temp) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        it->second.meta.temp = temp;
        return {};
    }

    kanariv::utils::Expected<void> setQueueRepeat(int64_t qid,
                                                  kanariv::types::RepeatMode mode) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        it->second.meta.repeat_mode = mode;
        it->second.state.repeat_mode = mode;
        return {};
    }

    kanariv::utils::Expected<void> queueEnqueueBatch(int64_t qid,
                                                     std::span<const int64_t> tids) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        const auto it = queues_.find(nqid);
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        const auto now = kanariv::utils::unixMillis();
        for (int64_t tid : tids) {
            kanariv::types::QueueItem qi{};
            qi.id = nextEntryId_++;
            qi.queue_id = nqid;
            qi.track_id = tid;
            qi.position = qi.id;
            qi.added = now;
            it->second.entries.push_back(qi);
        }
        return {};
    }

    kanariv::utils::Expected<void> queueEnqueue(int64_t qid, int64_t tid,
                                                int64_t index = -1) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        const auto it = queues_.find(nqid);
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        auto& entries = it->second.entries;
        kanariv::types::QueueItem qi{};
        qi.id = nextEntryId_++;
        qi.queue_id = nqid;
        qi.track_id = tid;
        qi.position = qi.id;
        qi.added = kanariv::utils::unixMillis();
        if (index < 0 || static_cast<std::size_t>(index) == entries.size()) {
            entries.push_back(qi);
            return {};
        }
        if (static_cast<std::size_t>(index) > entries.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue index out of range")};
        entries.insert(entries.begin() + static_cast<std::ptrdiff_t>(index), qi);
        return {};
    }

    kanariv::utils::Expected<void> queueRemove(int64_t qid, int64_t index) override {
        std::lock_guard<std::mutex> lk(mtx_);
        if (index < 0)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "negative queue index")};
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        auto& entries = it->second.entries;
        const auto uidx = static_cast<std::size_t>(index);
        if (uidx >= entries.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue index out of range")};
        entries.erase(entries.begin() + static_cast<std::ptrdiff_t>(uidx));
        return {};
    }

    kanariv::utils::Expected<void> queueMove(int64_t qid, std::size_t from,
                                             std::size_t to) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        auto& entries = it->second.entries;
        if (from >= entries.size() || to >= entries.size())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue move index out of range")};
        if (from == to)
            return {};
        const auto item = entries[from];
        entries.erase(entries.begin() + static_cast<std::ptrdiff_t>(from));
        entries.insert(entries.begin() + static_cast<std::ptrdiff_t>(to), item);
        return {};
    }

    kanariv::utils::Expected<void> queueClear(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        it->second.entries.clear();
        return {};
    }

    kanariv::utils::Expected<kanariv::types::QueuePlaybackState>
    getQueueState(int64_t qid) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        return it->second.state;
    }

    kanariv::utils::Expected<void>
    saveQueueState(int64_t qid, const kanariv::types::QueuePlaybackState& state) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        it->second.state = state;
        it->second.meta.repeat_mode = state.repeat_mode;
        return {};
    }

    kanariv::utils::Expected<kanariv::types::QueueItem> getQueueEntry(int64_t qid,
                                                                      int64_t entryId) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        for (const auto& e : it->second.entries) {
            if (e.id == entryId)
                return e;
        }
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "queue entry not found")};
    }

    kanariv::utils::Expected<kanariv::types::TrackRow> getTrackForEntry(int64_t qid,
                                                                        int64_t entryId) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        for (const auto& e : it->second.entries) {
            if (e.id == entryId) {
                const auto tr = tracksById_.find(e.track_id);
                if (tr == tracksById_.end())
                    return std::unexpected{kanariv::utils::makeError(
                        kanariv::utils::StatusCode::NotFound, "track not found")};
                return tr->second;
            }
        }
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "queue entry not found")};
    }

    kanariv::utils::Expected<std::vector<int64_t>>
    commitQueueInsert(int64_t qid, std::span<const int64_t> tids, int64_t originalIndex,
                      const InsertStateBuilder& buildState = {}) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        const auto it = queues_.find(nqid);
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        auto entriesCopy = it->second.entries;
        std::size_t insIdx = entriesCopy.size();
        if (originalIndex >= 0) {
            if (static_cast<std::size_t>(originalIndex) > entriesCopy.size())
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "queue insertion index past end")};
            insIdx = static_cast<std::size_t>(originalIndex);
        } else if (originalIndex < -1) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "queue insertion index below -1")};
        }
        std::vector<int64_t> newIds;
        newIds.reserve(tids.size());
        const auto now = kanariv::utils::unixMillis();
        for (int64_t tid : tids) {
            if (tid == 0)
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "invalid track id")};
            kanariv::types::QueueItem qi{};
            qi.id = nextEntryId_++;
            qi.queue_id = nqid;
            qi.track_id = tid;
            qi.position = qi.id;
            qi.added = now;
            newIds.push_back(qi.id);
            entriesCopy.insert(entriesCopy.begin() + static_cast<std::ptrdiff_t>(insIdx++), qi);
        }
        auto nextState = it->second.state;
        if (buildState) {
            auto stRes = buildState(newIds);
            if (!stRes)
                return std::unexpected{stRes.error()};
            nextState = *stRes;
        }
        it->second.entries = std::move(entriesCopy);
        it->second.state = std::move(nextState);
        it->second.meta.repeat_mode = it->second.state.repeat_mode;
        return newIds;
    }

    kanariv::utils::Expected<void>
    moveQueueEntry(int64_t qid, int64_t entryId, std::size_t toOriginalIndex,
                   bool moveInOriginalOrder,
                   const kanariv::types::QueuePlaybackState& state) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        if (moveInOriginalOrder) {
            auto& entries = it->second.entries;
            std::optional<std::size_t> from;
            for (std::size_t i = 0; i < entries.size(); ++i) {
                if (entries[i].id == entryId) {
                    from = i;
                    break;
                }
            }
            if (!from)
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::NotFound, "queue entry not found")};
            if (toOriginalIndex >= entries.size())
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "queue move index out of range")};
            if (*from != toOriginalIndex) {
                auto moved = entries[*from];
                entries.erase(entries.begin() + static_cast<std::ptrdiff_t>(*from));
                entries.insert(entries.begin() + static_cast<std::ptrdiff_t>(toOriginalIndex),
                               moved);
            }
        }
        it->second.state = state;
        it->second.meta.repeat_mode = state.repeat_mode;
        return {};
    }

    kanariv::utils::Expected<void>
    removeQueueEntry(int64_t qid, int64_t entryId,
                     const kanariv::types::QueuePlaybackState& state) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        auto& entries = it->second.entries;
        const auto found = std::find_if(entries.begin(), entries.end(),
                                        [entryId](const auto& e) { return e.id == entryId; });
        if (found == entries.end())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                             "queue entry not found")};
        entries.erase(found);
        it->second.state = state;
        it->second.meta.repeat_mode = state.repeat_mode;
        return {};
    }

    kanariv::utils::Expected<void>
    clearQueueEntries(int64_t qid, const kanariv::types::QueuePlaybackState& state) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const auto it = queues_.find(norm(qid));
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        it->second.entries.clear();
        it->second.state = state;
        it->second.meta.repeat_mode = state.repeat_mode;
        return {};
    }

    kanariv::utils::Expected<std::vector<int64_t>>
    replaceQueueEntries(int64_t qid, std::span<const int64_t> tids,
                        const kanariv::types::QueuePlaybackState& state) override {
        std::lock_guard<std::mutex> lk(mtx_);
        const int64_t nqid = norm(qid);
        const auto it = queues_.find(nqid);
        if (it == queues_.end())
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};
        std::vector<kanariv::types::QueueItem> entries;
        std::vector<int64_t> newIds;
        entries.reserve(tids.size());
        newIds.reserve(tids.size());
        const auto now = kanariv::utils::unixMillis();
        for (int64_t tid : tids) {
            if (tid == 0)
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "invalid track id")};
            kanariv::types::QueueItem qi{};
            qi.id = nextEntryId_++;
            qi.queue_id = nqid;
            qi.track_id = tid;
            qi.position = qi.id;
            qi.added = now;
            newIds.push_back(qi.id);
            entries.push_back(qi);
        }
        it->second.entries = std::move(entries);
        it->second.state = state;
        it->second.meta.repeat_mode = state.repeat_mode;
        return newIds;
    }

  private:
    struct QueueData {
        kanariv::types::Queue meta;
        kanariv::types::QueuePlaybackState state;
        std::vector<kanariv::types::QueueItem> entries;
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
    int64_t nextEntryId_{1};
};

} // namespace kanariv::service::detail
