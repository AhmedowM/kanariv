#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <engine/history.hpp>
#include <engine/queue_next.hpp>
#include <engine/shuffle.hpp>
#include <expected>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <mutex>
#include <optional>
#include <random>
#include <span>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#include "engine_impl.hpp"

namespace kanariv::engine {

namespace detail {

void shufflePerm(std::vector<int64_t>& perm, std::mt19937& rng) {
    std::ranges::shuffle(perm, rng);
}

void shufflePerm(std::vector<int64_t>& perm) {
    std::random_device rd;
    std::mt19937 gen(rd());
    shufflePerm(perm, gen);
}

static void shuffleSpanRandom(std::span<int64_t> span) {
    if (span.size() <= 1)
        return;
    std::random_device rd;
    std::mt19937 gen(rd());
    std::ranges::shuffle(span, gen);
}

} // namespace detail

namespace {

constexpr int64_t normalizeQid(int64_t qid) noexcept {
    return qid == 0 ? kanariv::types::defaultQueueId : qid;
}

kanariv::utils::Expected<std::vector<int64_t>>
loadOriginalEntryIds(kanariv::contracts::IQueueStore& queues, int64_t qid) {
    auto items = queues.listQueueItems(qid);
    if (!items)
        return std::unexpected{items.error()};
    std::vector<int64_t> ids;
    ids.reserve(items->size());
    for (const auto& it : *items)
        ids.push_back(it.id);
    return ids;
}

std::optional<int64_t> nextRemainingEntryId(std::span<const int64_t> playbackOrder,
                                            int64_t removedEntryId) {
    for (std::size_t i = 0; i < playbackOrder.size(); ++i) {
        if (playbackOrder[i] != removedEntryId)
            continue;
        if (i + 1 < playbackOrder.size())
            return playbackOrder[i + 1];
        if (i > 0)
            return playbackOrder[0];
        return std::nullopt;
    }
    return playbackOrder.empty() ? std::nullopt : std::optional<int64_t>{playbackOrder[0]};
}

} // namespace

// ---------------------------------------------------------------------------
// QueueManager forwarding surface
// ---------------------------------------------------------------------------

kanariv::utils::Expected<std::vector<kanariv::types::QueueSummary>>
QueueManager::listQueues() const {
    return engine_.impl_->listQueues();
}

kanariv::utils::Expected<kanariv::types::QueueSnapshot>
QueueManager::inspectQueue(int64_t qid) const {
    return engine_.impl_->inspectQueue(qid);
}

int64_t QueueManager::activeQueueId() const noexcept {
    return engine_.impl_->activeQueueId();
}

bool QueueManager::activeShuffle() const noexcept {
    return engine_.impl_->shuffle();
}

kanariv::types::RepeatMode QueueManager::activeRepeat() const noexcept {
    return engine_.impl_->repeat();
}

kanariv::utils::Expected<int64_t>
QueueManager::createQueue(std::string_view name, bool temporary, kanariv::types::RepeatMode repeat,
                          kanariv::types::ShuffleCyclePolicy cyclePolicy) {
    return engine_.impl_->createQueue(name, temporary, repeat, cyclePolicy);
}

QueueManager::ExpectedVoid QueueManager::deleteQueue(int64_t qid) {
    return engine_.impl_->deleteQueue(qid);
}

QueueManager::ExpectedVoid QueueManager::activateQueue(int64_t qid,
                                                       kanariv::types::TrackPosition position) {
    return engine_.impl_->activateQueue(qid, position);
}

kanariv::utils::Expected<int64_t>
QueueManager::insertTrack(int64_t qid, int64_t trackId, kanariv::types::QueueInsertTarget target,
                          std::optional<std::size_t> position) {
    const int64_t tids[1] = {trackId};
    auto res = engine_.impl_->insertQueueEntries(qid, tids, target, position);
    if (!res)
        return std::unexpected{res.error()};
    if (res->empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         "insert produced no entry id")};
    return (*res)[0];
}

kanariv::utils::Expected<std::vector<int64_t>>
QueueManager::insertTracks(int64_t qid, std::span<const int64_t> trackIds,
                           kanariv::types::QueueInsertTarget target,
                           std::optional<std::size_t> position) {
    return engine_.impl_->insertQueueEntries(qid, trackIds, target, position);
}

QueueManager::ExpectedVoid QueueManager::moveEntry(int64_t qid, int64_t entryId,
                                                   kanariv::types::QueueInsertTarget target,
                                                   std::optional<std::size_t> position) {
    return engine_.impl_->moveQueueEntry(qid, entryId, target, position);
}

QueueManager::ExpectedVoid QueueManager::removeEntry(int64_t qid, int64_t entryId,
                                                     kanariv::types::PlayingEntryPolicy policy) {
    return engine_.impl_->removeQueueEntry(qid, entryId, policy);
}

QueueManager::ExpectedVoid QueueManager::clearEntries(int64_t qid,
                                                      kanariv::types::PlayingEntryPolicy policy) {
    return engine_.impl_->clearQueue(qid, policy);
}

QueueManager::ExpectedVoid QueueManager::replaceEntries(int64_t qid,
                                                        std::span<const int64_t> trackIds,
                                                        kanariv::types::PlayingEntryPolicy policy) {
    return engine_.impl_->replaceQueueEntries(qid, trackIds, policy);
}

QueueManager::ExpectedVoid QueueManager::setShuffle(int64_t qid, bool enabled,
                                                    kanariv::types::ShuffleMode mode) {
    return engine_.impl_->setQueueShuffle(qid, enabled, mode);
}

QueueManager::ExpectedVoid
QueueManager::setShuffleCyclePolicy(int64_t qid, kanariv::types::ShuffleCyclePolicy policy) {
    return engine_.impl_->setQueueShuffleCyclePolicy(qid, policy);
}

QueueManager::ExpectedVoid QueueManager::setRepeat(int64_t qid, kanariv::types::RepeatMode mode) {
    return engine_.impl_->setQueueRepeat(qid, mode);
}

// ---------------------------------------------------------------------------
// Engine::Impl QueueManager backend
// ---------------------------------------------------------------------------

int64_t Engine::Impl::activeQueueId() const noexcept {
    const int64_t qid = queue_.queue_id.load(std::memory_order_acquire);
    return qid ? qid : kanariv::types::defaultQueueId;
}

kanariv::utils::Expected<std::vector<kanariv::types::QueueSummary>>
Engine::Impl::listQueues() const {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    auto qlk = const_cast<Engine::Impl*>(this)->tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("listQueues", "busy");
    auto qs = storage_.queues->listQueues();
    if (!qs)
        return std::unexpected{qs.error()};
    const int64_t active = activeQueueId();
    std::vector<kanariv::types::QueueSummary> out;
    out.reserve(qs->size());
    for (const auto& q : *qs) {
        auto cnt = storage_.queues->queueCount(q.id);
        if (!cnt)
            return std::unexpected{cnt.error()};
        kanariv::types::QueuePlaybackState st;
        if (q.id == active) {
            st = queue_.playback;
        } else {
            auto qst = storage_.queues->getQueueState(q.id);
            if (!qst)
                return std::unexpected{qst.error()};
            st = std::move(*qst);
        }
        kanariv::types::QueueSummary summary;
        summary.queue = q;
        summary.entry_count = *cnt;
        summary.is_active = (q.id == active);
        summary.state = std::move(st);
        out.push_back(std::move(summary));
    }
    return out;
}

kanariv::utils::Expected<kanariv::types::QueueSnapshot>
Engine::Impl::inspectQueue(int64_t qid) const {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = const_cast<Engine::Impl*>(this)->tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("inspectQueue", "busy");
    auto q = storage_.queues->getQueue(qid);
    if (!q)
        return std::unexpected{q.error()};
    auto items = storage_.queues->listQueueItems(qid);
    if (!items)
        return std::unexpected{items.error()};
    auto tracks = storage_.queues->tracksForQueue(qid);
    if (!tracks)
        return std::unexpected{tracks.error()};
    const int64_t active = activeQueueId();
    kanariv::types::QueuePlaybackState st;
    if (qid == active) {
        st = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        st = std::move(*qst);
    }
    std::vector<int64_t> originalIds;
    originalIds.reserve(items->size());
    for (const auto& it : *items)
        originalIds.push_back(it.id);

    kanariv::types::QueueSnapshot snap;
    snap.queue = std::move(*q);
    snap.is_active = (qid == active);
    snap.playback_order = detail::resolvePlaybackOrder(originalIds, st);
    snap.state = std::move(st);
    snap.entries = std::move(*items);
    snap.tracks = std::move(*tracks);
    return snap;
}

kanariv::utils::Expected<int64_t>
Engine::Impl::createQueue(std::string_view name, bool temporary, kanariv::types::RepeatMode repeat,
                          kanariv::types::ShuffleCyclePolicy cyclePolicy) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("createQueue", "busy");
    auto id = storage_.queues->createQueue(name);
    if (!id)
        return std::unexpected{id.error()};
    if (temporary) {
        if (auto tr = storage_.queues->setQueueTemp(*id, true); !tr)
            return std::unexpected{tr.error()};
    }
    if (repeat != kanariv::types::RepeatMode::Off ||
        cyclePolicy != kanariv::types::ShuffleCyclePolicy::Reshuffle) {
        kanariv::types::QueuePlaybackState st;
        st.repeat_mode = repeat;
        st.shuffle_cycle_policy = cyclePolicy;
        if (auto sr = storage_.queues->saveQueueState(*id, st); !sr)
            return std::unexpected{sr.error()};
    }
    return *id;
}

Engine::ExpectedVoid Engine::Impl::deleteQueue(int64_t qid) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("deleteQueue", "busy");
    if (qid == activeQueueId())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "cannot delete the active queue")};
    auto r = storage_.queues->deleteQueue(qid);
    if (!r)
        return std::unexpected{r.error()};
    return {};
}

Engine::ExpectedVoid Engine::Impl::activateQueue(int64_t qid,
                                                 kanariv::types::TrackPosition position) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("activateQueue", "busy");

    auto exists = storage_.queues->queueExists(qid);
    if (!exists)
        return std::unexpected{exists.error()};
    if (!*exists)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "queue not found")};

    const int64_t prevQid = activeQueueId();
    if (prevQid == qid) {
        if (playbackState_.load(std::memory_order_acquire) !=
            kanariv::types::PlaybackState::Stopped) {
            // Save live position if active, then stop so next play() respects `position`.
            if (!queue_.playingEntryDetached) {
                std::lock_guard<std::mutex> lk(decodeMtx_);
                if (hasCurrent_.load(std::memory_order_acquire))
                    queue_.playback.position_ms = std::max<int64_t>(
                        0, static_cast<int64_t>(currentPositionLocked() * 1000.0));
            }
            stopPlaybackResourcesLocked(false);
            if (auto sr = storage_.queues->saveQueueState(qid, queue_.playback); !sr)
                return sr;
        }
        queue_.preparedPosition = position;
        if (position == kanariv::types::TrackPosition::TrackStart) {
            state_.positionMs.store(0, std::memory_order_relaxed);
        } else {
            state_.positionMs.store(queue_.playback.position_ms, std::memory_order_relaxed);
        }
        return {};
    }

    auto incomingState = storage_.queues->getQueueState(qid);
    if (!incomingState)
        return std::unexpected{incomingState.error()};

    // Persist outgoing queue's live position before stopping playback.
    if (!queue_.playingEntryDetached) {
        int64_t posMs = queue_.playback.position_ms;
        if (playbackState_.load(std::memory_order_acquire) !=
            kanariv::types::PlaybackState::Stopped) {
            std::lock_guard<std::mutex> lk(decodeMtx_);
            if (hasCurrent_.load(std::memory_order_acquire))
                posMs =
                    std::max<int64_t>(0, static_cast<int64_t>(currentPositionLocked() * 1000.0));
        }
        queue_.playback.position_ms = posMs;
    }
    if (auto sr = storage_.queues->saveQueueState(prevQid, queue_.playback); !sr)
        return sr;

    stopPlaybackResourcesLocked(false);

    queue_.queue_id.store(qid, std::memory_order_relaxed);
    queue_.playback = std::move(*incomingState);
    queue_.playingEntryDetached = false;
    queue_.preparedPosition = position;
    queue_.shuffle.store(queue_.playback.shuffle_enabled, std::memory_order_relaxed);
    queue_.repeat.store(queue_.playback.repeat_mode, std::memory_order_relaxed);

    state_.activeQueueId.store(qid, std::memory_order_relaxed);
    state_.shuffleEnabled.store(queue_.playback.shuffle_enabled ? 1 : 0, std::memory_order_relaxed);
    state_.repeatMode.store(queue_.playback.repeat_mode, std::memory_order_relaxed);
    state_.positionMs.store(
        position == kanariv::types::TrackPosition::SavedPosition ? queue_.playback.position_ms : 0,
        std::memory_order_relaxed);

    int64_t trackId = 0;
    std::string trackPath;
    if (queue_.playback.current_entry_id > 0) {
        if (auto tr = storage_.queues->getTrackForEntry(qid, queue_.playback.current_entry_id);
            tr) {
            trackId = tr->id;
            trackPath = tr->path;
        }
    }
    state_.currentTrackId.store(trackId, std::memory_order_release);
    state_.currentPath = std::move(trackPath);

    if (storage_.state) {
        kanariv::types::EngineState persisted;
        persisted.queue_name = "default";
        if (auto q = storage_.queues->getQueue(qid); q && !q->name.empty())
            persisted.queue_name = q->name;
        persisted.volume = volume_.load(std::memory_order_relaxed);
        persisted.pre_mute_volume = preMute_.load(std::memory_order_relaxed);
        if (auto sr = storage_.state->save(persisted); !sr)
            return sr;
    }

    qlk.release();
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return {};
}

kanariv::utils::Expected<std::vector<int64_t>>
Engine::Impl::insertQueueEntries(int64_t qid, std::span<const int64_t> trackIds,
                                 kanariv::types::QueueInsertTarget target,
                                 std::optional<std::size_t> position) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("insertQueueEntries", "busy");

    const bool isActive = (qid == activeQueueId());
    kanariv::types::QueuePlaybackState baseState;
    if (isActive) {
        baseState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        baseState = std::move(*qst);
    }

    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds)
        return std::unexpected{origIds.error()};

    auto loc = detail::planInsertLocation(*origIds, baseState, target, position);
    if (!loc)
        return std::unexpected{loc.error()};

    kanariv::types::QueuePlaybackState committedState = baseState;
    auto newIds = storage_.queues->commitQueueInsert(
        qid, trackIds, loc->originalInsertIndex,
        [&](std::span<const int64_t> insertedIds)
            -> kanariv::utils::Expected<kanariv::types::QueuePlaybackState> {
            committedState = detail::applyInsertToState(*origIds, baseState, *loc, insertedIds);
            return committedState;
        });
    if (!newIds)
        return std::unexpected{newIds.error()};

    if (isActive)
        queue_.playback = std::move(committedState);

    qlk.release();
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return newIds;
}

Engine::ExpectedVoid Engine::Impl::moveQueueEntry(int64_t qid, int64_t entryId,
                                                  kanariv::types::QueueInsertTarget target,
                                                  std::optional<std::size_t> position) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("moveQueueEntry", "busy");

    const bool isActive = (qid == activeQueueId());
    kanariv::types::QueuePlaybackState baseState;
    if (isActive) {
        baseState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        baseState = std::move(*qst);
    }

    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds)
        return std::unexpected{origIds.error()};

    auto mp = detail::planMove(*origIds, baseState, entryId, target, position);
    if (!mp)
        return std::unexpected{mp.error()};

    if (auto mr = storage_.queues->moveQueueEntry(qid, entryId, mp->toOriginalIndex,
                                                  mp->moveInOriginalOrder, mp->nextState);
        !mr) {
        return mr;
    }

    if (isActive)
        queue_.playback = std::move(mp->nextState);

    qlk.release();
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return {};
}

Engine::ExpectedVoid Engine::Impl::removeQueueEntry(int64_t qid, int64_t entryId,
                                                    kanariv::types::PlayingEntryPolicy policy) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("removeQueueEntry", "busy");

    const bool isActive = (qid == activeQueueId());
    kanariv::types::QueuePlaybackState baseState;
    if (isActive) {
        baseState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        baseState = std::move(*qst);
    }

    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds)
        return std::unexpected{origIds.error()};
    if (!detail::indexOfEntry(*origIds, entryId))
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "queue entry not found")};

    const bool isPlayingOrPaused =
        isActive &&
        playbackState_.load(std::memory_order_acquire) != kanariv::types::PlaybackState::Stopped &&
        !queue_.playingEntryDetached && baseState.current_entry_id == entryId;

    if (isPlayingOrPaused && policy == kanariv::types::PlayingEntryPolicy::Reject) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                         "cannot remove currently playing entry")};
    }

    const auto order = detail::resolvePlaybackOrder(*origIds, baseState);
    const auto nextEid = nextRemainingEntryId(order, entryId);

    kanariv::types::QueuePlaybackState nextState = baseState;
    std::erase(nextState.shuffle_perm, entryId);
    if (baseState.current_entry_id == entryId) {
        nextState.current_entry_id = nextEid.value_or(0);
        nextState.position_ms = 0;
    }

    if (auto rr = storage_.queues->removeQueueEntry(qid, entryId, nextState); !rr)
        return rr;

    if (!isActive)
        return {};

    queue_.playback = std::move(nextState);

    std::optional<kanariv::engine::EngineEvent> startEv;
    if (isPlayingOrPaused) {
        switch (policy) {
        case kanariv::types::PlayingEntryPolicy::FinishCurrent:
            queue_.playingEntryDetached = true;
            break;
        case kanariv::types::PlayingEntryPolicy::Stop:
            stopPlaybackResourcesLocked(true);
            state_.currentTrackId.store(0, std::memory_order_release);
            state_.currentPath.clear();
            break;
        case kanariv::types::PlayingEntryPolicy::StopAndAdvance:
            stopPlaybackResourcesLocked(true);
            if (queue_.playback.current_entry_id > 0) {
                auto tr = storage_.queues->getTrackForEntry(qid, queue_.playback.current_entry_id);
                if (!tr)
                    return std::unexpected{tr.error()};
                auto pr = doPlayTrack(*tr);
                if (!pr)
                    return std::unexpected{pr.error()};
                startEv = std::move(*pr);
            } else {
                state_.currentTrackId.store(0, std::memory_order_release);
                state_.currentPath.clear();
            }
            break;
        case kanariv::types::PlayingEntryPolicy::Reject:
            break;
        }
    }

    qlk.release();
    if (startEv)
        pushEvent(*startEv);
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return {};
}

Engine::ExpectedVoid Engine::Impl::clearQueue(int64_t qid,
                                              kanariv::types::PlayingEntryPolicy policy) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("clearQueue", "busy");

    const bool isActive = (qid == activeQueueId());
    const bool isPlayingOrPaused =
        isActive &&
        playbackState_.load(std::memory_order_acquire) != kanariv::types::PlaybackState::Stopped &&
        !queue_.playingEntryDetached && queue_.playback.current_entry_id != 0;

    if (isPlayingOrPaused && policy == kanariv::types::PlayingEntryPolicy::Reject) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                         "cannot clear queue while playing")};
    }

    kanariv::types::QueuePlaybackState nextState;
    if (isActive) {
        nextState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        nextState = std::move(*qst);
    }
    nextState.current_entry_id = 0;
    nextState.position_ms = 0;
    nextState.shuffle_perm.clear();

    if (auto cr = storage_.queues->clearQueueEntries(qid, nextState); !cr)
        return cr;

    if (!isActive)
        return {};

    queue_.playback = std::move(nextState);
    if (isPlayingOrPaused) {
        if (policy == kanariv::types::PlayingEntryPolicy::FinishCurrent) {
            queue_.playingEntryDetached = true;
        } else {
            stopPlaybackResourcesLocked(true);
            state_.currentTrackId.store(0, std::memory_order_release);
            state_.currentPath.clear();
        }
    } else {
        state_.positionMs.store(0, std::memory_order_relaxed);
        state_.currentTrackId.store(0, std::memory_order_release);
        state_.currentPath.clear();
    }

    qlk.release();
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return {};
}

Engine::ExpectedVoid Engine::Impl::replaceQueueEntries(int64_t qid,
                                                       std::span<const int64_t> trackIds,
                                                       kanariv::types::PlayingEntryPolicy policy) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("replaceQueueEntries", "busy");

    const bool isActive = (qid == activeQueueId());
    const bool isPlayingOrPaused =
        isActive &&
        playbackState_.load(std::memory_order_acquire) != kanariv::types::PlaybackState::Stopped &&
        !queue_.playingEntryDetached && queue_.playback.current_entry_id != 0;

    if (isPlayingOrPaused && policy == kanariv::types::PlayingEntryPolicy::Reject) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                         "cannot replace queue while playing")};
    }

    kanariv::types::QueuePlaybackState nextState;
    if (isActive) {
        nextState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        nextState = std::move(*qst);
    }
    nextState.current_entry_id = 0;
    nextState.position_ms = 0;
    nextState.shuffle_perm.clear();
    nextState.shuffle_pending_next_cycle = false;

    auto newIds = storage_.queues->replaceQueueEntries(qid, trackIds, nextState);
    if (!newIds)
        return std::unexpected{newIds.error()};

    if (nextState.shuffle_enabled && newIds->size() > 1) {
        nextState.shuffle_perm = *newIds;
        detail::shuffleSpanRandom(nextState.shuffle_perm);
        if (auto sr = storage_.queues->saveQueueState(qid, nextState); !sr)
            return sr;
    }

    if (!isActive)
        return {};

    queue_.playback = std::move(nextState);
    std::optional<kanariv::engine::EngineEvent> startEv;
    if (isPlayingOrPaused) {
        if (policy == kanariv::types::PlayingEntryPolicy::FinishCurrent) {
            queue_.playingEntryDetached = true;
        } else if (policy == kanariv::types::PlayingEntryPolicy::StopAndAdvance &&
                   !newIds->empty()) {
            stopPlaybackResourcesLocked(true);
            kanariv::types::TrackRow first;
            auto r = queueNextLocked(first);
            if (!r)
                return std::unexpected{r.error()};
            auto pr = doPlayTrack(first);
            if (!pr)
                return std::unexpected{pr.error()};
            startEv = std::move(*pr);
        } else {
            stopPlaybackResourcesLocked(true);
            state_.currentTrackId.store(0, std::memory_order_release);
            state_.currentPath.clear();
        }
    } else {
        state_.positionMs.store(0, std::memory_order_relaxed);
        state_.currentTrackId.store(0, std::memory_order_release);
        state_.currentPath.clear();
    }

    qlk.release();
    if (startEv)
        pushEvent(*startEv);
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return {};
}

Engine::ExpectedVoid Engine::Impl::setQueueShuffle(int64_t qid, bool enabled,
                                                   kanariv::types::ShuffleMode mode) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("setShuffle", "busy");

    const bool isActive = (qid == activeQueueId());
    kanariv::types::QueuePlaybackState baseState;
    if (isActive) {
        baseState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        baseState = std::move(*qst);
    }

    kanariv::types::QueuePlaybackState nextState;
    if (enabled) {
        auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
        if (!origIds)
            return std::unexpected{origIds.error()};
        nextState =
            detail::planShuffleEnable(*origIds, baseState, mode, [](std::span<int64_t> span) {
                detail::shuffleSpanRandom(span);
            });
    } else {
        nextState = detail::planShuffleDisable(baseState);
    }

    if (auto sr = storage_.queues->saveQueueState(qid, nextState); !sr)
        return sr;

    if (isActive) {
        queue_.playback = std::move(nextState);
        queue_.shuffle.store(queue_.playback.shuffle_enabled, std::memory_order_relaxed);
        state_.shuffleEnabled.store(queue_.playback.shuffle_enabled ? 1 : 0,
                                    std::memory_order_relaxed);
    }

    qlk.release();
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::QueueChanged;
    ev.queue_id = qid;
    pushEvent(ev);
    return {};
}

Engine::ExpectedVoid
Engine::Impl::setQueueShuffleCyclePolicy(int64_t qid, kanariv::types::ShuffleCyclePolicy policy) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("setShuffleCyclePolicy", "busy");

    const bool isActive = (qid == activeQueueId());
    kanariv::types::QueuePlaybackState nextState;
    if (isActive) {
        nextState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        nextState = std::move(*qst);
    }
    nextState.shuffle_cycle_policy = policy;
    if (auto sr = storage_.queues->saveQueueState(qid, nextState); !sr)
        return sr;
    if (isActive)
        queue_.playback.shuffle_cycle_policy = policy;
    return {};
}

Engine::ExpectedVoid Engine::Impl::setQueueRepeat(int64_t qid, kanariv::types::RepeatMode mode) {
    if (!hasDb())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db")};
    if (mode != kanariv::types::RepeatMode::Off && mode != kanariv::types::RepeatMode::All &&
        mode != kanariv::types::RepeatMode::One) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "bad repeat")};
    }
    qid = normalizeQid(qid);
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("setRepeat", "busy");

    const bool isActive = (qid == activeQueueId());
    kanariv::types::QueuePlaybackState nextState;
    if (isActive) {
        nextState = queue_.playback;
    } else {
        auto qst = storage_.queues->getQueueState(qid);
        if (!qst)
            return std::unexpected{qst.error()};
        nextState = std::move(*qst);
    }
    nextState.repeat_mode = mode;
    if (auto sr = storage_.queues->saveQueueState(qid, nextState); !sr)
        return sr;
    if (isActive) {
        queue_.playback.repeat_mode = mode;
        queue_.repeat.store(mode, std::memory_order_relaxed);
        state_.repeatMode.store(mode, std::memory_order_relaxed);
    }
    return {};
}

// ---------------------------------------------------------------------------
// Navigation: next(), prev(), peekNextLocked(), commitNextLocked()
// ---------------------------------------------------------------------------

Engine::ExpectedVoid Engine::Impl::next() {
    return advanceLocked(false, static_cast<int>(queueLockWait.count()));
}

Engine::ExpectedVoid Engine::Impl::autoNextIfEpoch(uint64_t epoch) {
    return advanceLocked(true, 0, epoch);
}

Engine::ExpectedVoid Engine::Impl::advanceLocked(bool stopAtEnd, int lockWaitMs,
                                                 std::optional<uint64_t> expectedEpoch) {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
    auto qlk =
        lockWaitMs > 0 ? tryLockQueueFor(std::chrono::milliseconds(lockWaitMs)) : tryLockQueue();
    if (!qlk) {
        if (lockWaitMs > 0)
            return queueBusy("next", "busy");
        return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Busy, "busy"));
    }
    if (expectedEpoch && transitionEpoch_.load(std::memory_order_acquire) != *expectedEpoch) {
        return {};
    }
    if (!queue_.playingEntryDetached && !queue_.shuffle.load(std::memory_order_relaxed) &&
        queue_.repeat.load(std::memory_order_relaxed) == kanariv::types::RepeatMode::One &&
        hasCurrent_.load(std::memory_order_acquire) &&
        !suspended_.load(std::memory_order_acquire)) {
        double trackDuration = 0.0;
        {
            std::lock_guard<std::mutex> lk(decodeMtx_);
            trackDuration = duration_;
            fadeSample_.store(0, std::memory_order_release);
        }
        const auto prevState = playbackState_.load(std::memory_order_acquire);
        if (auto r = pipeline_->seek(0.0); !r) {
            transition(kanariv::types::PlaybackState::Error, "repeat one seek failed");
            return std::unexpected(r.error());
        }
        if (prevState == kanariv::types::PlaybackState::Playing)
            transition(kanariv::types::PlaybackState::Playing, "repeat one");
        resetPlaybackAccounting();
        markedPlayed_.store(false, std::memory_order_release);
        gaplessArmed_.store(false, std::memory_order_release);
        startedMs_.store(static_cast<int64_t>(detail::wallMs()), std::memory_order_relaxed);
        transitionEpoch_.fetch_add(1, std::memory_order_acq_rel);
        kanariv::engine::EngineEvent ev;
        ev.type = kanariv::engine::EngineEventType::TrackStarted;
        ev.track_id = state_.currentTrackId.load(std::memory_order_relaxed);
        ev.queue_id = queue_.queue_id.load(std::memory_order_relaxed);
        ev.duration = trackDuration;
        qlk.release();
        pushEvent(ev);
        return {};
    }

    auto peeked = peekNextLocked(stopAtEnd);
    if (!peeked) {
        if (stopAtEnd && queue_.playingEntryDetached &&
            peeked.error().code == kanariv::utils::StatusCode::NotFound) {
            const int64_t endedId = state_.currentTrackId.load(std::memory_order_relaxed);
            const int64_t qid = activeQueueId();
            double endedDuration = 0.0;
            {
                std::lock_guard<std::mutex> lk(decodeMtx_);
                endedDuration = duration_;
            }
            stopPlaybackResourcesLocked(true);
            state_.currentTrackId.store(0, std::memory_order_release);
            state_.currentPath.clear();
            saveStateBestEffort(0);
            qlk.release();
            kanariv::engine::EngineEvent ev;
            ev.type = kanariv::engine::EngineEventType::TrackEnded;
            ev.track_id = endedId;
            ev.queue_id = qid;
            ev.position = endedDuration;
            ev.duration = endedDuration;
            pushEvent(ev);
            return {};
        }
        return std::unexpected(peeked.error());
    }

    if (peeked->plan.atEnd) {
        const int64_t endedId = state_.currentTrackId.load(std::memory_order_relaxed);
        const int64_t qid = activeQueueId();
        queue_.playback = std::move(peeked->plan.nextState);
        queue_.playingEntryDetached = false;
        state_.positionMs.store(0, std::memory_order_relaxed);
        state_.currentTrackId.store(0, std::memory_order_release);
        state_.currentPath.clear();
        hasCurrent_.store(false, std::memory_order_release);
        saveStateBestEffort(0);
        double endedDuration = 0.0;
        {
            std::lock_guard<std::mutex> lk(decodeMtx_);
            endedDuration = duration_;
        }
        transition(kanariv::types::PlaybackState::Stopped, "end of queue");
        if (auto r = pipeline_->stop(); !r && cfg_.logger)
            cfg_.logger->warn("audio stop failed: {}", r.error());
        qlk.release();
        kanariv::engine::EngineEvent ev;
        ev.type = kanariv::engine::EngineEventType::TrackEnded;
        ev.track_id = endedId;
        ev.queue_id = qid;
        ev.position = endedDuration;
        ev.duration = endedDuration;
        pushEvent(ev);
        return {};
    }

    const bool keepPaused =
        !stopAtEnd &&
        playbackState_.load(std::memory_order_acquire) != kanariv::types::PlaybackState::Playing;
    const QueueFingerprint current = queueFingerprintLocked();
    kanariv::types::TrackRow t = std::move(peeked->track);
    (void)commitNextLocked(current, std::move(*peeked));
    auto pr = doPlayTrack(t, 0.0, keepPaused);
    qlk.release();
    if (!pr)
        return std::unexpected(pr.error());
    pushEvent(*pr);
    return {};
}

Engine::ExpectedVoid Engine::Impl::prev() {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("prev", "busy");
    const bool keepPaused =
        playbackState_.load(std::memory_order_acquire) != kanariv::types::PlaybackState::Playing;
    kanariv::types::TrackRow t;
    auto r = queuePrevLocked(t);
    if (!r)
        return std::unexpected(r.error());
    auto pr = doPlayTrack(t, 0.0, keepPaused);
    qlk.release();
    if (!pr)
        return std::unexpected(pr.error());
    pushEvent(*pr);
    return {};
}

std::optional<kanariv::types::TrackRow> Engine::Impl::peekNext() const {
    if (!hasDb())
        return std::nullopt;
    auto qlk = const_cast<Engine::Impl*>(this)->tryLockQueueFor(std::chrono::milliseconds(20));
    if (!qlk)
        return std::nullopt;
    const int64_t qid = activeQueueId();
    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds || origIds->empty())
        return std::nullopt;
    auto plan = detail::planNextEntry(*origIds, queue_.playback, /*stopAtEnd=*/false,
                                      queue_.playingEntryDetached,
                                      [](std::span<int64_t>) {});
    if (!plan || plan->atEnd || plan->entryId <= 0)
        return std::nullopt;
    auto tr = storage_.queues->getTrackForEntry(qid, plan->entryId);
    if (!tr)
        return std::nullopt;
    return *tr;
}

std::optional<kanariv::types::TrackRow> Engine::Impl::peekPrev() const {
    if (!hasDb())
        return std::nullopt;
    auto qlk = const_cast<Engine::Impl*>(this)->tryLockQueueFor(std::chrono::milliseconds(20));
    if (!qlk)
        return std::nullopt;
    const int64_t qid = activeQueueId();
    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds || origIds->empty())
        return std::nullopt;
    auto plan = detail::planPrevEntry(*origIds, queue_.playback);
    if (!plan || plan->entryId <= 0)
        return std::nullopt;
    auto tr = storage_.queues->getTrackForEntry(qid, plan->entryId);
    if (!tr)
        return std::nullopt;
    return *tr;
}

Engine::Impl::QueueGuard Engine::Impl::tryLockQueue() noexcept {
    return queueMutex_.try_lock() ? QueueGuard{this} : QueueGuard{};
}

Engine::Impl::QueueGuard Engine::Impl::tryLockQueueFor(std::chrono::milliseconds wait) noexcept {
    return queueMutex_.try_lock_for(wait) ? QueueGuard{this} : QueueGuard{};
}

void Engine::Impl::unlockQueue() noexcept {
    queueMutex_.unlock();
}

std::unexpected<kanariv::utils::Error> Engine::Impl::queueBusy(std::string_view op,
                                                               std::string_view msg) const {
    if (cfg_.logger)
        cfg_.logger->debug("queue busy op={}", op);
    return std::unexpected{
        kanariv::utils::makeError(kanariv::utils::StatusCode::Busy, std::string(msg))};
}

double Engine::Impl::currentPositionLocked() const noexcept {
    if (!hasCurrent_.load(std::memory_order_acquire))
        return static_cast<double>(state_.positionMs.load(std::memory_order_relaxed)) / 1000.0;
    if (suspended_.load(std::memory_order_acquire))
        return suspendPos_;
    double pos = pipeline_ ? pipeline_->position().count() : 0.0;
    if (pos > duration_)
        pos = duration_;
    if (pos < 0)
        pos = 0;
    return pos;
}

kanariv::utils::Expected<kanariv::types::TrackRow>
Engine::Impl::fetchTrackByPosLocked(int64_t qid, int64_t pos) {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "no db"));
    return storage_.queues->queueTrackAt(qid, pos);
}

QueueFingerprint Engine::Impl::queueFingerprintLocked() const {
    QueueFingerprint fp;
    fp.queueId = activeQueueId();
    fp.state = queue_.playback;
    fp.detached = queue_.playingEntryDetached;
    return fp;
}

kanariv::utils::Expected<Engine::Impl::PeekedNext> Engine::Impl::peekNextLocked(bool stopAtEnd) {
    const int64_t qid = activeQueueId();
    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds)
        return std::unexpected{origIds.error()};

    auto plan =
        detail::planNextEntry(*origIds, queue_.playback, stopAtEnd, queue_.playingEntryDetached,
                              [](std::span<int64_t> span) { detail::shuffleSpanRandom(span); });
    if (!plan)
        return std::unexpected{plan.error()};

    PeekedNext out;
    out.plan = std::move(*plan);
    out.queueId = qid;
    if (!out.plan.atEnd && out.plan.entryId > 0) {
        auto tr = storage_.queues->getTrackForEntry(qid, out.plan.entryId);
        if (!tr)
            return std::unexpected{tr.error()};
        out.track = std::move(*tr);
    }
    return out;
}

bool Engine::Impl::commitNextLocked(const QueueFingerprint& expected, PeekedNext&& next,
                                    std::optional<int64_t> livePositionMs) {
    if (!(queueFingerprintLocked() == expected))
        return false;
    queue_.queue_id.store(next.queueId, std::memory_order_relaxed);
    queue_.playback = std::move(next.plan.nextState);
    queue_.playingEntryDetached = false;
    queue_.shuffle.store(queue_.playback.shuffle_enabled, std::memory_order_relaxed);
    queue_.repeat.store(queue_.playback.repeat_mode, std::memory_order_relaxed);
    saveStateBestEffort(livePositionMs);
    return true;
}

kanariv::utils::Expected<void> Engine::Impl::queueNextLocked(kanariv::types::TrackRow& out) {
    auto peeked = peekNextLocked(false);
    if (!peeked)
        return std::unexpected(peeked.error());
    const QueueFingerprint current = queueFingerprintLocked();
    out = std::move(peeked->track);
    (void)commitNextLocked(current, std::move(*peeked));
    return {};
}

kanariv::utils::Expected<void> Engine::Impl::queuePrevLocked(kanariv::types::TrackRow& out) {
    const int64_t qid = activeQueueId();
    auto origIds = loadOriginalEntryIds(*storage_.queues, qid);
    if (!origIds)
        return std::unexpected{origIds.error()};

    auto plan = detail::planPrevEntry(*origIds, queue_.playback);
    if (!plan)
        return std::unexpected{plan.error()};

    auto tr = storage_.queues->getTrackForEntry(qid, plan->entryId);
    if (!tr)
        return std::unexpected{tr.error()};
    out = std::move(*tr);
    queue_.playback = std::move(plan->nextState);
    queue_.playingEntryDetached = false;
    saveStateBestEffort();
    return {};
}

} // namespace kanariv::engine
