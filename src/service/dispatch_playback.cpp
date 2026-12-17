#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <engine/engine_access.hpp>
#include <expected>
#ifdef KANARIV_ENABLE_DSP
#include <kanariv/dsp/cava.hpp>
#include <kanariv/dsp/fft.hpp>
#endif
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <memory>
#include <mutex>
#include <optional>
#include <string_view>

#include "service_impl.hpp"

namespace kanariv::service {

using kanariv::engine::detail::EngineAccess;
using namespace kanariv::ipc;
using kanariv::ipc::Next;
using kanariv::ipc::Pause;
using kanariv::ipc::Play;
using kanariv::ipc::Prev;
using kanariv::ipc::Restart;
using kanariv::ipc::Resume;
using kanariv::ipc::Seek;
using kanariv::ipc::SeekBy;
using kanariv::ipc::StatusReq;
using kanariv::ipc::StatusWait;
using kanariv::ipc::Stop;
using kanariv::ipc::VolumeSet;

// Play command: start/resume playback of active queue
kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Play&) {
    const auto before = engine_->playbackState();
    const int64_t beforeTrack = engine_->currentTrack().id();
    const double beforePos = engine_->currentTrack().positionSeconds();
    int64_t aq = engine_->queueManager().activeQueueId();
    (void)aq;
    auto r = engine_->play();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    // Classify the transition here so clients can word the reply without a
    // second status probe (which raced other clients): a pause resumes in
    // place; a stopped session resumes only when it replays mid-track at the
    // persisted position. A stopped session that replays at the track head is
    // a new start -- "resumed" would read as "Resuming X from 00:00".
    constexpr double resumeEpsilon = 0.5;
    const double afterPos = engine_->currentTrack().positionSeconds();
    const bool resumed =
        before == kanariv::types::PlaybackState::Paused ||
        (before == kanariv::types::PlaybackState::Stopped && beforeTrack != 0 &&
         engine_->currentTrack().id() == beforeTrack && afterPos >= resumeEpsilon &&
         std::abs(afterPos - beforePos) < resumeEpsilon);
    return statusAfterChange(resumed ? "resumed" : "started");
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Pause&) {
    auto r = engine_->pause();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Resume&) {
    // Forgiving resume, resolved server-side: Playing is a no-op success the
    // reply marks "already_playing" (clients used to warn), and Stopped
    // replays the persisted track instead of failing State.
    const auto before = engine_->playbackState();
    if (before == kanariv::types::PlaybackState::Playing) {
        requestMediaSessionRefresh();
        return statusAfterChange("already_playing");
    }
    const bool wasPaused = before == kanariv::types::PlaybackState::Paused;
    auto r = wasPaused ? engine_->resume() : engine_->play();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange(wasPaused ? "resumed" : "started");
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Restart&) {
    // Restart always begins at the head of the current track. Stopped is the
    // only state without a loaded track (stop, natural end and loadState all
    // clear it), so that is the one case that starts the active queue instead
    // of seeking. Every other seek or resume failure is reported: treating it
    // as "no track" used to replay the queue and hide the real error.
    if (engine_->playbackState() == kanariv::types::PlaybackState::Stopped) {
        auto r = engine_->play();
        if (!r)
            return std::unexpected{r.error()};
        requestMediaSessionRefresh();
        return statusAfterChange();
    }
    auto seeked = engine_->seek(0.0);
    if (!seeked)
        return std::unexpected{seeked.error()};
    if (engine_->playbackState() == kanariv::types::PlaybackState::Paused) {
        auto resumed = engine_->resume();
        if (!resumed)
            return std::unexpected{resumed.error()};
    }
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Stop&) {
    auto r = engine_->stop();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Next&) {
    auto r = engine_->next();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Prev&) {
    auto r = engine_->prev();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Seek& s) {
    if (!std::isfinite(s.seconds) || s.seconds < 0) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "seek: invalid seconds")};
    }
    auto r = engine_->seek(s.seconds);
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::SeekBy& s) {
    if (!std::isfinite(s.delta)) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "seek: invalid delta")};
    }
    // Resolve the base and clamp under the dispatch lock, so a relative seek
    // cannot race another client's transport command between two roundtrips.
    double target = engine_->currentTrack().positionSeconds() + s.delta;
    if (target < 0.0)
        target = 0.0;
    auto r = engine_->seek(target);
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::StatusReq&) {
    // Pure read: never bumps the status sequence, so polling clients cannot
    // wake StatusWait waiters (S5).
    return statusResult();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::StatusWait& cmd) {
    // Normally intercepted by dispatch() so the wait does not hold the
    // dispatch mutex; kept consistent for direct callers (S5).
    waitForStatusChange(std::chrono::milliseconds(cmd.timeout_ms));
    return statusResult();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::VolumeSet& v) {
    float cur = engine_->volume();
    float target = cur;
    bool hasTarget = false;
    // Absolute 0 counts as mute (it remembers the restore level); any
    // explicit non-zero level becomes the new restore level.
    if (v.level.has_value()) {
        float lvl = *v.level;
        if (!std::isfinite(lvl)) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "volume: invalid level")};
        }
        // clamp 0-100 -> 0.0-1.0
        if (lvl < 0.0f)
            lvl = 0.0f;
        if (lvl > 100.0f)
            lvl = 100.0f;
        target = lvl / 100.0f;
        if (target <= 0.0f) {
            if (cur > 0.0f) {
                if (auto pr = EngineAccess::setPreMuteVolume(*engine_, cur); !pr)
                    return std::unexpected{pr.error()};
            }
            target = 0.0f;
        } else {
            if (auto pr = EngineAccess::setPreMuteVolume(*engine_, target); !pr)
                return std::unexpected{pr.error()};
        }
        hasTarget = true;
    }
    if (v.deltaPct.has_value()) {
        int d = *v.deltaPct;
        float curPct = cur * 100.0f;
        float np = curPct + static_cast<float>(d);
        if (np < 0.0f)
            np = 0.0f;
        if (np > 100.0f)
            np = 100.0f;
        target = np / 100.0f;
        if (target <= 0.0f) {
            if (cur > 0.0f) {
                if (auto pr = EngineAccess::setPreMuteVolume(*engine_, cur); !pr)
                    return std::unexpected{pr.error()};
            }
            target = 0.0f;
        } else {
            if (auto pr = EngineAccess::setPreMuteVolume(*engine_, target); !pr)
                return std::unexpected{pr.error()};
        }
        hasTarget = true;
    }
    if (v.mute.has_value()) {
        if (*v.mute) {
            if (cur > 0.0f) {
                if (auto pr = EngineAccess::setPreMuteVolume(*engine_, cur); !pr)
                    return std::unexpected{pr.error()};
            }
            target = 0.0f;
            hasTarget = true;
        } else {
            if (cur == 0.0f && !hasTarget) {
                target = EngineAccess::preMuteVolume(*engine_);
                hasTarget = true;
            }
        }
    }
    if (hasTarget) {
        auto r = engine_->setVolume(target);
        if (!r)
            return std::unexpected{r.error()};
    }
    requestMediaSessionRefresh();
    if (hasTarget)
        noteStateChanged();
    kanariv::ipc::VolumeInfo vi{engine_->volume(), engine_->volume() == 0.0f};
    return Result{vi};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::SpectrumReq& req) {
#ifndef KANARIV_ENABLE_DSP
    (void)req;
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "DSP support is disabled in this build")};
#else
    Spectrum sp{};
    const std::size_t bandCount = std::clamp<std::size_t>(req.bands == 0 ? 32 : req.bands, 1, 128);
    if (!engine_) {
        sp.bands.assign(bandCount, 0);
        return Result{std::move(sp)};
    }
    const bool useCava = req.backend && (*req.backend == "cava" || *req.backend == "auto");
    if (useCava) {
        constexpr std::size_t kCavaInternalBands = 128;
        std::array<float, 4096> pcm{};
        std::uint32_t sampleRate = 48000;
        std::size_t newSamples = 0;
        std::scoped_lock lock(cavaMtx_);
        if (!engine_->currentTrack().copyPcmSince(pcm, sampleRate, cavaCursor_, newSamples)) {
            lastCavaBands_.clear();
            sp.active = false;
            sp.bands.assign(bandCount, 0);
            return Result{std::move(sp)};
        }
        if (!cava_ || cava_->sampleRate() != sampleRate) {
            cava_ = std::make_unique<kanariv::dsp::cava::CavaAnalyzer>(
                static_cast<std::uint16_t>(kCavaInternalBands), sampleRate);
            lastCavaBands_.clear();
        }
        if (newSamples > 0 || lastCavaBands_.empty()) {
            lastCavaBands_ = cava_->execute(std::span<const float>(pcm.data(), newSamples));
        }
        sp.active = true;
        if (bandCount == lastCavaBands_.size()) {
            sp.bands = lastCavaBands_;
        } else if (lastCavaBands_.empty()) {
            sp.bands.assign(bandCount, 0);
        } else {
            sp.bands.resize(bandCount);
            const std::size_t srcN = lastCavaBands_.size();
            for (std::size_t i = 0; i < bandCount; ++i) {
                const std::size_t lo = (i * srcN) / bandCount;
                const std::size_t hi = std::max(lo + 1, ((i + 1) * srcN) / bandCount);
                std::uint8_t peak = 0;
                for (std::size_t j = lo; j < hi && j < srcN; ++j)
                    peak = std::max(peak, lastCavaBands_[j]);
                sp.bands[i] = peak;
            }
        }
        return Result{std::move(sp)};
    }
    std::array<float, 2048> pcm{};
    std::uint32_t sampleRate = 48000;
    if (!engine_->currentTrack().copyRecentPcm(pcm, sampleRate)) {
        sp.active = false;
        sp.bands.assign(bandCount, 0);
        return Result{std::move(sp)};
    }
    thread_local std::unique_ptr<kanariv::dsp::fft::FftPlan> plan;
    if (!plan) {
        auto created = kanariv::dsp::fft::FftPlan::createR2C(pcm.size());
        if (!created)
            return std::unexpected{created.error()};
        plan = std::move(*created);
    }
    auto bands = kanariv::dsp::fft::computeSpectrumBands(pcm, sampleRate, bandCount, *plan);
    if (!bands)
        return std::unexpected{bands.error()};
    sp.active = true;
    sp.bands = std::move(*bands);
    return Result{std::move(sp)};
#endif
}

} // namespace kanariv::service
