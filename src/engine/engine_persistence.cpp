#include <algorithm>
#include <expected>
#include <kanariv/contracts/storage.hpp>
#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif
#include <kanariv/fwd.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/types/engine.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <mutex>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "engine_impl.hpp"

namespace kanariv::engine {

Engine::ExpectedVoid Engine::Impl::attachStorage(kanariv::contracts::Storage storage) {
    if (!storage.hasQueues() || !storage.queues->isOpen())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "null queue store"));
    std::lock_guard<detail::QueueLock> qlk(queueMutex_);
    storage_ = std::move(storage);
    storageReady_.store(true, std::memory_order_release);
    if (auto ec = loadState())
        return std::unexpected(*ec);
    return {};
}

kanariv::utils::Expected<kanariv::types::LibraryStats> Engine::Impl::stats() {
#ifdef KANARIV_ENABLE_DATABASE
    if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get()))
        return db->library().libraryStats();
#endif
    return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
}

kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>>
Engine::Impl::listHistory(int limit) {
#ifdef KANARIV_ENABLE_DATABASE
    if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get()))
        return db->history().listHistory(limit);
#else
    (void)limit;
#endif
    return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
}

kanariv::utils::Expected<void> Engine::Impl::clearHistory() {
#ifdef KANARIV_ENABLE_DATABASE
    if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get()))
        return db->history().clearHistory();
#endif
    return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
}

std::optional<kanariv::utils::Error> Engine::Impl::loadState() {
    if (!hasDb())
        return kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "no db");
    std::optional<kanariv::types::EngineState> loaded;
    if (storage_.state) {
        auto res = storage_.state->load();
        if (!res)
            return res.error();
        loaded = *res;
    } else {
        loaded = kanariv::types::EngineState{};
    }
    state_.volume.store(loaded->volume, std::memory_order_relaxed);
    state_.preMuteVolume.store(loaded->pre_mute_volume, std::memory_order_relaxed);
    volume_.store(loaded->volume, std::memory_order_relaxed);
    preMute_.store(loaded->pre_mute_volume, std::memory_order_relaxed);
    if (pipeline_)
        pipeline_->setVolume(loaded->volume);

    int64_t qid = kanariv::types::defaultQueueId;
    if (const auto queues = storage_.queues->listQueues(); queues) {
        for (const auto& q : *queues) {
            if (q.name == loaded->queue_name) {
                qid = q.id;
                break;
            }
        }
    }
    auto queueExists = storage_.queues->queueExists(qid);
    if (!queueExists || !*queueExists)
        qid = kanariv::types::defaultQueueId;

    auto qstate = storage_.queues->getQueueState(qid);
    if (!qstate)
        return qstate.error();

    queue_.queue_id.store(qid, std::memory_order_relaxed);
    queue_.playback = std::move(*qstate);
    queue_.playingEntryDetached = false;
    queue_.preparedPosition = kanariv::types::TrackPosition::SavedPosition;
    queue_.shuffle.store(queue_.playback.shuffle_enabled, std::memory_order_relaxed);
    queue_.repeat.store(queue_.playback.repeat_mode, std::memory_order_relaxed);

    state_.activeQueueId.store(qid, std::memory_order_relaxed);
    state_.shuffleEnabled.store(queue_.playback.shuffle_enabled ? 1 : 0, std::memory_order_relaxed);
    state_.repeatMode.store(queue_.playback.repeat_mode, std::memory_order_relaxed);
    state_.positionMs.store(queue_.playback.position_ms, std::memory_order_relaxed);

    int64_t trackId = 0;
    std::string trackPath;
    if (queue_.playback.current_entry_id > 0) {
        if (auto tr = storage_.queues->getTrackForEntry(qid, queue_.playback.current_entry_id);
            tr) {
            trackId = tr->id;
            trackPath = tr->path;
        } else if (tr.error().code == kanariv::utils::StatusCode::NotFound) {
            queue_.playback.current_entry_id = 0;
            queue_.playback.position_ms = 0;
            state_.positionMs.store(0, std::memory_order_relaxed);
        }
    }
    state_.currentTrackId.store(trackId, std::memory_order_release);
    state_.currentPath = std::move(trackPath);
    return std::nullopt;
}

kanariv::utils::Expected<void>
Engine::Impl::saveStateLocked(std::optional<int64_t> livePositionMs) {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "no db"));

    const int64_t rawQid = queue_.queue_id.load(std::memory_order_relaxed);
    const int64_t qid = rawQid != 0 ? rawQid : kanariv::types::defaultQueueId;

    if (!queue_.playingEntryDetached) {
        int64_t posMs = 0;
        if (livePositionMs) {
            posMs = *livePositionMs;
        } else {
            std::lock_guard<std::mutex> lk(decodeMtx_);
            posMs = hasCurrent_.load(std::memory_order_acquire)
                        ? static_cast<int64_t>(currentPositionLocked() * 1000.0)
                        : queue_.playback.position_ms;
        }
        queue_.playback.position_ms = std::max<int64_t>(0, posMs);
    }

    if (auto qr = storage_.queues->saveQueueState(qid, queue_.playback); !qr)
        return qr;

    state_.positionMs.store(queue_.playback.position_ms, std::memory_order_relaxed);
    state_.shuffleEnabled.store(queue_.playback.shuffle_enabled ? 1 : 0, std::memory_order_relaxed);
    state_.repeatMode.store(queue_.playback.repeat_mode, std::memory_order_relaxed);
    state_.activeQueueId.store(qid, std::memory_order_relaxed);

    if (storage_.state) {
        kanariv::types::EngineState persisted;
        persisted.queue_name = "default";
        if (auto queue = storage_.queues->getQueue(qid); queue && !queue->name.empty())
            persisted.queue_name = queue->name;
        persisted.volume = volume_.load(std::memory_order_relaxed);
        persisted.pre_mute_volume = preMute_.load(std::memory_order_relaxed);
        if (auto sr = storage_.state->save(persisted); !sr)
            return sr;
    }
    return {};
}

void Engine::Impl::saveStateBestEffort(std::optional<int64_t> livePositionMs) {
    if (auto r = saveStateLocked(livePositionMs); !r && cfg_.logger)
        cfg_.logger->warn("state persist failed: {}", r.error());
}

} // namespace kanariv::engine
