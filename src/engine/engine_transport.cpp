#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <engine/history.hpp>
#include <engine/queue_next.hpp>
#include <expected>
#include <kanariv/engine/config.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/types/format.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/math.hpp>
#include <memory>
#include <optional>
#include <player/playback_policy.hpp>
#include <string>
#include <string_view>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

#include "engine_impl.hpp"
#include "replay_gain.hpp"

namespace kanariv::engine {

void Engine::Impl::transition(kanariv::types::PlaybackState to, std::string_view reason) {
    const auto from = playbackState_.exchange(to, std::memory_order_acq_rel);
    if (from != to && cfg_.logger)
        cfg_.logger->debug("playback {} -> {} ({})", kanariv::types::toString(from),
                           kanariv::types::toString(to), reason);
}

Engine::ExpectedVoid Engine::Impl::play() {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
    auto s = playbackState_.load(std::memory_order_acquire);
    if (s == kanariv::types::PlaybackState::Paused) {
        auto qlk = tryLockQueueFor(queueLockWait);
        if (!qlk)
            return queueBusy("play", "queue busy");
        if (playbackState_.load(std::memory_order_acquire) ==
            kanariv::types::PlaybackState::Paused) {
            if (suspended_.load(std::memory_order_acquire))
                return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                                 "track suspended for tag write"));
            if (auto r = pipeline_->resume(); !r) {
                if (cfg_.logger)
                    cfg_.logger->warn("audio start failed ({}); attempting track reopen",
                                      r.error());
                const double curPos = position();
                const double resumePos =
                    curPos > 0.0 ? curPos
                                 : static_cast<double>(queue_.playback.position_ms) / 1000.0;
                const int64_t qid = activeQueueId();
                kanariv::types::TrackRow reopenTrack{};
                if (hasDb() && queue_.playback.current_entry_id > 0) {
                    if (auto tr = storage_.queues->getTrackForEntry(
                            qid, queue_.playback.current_entry_id);
                        tr) {
                        reopenTrack = std::move(*tr);
                    }
                }
                if (reopenTrack.path.empty() && !state_.currentPath.empty()) {
                    reopenTrack.id = state_.currentTrackId.load(std::memory_order_acquire);
                    reopenTrack.path = state_.currentPath;
                }
                if (!reopenTrack.path.empty()) {
                    const bool marked = markedPlayed_.load(std::memory_order_acquire);
                    const uint64_t accumulated =
                        accumulatedPlaybackMs_.load(std::memory_order_acquire);
                    auto pr = doPlayTrack(reopenTrack, resumePos);
                    markedPlayed_.store(marked, std::memory_order_release);
                    accumulatedPlaybackMs_.store(accumulated, std::memory_order_release);
                    if (pr) {
                        qlk.release();
                        pushEvent(*pr);
                        return {};
                    }
                }
                queue_.playback.position_ms = static_cast<int64_t>(resumePos * 1000.0);
                queue_.preparedPosition = kanariv::types::TrackPosition::SavedPosition;
                transition(kanariv::types::PlaybackState::Stopped, "play resume failed");
                return std::unexpected(r.error());
            }
            lastPlaybackSampleMs_.store(detail::nowMs(), std::memory_order_release);
            transition(kanariv::types::PlaybackState::Playing, "play resume");
            monCv_.notify_all();
            return {};
        }
    }
    if (s == kanariv::types::PlaybackState::Playing) {
        if (auto r = pipeline_->seek(0.0); !r)
            return std::unexpected(r.error());
        fadeSample_.store(0, std::memory_order_release);
        resetPlaybackAccounting();
        monCv_.notify_all();
        return {};
    }

    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("play", "queue busy");
    const int64_t qid = activeQueueId();
    kanariv::types::TrackRow t;
    double fromSec = 0.0;
    bool haveTrack = false;

    if (queue_.playback.current_entry_id > 0) {
        if (auto tr = storage_.queues->getTrackForEntry(qid, queue_.playback.current_entry_id);
            tr) {
            t = std::move(*tr);
            haveTrack = true;
            if (queue_.preparedPosition == kanariv::types::TrackPosition::SavedPosition &&
                queue_.playback.position_ms > 0) {
                fromSec = static_cast<double>(queue_.playback.position_ms) / 1000.0;
            }
        } else if (tr.error().code != kanariv::utils::StatusCode::NotFound) {
            return std::unexpected(tr.error());
        } else {
            queue_.playback.current_entry_id = 0;
            queue_.playback.position_ms = 0;
        }
    }

    if (!haveTrack) {
        auto r = queueNextLocked(t);
        if (!r)
            return std::unexpected(r.error());
    }
    queue_.playingEntryDetached = false;
    queue_.preparedPosition = kanariv::types::TrackPosition::TrackStart;
    auto pr = doPlayTrack(t, fromSec);
    qlk.release();
    if (!pr)
        return std::unexpected(pr.error());
    pushEvent(*pr);
    return {};
}

Engine::ExpectedVoid Engine::Impl::playEntry(int64_t entryId) {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
    if (entryId <= 0)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "bad entry id"));
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("playEntry", "queue busy");
    const int64_t qid = activeQueueId();
    auto tr = storage_.queues->getTrackForEntry(qid, entryId);
    if (!tr)
        return std::unexpected(tr.error());
    queue_.playback.current_entry_id = entryId;
    queue_.playback.position_ms = 0;
    queue_.playingEntryDetached = false;
    queue_.preparedPosition = kanariv::types::TrackPosition::TrackStart;
    auto pr = doPlayTrack(*tr);
    qlk.release();
    if (!pr)
        return std::unexpected(pr.error());
    pushEvent(*pr);
    return {};
}

Engine::ExpectedVoid Engine::Impl::playTrack(int64_t trackId) {
    if (!hasDb())
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no db"));
    if (trackId <= 0)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "bad track id"));
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("playTrack", "queue busy");
    const int64_t qid = activeQueueId();
    auto items = storage_.queues->listQueueItems(qid);
    if (!items)
        return std::unexpected(items.error());
    std::vector<int64_t> originalIds;
    originalIds.reserve(items->size());
    for (const auto& item : *items)
        originalIds.push_back(item.id);
    const auto order = detail::resolvePlaybackOrder(originalIds, queue_.playback);
    int64_t targetEntryId = 0;
    for (int64_t eid : order) {
        for (const auto& item : *items) {
            if (item.id == eid && item.track_id == trackId) {
                targetEntryId = eid;
                break;
            }
        }
        if (targetEntryId != 0)
            break;
    }
    if (targetEntryId == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "track not in active queue")};
    auto tr = storage_.queues->getTrackForEntry(qid, targetEntryId);
    if (!tr)
        return std::unexpected(tr.error());
    queue_.playback.current_entry_id = targetEntryId;
    queue_.playback.position_ms = 0;
    queue_.playingEntryDetached = false;
    queue_.preparedPosition = kanariv::types::TrackPosition::TrackStart;
    auto pr = doPlayTrack(*tr);
    qlk.release();
    if (!pr)
        return std::unexpected(pr.error());
    pushEvent(*pr);
    return {};
}

Engine::ExpectedVoid Engine::Impl::pause() {
    // The persisted state lives under queueMutex_, and the pipeline folds its
    // own clock when it pauses, so take the queue lock first (documented order)
    // to keep the pause snapshot and saveStateLocked() from interleaving with a
    // concurrent transport command or the monitor checkpoint.
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("pause", "queue busy");
    return pauseLocked();
}

Engine::ExpectedVoid Engine::Impl::pauseLocked() {
    auto s = playbackState_.load(std::memory_order_acquire);
    if (s != kanariv::types::PlaybackState::Playing)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "not playing"));
    // The pipeline stops the device and folds the elapsed time into its clock;
    // a stop failure is logged but never leaves the engine reporting Playing.
    if (auto r = pipeline_->pause(); !r && cfg_.logger)
        cfg_.logger->warn("audio stop failed: {}", r.error());
    accountPlaybackTime();
    lastPlaybackSampleMs_.store(0, std::memory_order_release);
    transition(kanariv::types::PlaybackState::Paused, "pause");
    if (hasDb())
        saveStateBestEffort();
    return {};
}

Engine::ExpectedVoid Engine::Impl::resume() {
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("resume", "queue busy");
    auto s = playbackState_.load(std::memory_order_acquire);
    if (s != kanariv::types::PlaybackState::Paused)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "not paused"));
    // Suspension for a tag write released the decoder: flipping to Playing here
    // would report a moving position with silence. Only resumeAfterTagWrite()
    // owns that reopen (it clears suspended_ through doPlayTrack()).
    if (suspended_.load(std::memory_order_acquire))
        return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                         "track suspended for tag write"));
    if (auto r = pipeline_->resume(); !r) {
        if (cfg_.logger)
            cfg_.logger->warn("audio start failed ({}); attempting track reopen", r.error());
        const double curPos = position();
        const double resumePos =
            curPos > 0.0 ? curPos : static_cast<double>(queue_.playback.position_ms) / 1000.0;
        const int64_t qid = activeQueueId();
        kanariv::types::TrackRow reopenTrack{};
        if (hasDb() && queue_.playback.current_entry_id > 0) {
            if (auto tr = storage_.queues->getTrackForEntry(qid, queue_.playback.current_entry_id);
                tr) {
                reopenTrack = std::move(*tr);
            }
        }
        if (reopenTrack.path.empty() && !state_.currentPath.empty()) {
            reopenTrack.id = state_.currentTrackId.load(std::memory_order_acquire);
            reopenTrack.path = state_.currentPath;
        }
        if (!reopenTrack.path.empty()) {
            const bool marked = markedPlayed_.load(std::memory_order_acquire);
            const uint64_t accumulated = accumulatedPlaybackMs_.load(std::memory_order_acquire);
            auto pr = doPlayTrack(reopenTrack, resumePos);
            markedPlayed_.store(marked, std::memory_order_release);
            accumulatedPlaybackMs_.store(accumulated, std::memory_order_release);
            if (pr) {
                qlk.release();
                pushEvent(*pr);
                return {};
            }
        }
        queue_.playback.position_ms = static_cast<int64_t>(resumePos * 1000.0);
        queue_.preparedPosition = kanariv::types::TrackPosition::SavedPosition;
        transition(kanariv::types::PlaybackState::Stopped, "resume failed");
        return std::unexpected(r.error());
    }
    lastPlaybackSampleMs_.store(detail::nowMs(), std::memory_order_release);
    transition(kanariv::types::PlaybackState::Playing, "resume");
    monCv_.notify_all();
    return {};
}

void Engine::Impl::stopPlaybackResourcesLocked(bool clearSavedPosition) {
    const auto s = playbackState_.load(std::memory_order_acquire);
    if (s == kanariv::types::PlaybackState::Playing)
        accountPlaybackTime();
    lastPlaybackSampleMs_.store(0, std::memory_order_release);
    transition(kanariv::types::PlaybackState::Stopped, "stop");
    hasCurrent_.store(false, std::memory_order_release);
    suspended_.store(false, std::memory_order_release);
    queue_.playingEntryDetached = false;
    pipeline_->close();
    {
        std::unique_lock<std::mutex> lk(decodeMtx_);
        decoder_.reset();
        reader_.reset();
        resetCrossfadeLocked();
#ifdef KANARIV_ENABLE_DSP
        if (stretcher_.has_value())
            stretcher_->reset();
        stretchOverflow_.clear();
#endif
        interTrackGapArmed_.store(false, std::memory_order_release);
        suspendPos_ = 0;
    }
    resetPlaybackAccounting();
    if (clearSavedPosition) {
        queue_.playback.position_ms = 0;
        state_.positionMs.store(0, std::memory_order_relaxed);
    }
}

Engine::ExpectedVoid Engine::Impl::stop() {
    auto s = playbackState_.load(std::memory_order_acquire);
    if (s == kanariv::types::PlaybackState::Stopped)
        return {};
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("stop", "queue busy");
    stopPlaybackResourcesLocked(true);
    if (hasDb())
        saveStateBestEffort();
    return {};
}

Engine::ExpectedVoid Engine::Impl::seek(double seconds) {
    if (!hasCurrent_.load(std::memory_order_acquire))
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no track"));
    // While suspended the decoder is gone; the seek would only move the clock
    // of a stream that cannot produce audio (same failure resume() rejects).
    if (suspended_.load(std::memory_order_acquire))
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                         "track suspended for tag write")};
    if (!std::isfinite(seconds) || seconds < 0)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "bad seconds"));

    // Queue lock first: the seek publishes a persisted position (queueMutex_
    // state) and must not be caught by pauseLocked()/engineTick mid-update.
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("seek", "queue busy");
    // The pipeline pauses the device, seeks the source, clears the ring and
    // restarts it, publishing its clock at the new position; a seek never
    // changes whether the transport is playing.
    const auto previousState = playbackState_.load(std::memory_order_acquire);
    double target = seconds;
    uint32_t sr = 0;
    {
        std::lock_guard<std::mutex> lk(decodeMtx_);
        if (target > duration_)
            target = duration_;
        sr = decoder_ ? decoder_->sampleRate() : 0;
        resetCrossfadeLocked();
    }
    gaplessArmed_.store(false, std::memory_order_release);
    interTrackGapArmed_.store(false, std::memory_order_release);
    if (auto r = pipeline_->seek(target); !r) {
        transition(kanariv::types::PlaybackState::Error, "seek failed");
        return std::unexpected(r.error());
    }
    if (sr > 0)
        fadeSample_.store(static_cast<uint64_t>(target * static_cast<double>(sr)),
                          std::memory_order_release);
    else
        fadeSample_.store(0, std::memory_order_release);
    lastPlaybackSampleMs_.store(detail::nowMs(), std::memory_order_release);
    transition(previousState, "seek restore");
    if (hasDb()) {
        // A seek drag is the volume drag of the transport, so its sidecar
        // rewrite joins the checkpoint window instead of costing a file write
        // and a getQueue read inside every seek's queue-lock section. The
        // window is the shorter of the two because a seek is an intentional
        // position change; pause, track change and shutdown still always save.
        const uint64_t now = detail::nowMs();
        if (now - lastPosSaveMs_.load(std::memory_order_acquire) >= 1000 &&
            saveStateLocked().has_value())
            lastPosSaveMs_.store(now, std::memory_order_release);
    }
    return {};
}

Engine::ExpectedVoid Engine::Impl::suspendCurrentTrack() {
    if (!hasCurrent_.load(std::memory_order_acquire)) {
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no track"));
    }
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("suspend", "queue busy");
    // Mirror stop() teardown but keep cursor, current track, and history
    // mark: the file handles must go so TagLib can rewrite the file, while
    // everything needed to resume stays in place.
    // Freeze the transport clock before the graph goes: with the pipeline
    // closed position() would report 0, and suspendPos_ is what
    // currentPositionLocked() returns until the track is reopened.
    {
        std::lock_guard<std::mutex> lk(decodeMtx_);
        suspendPos_ = currentPositionLocked();
    }
    suspended_.store(true, std::memory_order_release);
    transition(kanariv::types::PlaybackState::Paused, "suspend");
    pipeline_->close();
    {
        std::lock_guard<std::mutex> lk(decodeMtx_);
        decoder_.reset();
        reader_.reset();
        resetCrossfadeLocked();
    }
    monCv_.notify_all();
    return {};
}

Engine::ExpectedVoid Engine::Impl::resumeAfterTagWrite(const kanariv::types::TrackRow& t,
                                                       double pos, bool wasPaused) {
    auto qlk = tryLockQueueFor(queueLockWait);
    if (!qlk)
        return queueBusy("resume", "queue busy");
    // The user may have moved on while suspended (next/prev/play from
    // another client): the tag/db update already landed, so there is
    // nothing to reopen. Success, not an error.
    if (!hasCurrent_.load(std::memory_order_acquire) || state_.currentTrackId != t.id)
        return {};
    bool marked = markedPlayed_.load(std::memory_order_acquire);
    uint64_t accumulated = accumulatedPlaybackMs_.load(std::memory_order_acquire);
    kanariv::types::TrackRow reopen = t;
    auto r = doPlayTrack(reopen, pos);
    markedPlayed_.store(marked, std::memory_order_release);
    accumulatedPlaybackMs_.store(accumulated, std::memory_order_release);
    lastPlaybackSampleMs_.store(detail::nowMs(), std::memory_order_release);
    if (!r)
        return std::unexpected(r.error());
    kanariv::engine::EngineEvent started = *r;
    // doPlayTrack seeks before preroll and starts Playing at `pos`; only the
    // prior paused state is left to restore. The queue lock is already held,
    // so use the *Locked body instead of pause() (which would deadlock).
    if (wasPaused) {
        auto pr = pauseLocked();
        if (!pr)
            return std::unexpected(pr.error());
    }
    qlk.release();
    pushEvent(started);
    return {};
}

Engine::ExpectedVoid Engine::Impl::setVolume(float g) {
    g = kanariv::utils::clampVolume(g);
    volume_.store(g, std::memory_order_relaxed);
    if (pipeline_)
        pipeline_->setVolume(g);
    // A busy queue lock is not an error -- the atomic volume and live sink are
    // already updated; the next checkpoint persists volume_.
    std::unique_lock<detail::QueueLock> qlk(queueMutex_, std::defer_lock);
    if (!qlk.try_lock_for(queueLockWait))
        return {};
    state_.volume = g;
    if (hasDb()) {
        // Throttle persistence (M-3): a volume drag emits dozens of
        // events/s; each saveStateLocked() rewrites the state sidecar.
        // Persist at most 1x/s here -- shutdown/track-change paths always
        // persist, so the crash window is <= 1 s of volume. The CAS makes the
        // claim atomic: two concurrent drags cannot both pass the window.
        const uint64_t now = detail::nowMs();
        uint64_t last = lastVolSaveMs_.load(std::memory_order_acquire);
        if (now - last >= 1000 &&
            lastVolSaveMs_.compare_exchange_strong(last, now, std::memory_order_acq_rel,
                                                   std::memory_order_acquire)) {
            saveStateBestEffort();
        }
    }
    return {};
}

float Engine::Impl::volume() const noexcept {
    return volume_.load(std::memory_order_relaxed);
}

Engine::ExpectedVoid Engine::Impl::setPreMuteVolume(float g) {
    if (!(g > 0.0f) || g > 1.0f)
        g = 0.5f;
    state_.preMuteVolume = g;
    preMute_.store(g, std::memory_order_relaxed);
    // Persisted by the setVolume() call that always follows in mute flows.
    return {};
}

float Engine::Impl::preMuteVolume() const noexcept {
    return preMute_.load(std::memory_order_relaxed);
}

kanariv::types::PlaybackState Engine::Impl::state() const noexcept {
    return playbackState_.load(std::memory_order_acquire);
}

double Engine::Impl::duration() const noexcept {
    std::lock_guard<std::mutex> lk(decodeMtx_);
    return duration_;
}

double Engine::Impl::position() const noexcept {
    std::lock_guard<std::mutex> lk(decodeMtx_);
    return currentPositionLocked();
}

bool Engine::Impl::copyRecentPcm(std::span<float> out,
                                 std::uint32_t& sampleRateOut) const noexcept {
    return pipeline_ && pipeline_->copyRecentPcm(out, sampleRateOut);
}

bool Engine::Impl::copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                std::uint64_t& cursor, std::size_t& countOut) const noexcept {
    countOut = 0;
    return pipeline_ && pipeline_->copyPcmSince(out, sampleRateOut, cursor, countOut);
}

bool Engine::Impl::copyStereoPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                      std::uint64_t& cursor,
                                      std::size_t& framesOut) const noexcept {
    framesOut = 0;
    return pipeline_ && pipeline_->copyStereoPcmSince(out, sampleRateOut, cursor, framesOut);
}

void Engine::setDspSettings(bool eqEnabled, bool limiterEnabled, double preampDb,
                            const std::array<double, 10>& gainsDb, float balance, bool mono,
                            std::uint8_t crossfeedPreset) noexcept {
    if (!impl_ || !impl_->pipeline_)
        return;
    kanariv::player::OutputDspSettings s{};
    s.eqEnabled = eqEnabled;
    s.limiterEnabled = limiterEnabled;
    s.preampDb = preampDb;
    s.gainsDb = gainsDb;
    s.balance = balance;
    s.mono = mono;
    s.crossfeedPreset = crossfeedPreset;
    impl_->pipeline_->setDspSettings(s);
}

void Engine::dspSettings(bool& eqEnabled, bool& limiterEnabled, double& preampDb,
                         std::array<double, 10>& gainsDb, float& balance, bool& mono,
                         std::uint8_t& crossfeedPreset) const noexcept {
    if (!impl_ || !impl_->pipeline_)
        return;
    const auto s = impl_->pipeline_->dspSettings();
    eqEnabled = s.eqEnabled;
    limiterEnabled = s.limiterEnabled;
    preampDb = s.preampDb;
    gainsDb = s.gainsDb;
    balance = s.balance;
    mono = s.mono;
    crossfeedPreset = s.crossfeedPreset;
}

void Engine::setPlaybackSpeed(double speed) noexcept {
    if (!impl_)
        return;
    const double clamped = std::isfinite(speed) ? std::clamp(speed, 0.5, 2.0) : 1.0;
    impl_->playbackSpeed_.store(clamped, std::memory_order_release);
    if (impl_->pipeline_)
        impl_->pipeline_->setPlaybackRate(clamped);
}

double Engine::playbackSpeed() const noexcept {
    if (!impl_)
        return 1.0;
    return impl_->playbackSpeed_.load(std::memory_order_acquire);
}

void Engine::setPlaybackPitchSemitones(double semitones) noexcept {
    if (!impl_)
        return;
    const double clamped =
        std::isfinite(semitones) ? std::clamp(semitones, -12.0, 12.0) : 0.0;
    impl_->playbackPitchSemitones_.store(clamped, std::memory_order_release);
}

double Engine::playbackPitchSemitones() const noexcept {
    if (!impl_)
        return 0.0;
    return impl_->playbackPitchSemitones_.load(std::memory_order_acquire);
}

void Engine::setSleepFadeGain(float gain) noexcept {
    if (!impl_ || !impl_->pipeline_)
        return;
    impl_->pipeline_->setSleepFadeGain(gain);
}

void Engine::setParametricEq(bool enabled, std::span<const ParametricBand> bands) {
    if (!impl_ || !impl_->pipeline_)
        return;
    auto s = impl_->pipeline_->dspSettings();
    s.parametricEnabled = enabled;
    s.parametricBands.assign(bands.begin(), bands.end());
    impl_->pipeline_->setDspSettings(s);
}

void Engine::parametricEq(bool& enabled, std::vector<ParametricBand>& bands) const {
    enabled = false;
    bands.clear();
    if (!impl_ || !impl_->pipeline_)
        return;
    const auto s = impl_->pipeline_->dspSettings();
    enabled = s.parametricEnabled;
    bands = s.parametricBands;
}

int64_t Engine::Impl::currentTrackId() const noexcept {
    // state_.currentTrackId is the published id: doPlayTrack() and the
    // crossfade publication write it whenever currentTrack_ changes, so the
    // lock-free reader never touches the queue-locked struct.
    return state_.currentTrackId.load(std::memory_order_acquire);
}

bool Engine::Impl::shuffle() const noexcept {
    return queue_.shuffle.load(std::memory_order_acquire);
}

kanariv::types::RepeatMode Engine::Impl::repeat() const noexcept {
    return queue_.repeat.load(std::memory_order_acquire);
}

Engine::ExpectedVoid Engine::Impl::setCallbacks(const kanariv::engine::EngineCallbacks& cbs) {
    std::lock_guard<std::mutex> lk(cbMutex_);
    callbacks_ = cbs;
    cfg_.callbacks = cbs;
    return {};
}

kanariv::utils::Expected<kanariv::engine::EngineEvent> Engine::Impl::pollEvent() {
    auto r = eventQueue_.pop();
    if (!r)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "no event"));
    return r.value();
}

Engine::ExpectedVoid Engine::Impl::drainEvents(kanariv::engine::EngineEvent* buf, size_t cap,
                                               size_t* n) {
    if (!n)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "null n"));
    *n = 0;
    if (!buf && cap != 0)
        return std::unexpected(
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "null buf"));
    size_t got = 0;
    while (got < cap) {
        auto r = eventQueue_.pop();
        if (!r)
            break;
        buf[got++] = r.value();
    }
    *n = got;
    return {};
}

std::vector<kanariv::engine::EngineEvent> Engine::Impl::drainAll() {
    std::vector<kanariv::engine::EngineEvent> out;
    while (true) {
        auto r = eventQueue_.pop();
        if (!r)
            break;
        out.push_back(r.value());
    }
    return out;
}

kanariv::utils::Expected<kanariv::engine::EngineEvent>
Engine::Impl::doPlayTrack(kanariv::types::TrackRow& t, double startSec, bool startPaused) {
    // try to open decoder path
    std::string path = t.path;
    if (!std::isfinite(startSec) || startSec < 0.0)
        startSec = 0.0;
    // lastErr_ describes *this* attempt's open failure; without the reset a
    // failure of a different kind surfaced the previous track's message.
    lastErr_.clear();
    // The shared pipeline owns the ring, sink, producer thread and position
    // clock: its control operations serialize with the producer and join the
    // device before the old graph is released, so this function only replaces
    // the engine's decoder/reader and installs a new graph. Lock order
    // queueMutex_ -> decodeMtx_ matches stop()/suspendCurrentTrack(); every
    // caller already holds the queue lock.
    pipeline_->close();
    {
        std::lock_guard<std::mutex> lk(decodeMtx_);
        decoder_.reset();
        reader_.reset();
        suspendPos_ = 0;
        // A track change cancels any armed/in-flight crossfade; otherwise the
        // stale preloaded decoder would keep mixing into the new track and
        // later be published over it.
        resetCrossfadeLocked();
#ifdef KANARIV_ENABLE_DSP
        if (stretcher_.has_value())
            stretcher_->reset();
        stretchOverflow_.clear();
#endif
    }

    // Open outside the decode lock: reading a large or unreadable file must not
    // block the monitor's position reads. The graph is closed, so no produce()
    // can observe a half-installed decoder.
    bool opened = false;
    double decodedDuration = 0.0;
    uint32_t sr = 0;
    uint32_t ch = 0;
    if (!path.empty() || t.source.kind != kanariv::types::SourceKind::Path) {
        auto rRes = openTrackReader(t);
        if (rRes) {
            auto reader = std::move(rRes.value());
            auto dRes = kanariv::media::Decoder::open(*reader, cfg_.logger);
            if (dRes) {
                auto decoder = std::move(dRes.value());
                opened = true;
                sr = decoder->sampleRate() ? decoder->sampleRate() : 48000;
                ch = decoder->channels() ? decoder->channels() : 2;
                const double rate = static_cast<double>(decoder->sampleRate());
                const uint64_t frames = decoder->totalFrames();
                decodedDuration = (frames > 0 && rate > 0.0) ? static_cast<double>(frames) / rate
                                                             : static_cast<double>(t.duration);
                if (decodedDuration <= 0.0)
                    decodedDuration = t.duration > 0.0 ? t.duration : 1.0;
                // Resume: seek before the graph exists and is prerolled, so the
                // device starts at the requested offset. Seeking after the
                // device started would leak the ring's prerolled track head.
                if (startSec > 0.0) {
                    double target = startSec;
                    if (target > decodedDuration)
                        target = decodedDuration;
                    auto sRes = decoder->seek(target);
                    if (!sRes) {
                        if (cfg_.logger)
                            cfg_.logger->warn("resume seek failed file={} pos={} err={}", path,
                                              target, sRes.error().message);
                        startSec = 0.0;
                    } else if (cfg_.logger) {
                        cfg_.logger->debug("resume seek pos={} file={}", target, path);
                    }
                }
                // Install under the lock the producer takes around decode.
                std::lock_guard<std::mutex> lk(decodeMtx_);
                decoder_ = std::move(decoder);
                reader_ = std::move(reader);
                currentTrackGainMeta_ = t;
                duration_ = decodedDuration;
                fadeSample_.store(static_cast<uint64_t>(startSec * static_cast<double>(sr)),
                                  std::memory_order_release);
                fadeInSamples_ = 0;
                fadeOutSamples_ = 0;
                fadeOutStart_ = 0;
                const int liveFadeInMs = fadeInMs_.load(std::memory_order_acquire);
                const int liveFadeOutMs = fadeOutMs_.load(std::memory_order_acquire);
                if (liveFadeInMs > 0)
                    fadeInSamples_ = static_cast<uint64_t>(liveFadeInMs) * sr / 1000;
                if (liveFadeOutMs > 0 && duration_ > 0) {
                    fadeOutSamples_ = static_cast<uint64_t>(liveFadeOutMs) * sr / 1000;
                    fadeOutStart_ = duration_ - static_cast<double>(liveFadeOutMs) / 1000.0;
                    if (fadeOutStart_ < 0.0)
                        fadeOutStart_ = 0.0;
                }
            } else {
                lastErr_ = dRes.error().message;
            }
        } else {
            lastErr_ = rRes.error().message;
        }
    }
    if (!opened) {
        const std::string msg = lastErr_.empty() ? "track file not playable: " + path : lastErr_;
        if (cfg_.logger)
            cfg_.logger->warn("track not playable file={} err={}", path, msg);
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, msg)};
    }

    auto oRes = pipeline_->open(sr, ch, source_, playback::policy::engineRingFrames(ch));
    if (!oRes) {
        lastErr_ = oRes.error().message;
        {
            std::lock_guard<std::mutex> lk(decodeMtx_);
            decoder_.reset();
            reader_.reset();
        }
        const std::string msg = lastErr_.empty() ? "audio device unavailable" : lastErr_;
        if (cfg_.logger)
            cfg_.logger->warn("audio device unavailable file={} err={}", path, msg);
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Device, msg)};
    }
    pipeline_->setGain(
        detail::replayGainLinear(replayGainMode_.load(std::memory_order_acquire), t));
    pipeline_->setPlaybackRate(playbackSpeed_.load(std::memory_order_acquire));
    pipeline_->requestPreroll();

    if (startPaused) {
        if (auto pr = pipeline_->preparePaused(); !pr) {
            pipeline_->close();
            {
                std::lock_guard<std::mutex> lk(decodeMtx_);
                decoder_.reset();
                reader_.reset();
            }
            const std::string msg = pr.error().message;
            if (cfg_.logger)
                cfg_.logger->warn("audio pause-prepare failed file={} err={}", path, msg);
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::Device, msg)};
        }
    } else if (auto pr = pipeline_->play(); !pr) {
        pipeline_->close();
        {
            std::lock_guard<std::mutex> lk(decodeMtx_);
            decoder_.reset();
            reader_.reset();
        }
        const std::string msg = pr.error().message;
        if (cfg_.logger)
            cfg_.logger->warn("audio start failed file={} err={}", path, msg);
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Device, msg)};
    }
    // Position tracking starts at the resumed offset (0 for next/prev); the
    // decoder was seeked above, so the clock only has to start there.
    pipeline_->rebase(startSec);

    // update state
    hasCurrent_.store(true, std::memory_order_release);
    markedPlayed_.store(false, std::memory_order_release);
    gaplessArmed_.store(false, std::memory_order_release);
    // The new track owns the next transition: a gap half-elapsed on the
    // outgoing track must not shorten (or skip) its own inter-track silence.
    interTrackGapArmed_.store(false, std::memory_order_release);
    // Start each track with a fresh accounting window. Without this the time
    // accumulated on the previous track carried over, so the next track was
    // marked played immediately on entry (and the skip/history window was
    // wrong). resumeAfterTagWrite() saves and restores the counters around
    // doPlayTrack(), so a tag write mid-track still keeps its progress.
    resetPlaybackAccounting();
    startedMs_.store(static_cast<int64_t>(detail::wallMs()), std::memory_order_relaxed);
    state_.currentTrackId.store(t.id, std::memory_order_release);
    state_.currentPath = t.path;
    // A reopened decoder ends any tag-write suspension (resumeAfterTagWrite).
    suspended_.store(false, std::memory_order_release);
    if (startPaused) {
        transition(kanariv::types::PlaybackState::Paused, "track loaded paused");
    } else {
        transition(kanariv::types::PlaybackState::Playing, "track started");
    }
    // This track owns the transition now; auto-advance decisions taken for the
    // previous track carry the old epoch and must not move the queue again.
    transitionEpoch_.fetch_add(1, std::memory_order_acq_rel);
    const double trackDuration = duration();
    // saveStateLocked() takes decodeMtx_ itself, so it must run without it (the
    // queue lock the caller holds is what it requires).
    if (hasDb())
        saveStateBestEffort();
    kanariv::engine::EngineEvent ev;
    ev.type = kanariv::engine::EngineEventType::TrackStarted;
    ev.track_id = t.id;
    ev.queue_id = queue_.queue_id.load(std::memory_order_relaxed);
    ev.duration = trackDuration;
    ev.position = 0;
    monCv_.notify_all();
    if (cfg_.logger)
        cfg_.logger->debug("playing track={} file={}", t.id, path);
    // The callers publish this after releasing the queue lock: pushEvent runs
    // the media-session callbacks synchronously (E8).
    return ev;
}

void Engine::Impl::pushEvent(const kanariv::engine::EngineEvent& ev) {
    // The bounded event queue is a best-effort stream for pollEvent/drainEvents
    // consumers. Nothing in the daemon drains it, so periodic Progress samples
    // fill all 64 slots after ~30 s of playback. Progress is only enqueued
    // while there is spare capacity so state transitions are not crowded out.
    const bool isProgress = ev.type == kanariv::engine::EngineEventType::Progress;
    if (!isProgress || eventQueue_.size() < eventQueue_.capacity() / 2)
        (void)eventQueue_.push(ev);

    // Callbacks are the in-process notification channel (the daemon's OS
    // media-session bridge, history, ...). They must fire regardless of the
    // diagnostic queue state: tying dispatch to a successful push would
    // silently swallow every track transition once the queue saturated, which
    // left the OS now-playing UI stuck on the previous track.
    kanariv::engine::EngineCallbacks cbsCopy;
    {
        std::lock_guard<std::mutex> lk(cbMutex_);
        cbsCopy = callbacks_;
    }
    if (ev.type == kanariv::engine::EngineEventType::TrackStarted && cbsCopy.on_track_started) {
        cbsCopy.on_track_started(ev.track_id);
    } else if (ev.type == kanariv::engine::EngineEventType::TrackEnded && cbsCopy.on_track_ended) {
        double pct = 0;
        if (ev.duration > 0) {
            pct = (ev.position / ev.duration) * 100;
            if (pct < 0)
                pct = 0;
            if (pct > 100)
                pct = 100;
        }
        cbsCopy.on_track_ended(ev.track_id, pct);
    } else if (ev.type == kanariv::engine::EngineEventType::QueueChanged &&
               cbsCopy.on_queue_changed) {
        cbsCopy.on_queue_changed(ev.queue_id);
    } else if (ev.type == kanariv::engine::EngineEventType::Error && cbsCopy.on_error) {
        cbsCopy.on_error(kanariv::utils::StatusCode::Internal, ev.msg);
    }
}

} // namespace kanariv::engine
