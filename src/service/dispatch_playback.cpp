#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <engine/engine_access.hpp>
#include <expected>
#ifdef KANARIV_ENABLE_DSP
#include <kanariv/dsp/analyzer.hpp>
#include <kanariv/dsp/fft.hpp>
#include <kanariv/dsp/visualizer.hpp>
#include <kanariv/dsp/waveform.hpp>
#endif
#include <filesystem>
#include <kanariv/config/config.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/version.hpp>
#include <memory>
#include <mutex>
#include <optional>
#include <string_view>

#include "service_impl.hpp"
#include <kanariv/dsp/autoeq_parser.hpp>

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
    stopPreview();
    auto saveResumeIfEligible = [&]() {
        auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
        if (!db || !engine_)
            return;
        const int64_t tid = engine_->currentTrack().id();
        const double dur = engine_->currentTrack().durationSeconds();
        const double pos = engine_->currentTrack().positionSeconds();
        if (tid <= 0 || dur <= 0.0)
            return;
        bool eligible = (config_.base.autoResumeMinDurationSec > 0 &&
                         dur >= static_cast<double>(config_.base.autoResumeMinDurationSec));
        if (!eligible) {
            if (auto tr = db->tracks().getTrack(tid)) {
                const auto parent = std::filesystem::path(tr->path).parent_path().string();
                if (auto prefs = db->listFolderPrefs()) {
                    for (const auto& p : *prefs) {
                        if (p.remember_position && p.path == parent) {
                            eligible = true;
                            break;
                        }
                    }
                }
            }
        }
        if (eligible) {
            const int64_t ms = (pos >= dur * 0.98) ? 0 : static_cast<int64_t>(pos * 1000.0);
            (void)db->setTrackResumePosition(tid, ms);
        }
    };
    (void)saveResumeIfEligible;
    const auto before = engine_->playbackState();
    const int64_t beforeTrack = engine_->currentTrack().id();
    const double beforePos = engine_->currentTrack().positionSeconds();
    int64_t aq = engine_->queueManager().activeQueueId();
    (void)aq;
    auto r = engine_->play();
    if (!r)
        return std::unexpected{r.error()};
    if (before == kanariv::types::PlaybackState::Stopped) {
        if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get())) {
            const int64_t tid = engine_->currentTrack().id();
            const double dur = engine_->currentTrack().durationSeconds();
            if (tid > 0 && dur > 0.0) {
                if (auto resMs = db->getTrackResumePosition(tid)) {
                    if (*resMs > 2000 && *resMs < static_cast<int64_t>(dur * 980.0)) {
                        (void)engine_->seek(static_cast<double>(*resMs) / 1000.0);
                    }
                }
            }
        }
    }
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
    if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get())) {
        const int64_t tid = engine_->currentTrack().id();
        const double dur = engine_->currentTrack().durationSeconds();
        const double pos = engine_->currentTrack().positionSeconds();
        if (tid > 0 && dur > 0.0 &&
            config_.base.autoResumeMinDurationSec > 0 &&
            dur >= static_cast<double>(config_.base.autoResumeMinDurationSec)) {
            const int64_t ms = (pos >= dur * 0.98) ? 0 : static_cast<int64_t>(pos * 1000.0);
            (void)db->setTrackResumePosition(tid, ms);
        }
    }
    auto r = engine_->pause();
    if (!r)
        return std::unexpected{r.error()};
    requestMediaSessionRefresh();
    // Mutations are real state changes: bump the status sequence so
    // StatusWait waiters observe them (S5).
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Resume&) {
    stopPreview();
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
    stopPreview();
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
    stopPreview();
    if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get())) {
        const int64_t tid = engine_->currentTrack().id();
        const double dur = engine_->currentTrack().durationSeconds();
        const double pos = engine_->currentTrack().positionSeconds();
        if (tid > 0 && dur > 0.0 &&
            config_.base.autoResumeMinDurationSec > 0 &&
            dur >= static_cast<double>(config_.base.autoResumeMinDurationSec)) {
            const int64_t ms = (pos >= dur * 0.98) ? 0 : static_cast<int64_t>(pos * 1000.0);
            (void)db->setTrackResumePosition(tid, ms);
        }
    }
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
Service::Impl::handle(const kanariv::ipc::AbRepeatSet& cmd) {
    {
        std::lock_guard<std::mutex> lk(timerMtx_);
        if (cmd.clear) {
            abPointA_.reset();
            abPointB_.reset();
            abTrackId_ = 0;
        } else {
            const int64_t tid = engine_->currentTrack().id();
            if (tid != abTrackId_) {
                abPointA_.reset();
                abPointB_.reset();
                abTrackId_ = tid;
            }
            if (cmd.point_a.has_value()) {
                if (!std::isfinite(*cmd.point_a) || *cmd.point_a < 0.0)
                    abPointA_.reset();
                else
                    abPointA_ = *cmd.point_a;
            }
            if (cmd.point_b.has_value()) {
                if (!std::isfinite(*cmd.point_b) || *cmd.point_b < 0.0)
                    abPointB_.reset();
                else
                    abPointB_ = *cmd.point_b;
            }
        }
    }
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::SleepTimerSet& cmd) {
    {
        std::lock_guard<std::mutex> lk(timerMtx_);
        if (cmd.mode == "duration" && cmd.duration_sec > 0) {
            sleepMode_ = "duration";
            sleepDeadline_ =
                std::chrono::steady_clock::now() + std::chrono::seconds(cmd.duration_sec);
            sleepTrackId_ = 0;
            sleepRemainingTracks_ = 0;
            sleepFinishTrack_ = cmd.finish_track;
            sleepFadeOutSec_ = (cmd.fade_out_sec >= 0)
                                   ? std::clamp(cmd.fade_out_sec, 0, 120)
                                   : std::clamp(config_.base.sleepFadeOutSec, 0, 120);
        } else if (cmd.mode == "tracks" && cmd.tracks_count > 0) {
            sleepMode_ = "tracks";
            sleepTrackId_ = engine_->currentTrack().id();
            sleepRemainingTracks_ = cmd.tracks_count;
            sleepFinishTrack_ = false;
            sleepFadeOutSec_ = (cmd.fade_out_sec >= 0)
                                   ? std::clamp(cmd.fade_out_sec, 0, 120)
                                   : std::clamp(config_.base.sleepFadeOutSec, 0, 120);
        } else if (cmd.mode == "end_of_track") {
            sleepMode_ = "end_of_track";
            sleepTrackId_ = engine_->currentTrack().id();
            sleepRemainingTracks_ = 1;
            sleepFinishTrack_ = false;
            sleepFadeOutSec_ = (cmd.fade_out_sec >= 0)
                                   ? std::clamp(cmd.fade_out_sec, 0, 120)
                                   : std::clamp(config_.base.sleepFadeOutSec, 0, 120);
        } else {
            sleepMode_ = "off";
            sleepTrackId_ = 0;
            sleepRemainingTracks_ = 0;
            sleepFinishTrack_ = false;
            sleepFadeOutSec_ = 0;
            if (engine_)
                engine_->setSleepFadeGain(1.0f);
        }
    }
    return statusAfterChange();
}

bool Service::Impl::tickPlaybackTimers() noexcept {
    if (!engine_)
        return false;
    bool fastLoop = false;
    std::optional<double> seekTarget;
    bool shouldPauseForSleep = false;
    bool timerStateChanged = false;
    float targetFadeGain = 1.0f;

    const auto state = engine_->playbackState();
    const int64_t curTrackId = engine_->currentTrack().id();
    const double curPos = engine_->currentTrack().positionSeconds();
    const double curDur = engine_->currentTrack().durationSeconds();

    {
        std::lock_guard<std::mutex> lk(timerMtx_);
        if (abPointA_.has_value() || abPointB_.has_value()) {
            if (state == kanariv::types::PlaybackState::Stopped ||
                (abTrackId_ != 0 && curTrackId != abTrackId_)) {
                abPointA_.reset();
                abPointB_.reset();
                abTrackId_ = 0;
                timerStateChanged = true;
            } else if (state == kanariv::types::PlaybackState::Playing && abPointA_.has_value() &&
                       abPointB_.has_value() && *abPointB_ > *abPointA_) {
                fastLoop = true;
                if (curPos >= *abPointB_) {
                    seekTarget = *abPointA_;
                }
            }
        }

        if (sleepMode_ == "duration") {
            const auto now = std::chrono::steady_clock::now();
            if (now >= sleepDeadline_) {
                if (sleepFinishTrack_ && state == kanariv::types::PlaybackState::Playing &&
                    curTrackId != 0) {
                    sleepMode_ = "end_of_track";
                    sleepTrackId_ = curTrackId;
                    sleepRemainingTracks_ = 1;
                    timerStateChanged = true;
                } else {
                    sleepMode_ = "off";
                    sleepTrackId_ = 0;
                    sleepRemainingTracks_ = 0;
                    sleepFinishTrack_ = false;
                    sleepFadeOutSec_ = 0;
                    shouldPauseForSleep = true;
                }
            } else if (!sleepFinishTrack_ && sleepFadeOutSec_ > 0 &&
                       state == kanariv::types::PlaybackState::Playing) {
                const auto remMs =
                    std::chrono::duration_cast<std::chrono::milliseconds>(sleepDeadline_ - now)
                        .count();
                const int64_t fadeMs = static_cast<int64_t>(sleepFadeOutSec_) * 1000LL;
                if (remMs <= fadeMs) {
                    const double ratio =
                        std::clamp(static_cast<double>(remMs) / static_cast<double>(fadeMs), 0.0, 1.0);
                    targetFadeGain = static_cast<float>(std::sin(ratio * 1.5707963267948966));
                    fastLoop = true;
                }
            }
        } else if (sleepMode_ == "tracks" || sleepMode_ == "end_of_track") {
            if (sleepTrackId_ == 0 && curTrackId != 0) {
                sleepTrackId_ = curTrackId;
            } else if (sleepTrackId_ != 0 && curTrackId != sleepTrackId_) {
                sleepRemainingTracks_ = std::max(0, sleepRemainingTracks_ - 1);
                sleepTrackId_ = curTrackId;
                if (sleepRemainingTracks_ <= 0 || state == kanariv::types::PlaybackState::Stopped) {
                    sleepMode_ = "off";
                    sleepTrackId_ = 0;
                    sleepRemainingTracks_ = 0;
                    sleepFinishTrack_ = false;
                    sleepFadeOutSec_ = 0;
                    shouldPauseForSleep = true;
                } else {
                    timerStateChanged = true;
                }
            }
            if (!shouldPauseForSleep && sleepRemainingTracks_ <= 1 && sleepFadeOutSec_ > 0 &&
                state == kanariv::types::PlaybackState::Playing && curDur > 0.0 && curPos >= 0.0) {
                const double remSec = curDur - curPos;
                const double fadeSec = static_cast<double>(sleepFadeOutSec_);
                if (remSec >= 0.0 && remSec <= fadeSec) {
                    const double ratio = std::clamp(remSec / fadeSec, 0.0, 1.0);
                    targetFadeGain = static_cast<float>(std::sin(ratio * 1.5707963267948966));
                    fastLoop = true;
                }
            }
        }
    }

    engine_->setSleepFadeGain(shouldPauseForSleep ? 0.0f : targetFadeGain);

    if (seekTarget.has_value()) {
        std::lock_guard<std::mutex> dlk(dispatchMtx_);
        (void)engine_->seek(*seekTarget);
        requestMediaSessionRefresh();
    }
    if (shouldPauseForSleep) {
        {
            std::lock_guard<std::mutex> dlk(dispatchMtx_);
            if (engine_->playbackState() == kanariv::types::PlaybackState::Playing)
                (void)engine_->pause();
        }
        engine_->setSleepFadeGain(1.0f);
        requestMediaSessionRefresh();
        noteStateChanged();
    } else if (timerStateChanged) {
        noteStateChanged();
    }
    return fastLoop;
}

void Service::Impl::populateTimerStatus(kanariv::ipc::Status& status) noexcept {
    std::lock_guard<std::mutex> lk(timerMtx_);
    status.ab_point_a = abPointA_;
    status.ab_point_b = abPointB_;
    status.sleep_timer_mode = sleepMode_;
    status.sleep_timer_remaining_tracks = sleepRemainingTracks_;
    status.sleep_timer_finish_track = sleepFinishTrack_;
    status.sleep_timer_fade_out_sec = (sleepMode_ == "off") ? 0 : sleepFadeOutSec_;
    if (sleepMode_ == "duration") {
        const auto now = std::chrono::steady_clock::now();
        if (sleepDeadline_ > now) {
            status.sleep_timer_remaining_sec =
                std::chrono::duration_cast<std::chrono::seconds>(sleepDeadline_ - now).count();
        } else {
            status.sleep_timer_remaining_sec = 0;
        }
    } else {
        status.sleep_timer_remaining_sec = 0;
    }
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
    using kanariv::dsp::visualizer::SpectrumVisualizer;
    using kanariv::dsp::visualizer::VisualizerBackend;

    const bool useSmart = req.backend && *req.backend == "smart";
    if (useSmart) {
        std::array<float, 4096> pcm{};
        std::uint32_t sampleRate = 48000;
        std::size_t newSamples = 0;
        std::scoped_lock lock(smartMtx_);
        if (!engine_->currentTrack().copyPcmSince(pcm, sampleRate, smartCursor_, newSamples)) {
            if (smartVis_)
                smartVis_->reset();
            sp.active = false;
            sp.bands.assign(bandCount, 0);
            return Result{std::move(sp)};
        }
        if (!smartVis_) {
            smartVis_ = std::make_unique<SpectrumVisualizer>(
                VisualizerBackend::Smart, static_cast<std::uint16_t>(bandCount), sampleRate, false);
        } else {
            smartVis_->configure(VisualizerBackend::Smart, static_cast<std::uint16_t>(bandCount),
                                 sampleRate, false);
        }
        sp.active = true;
        sp.bands = smartVis_->execute(std::span<const float>(pcm.data(), newSamples));
        return Result{std::move(sp)};
    }
    const bool useCava = req.backend && (*req.backend == "cava" || *req.backend == "auto");
    if (useCava) {
        // Interleaved stereo (L, R) frames matching official cava's default stereo
        // center-mirrored layout (cava.c:1038, 1517-1531).
        std::array<float, 8192> pcm{};
        std::uint32_t sampleRate = 48000;
        std::size_t newFrames = 0;
        std::scoped_lock lock(cavaMtx_);
        if (!engine_->currentTrack().copyStereoPcmSince(pcm, sampleRate, cavaCursor_, newFrames)) {
            if (cavaVis_)
                cavaVis_->reset();
            sp.active = false;
            sp.bands.assign(bandCount, 0);
            return Result{std::move(sp)};
        }
        const bool wantStereo = bandCount >= 2;
        if (!cavaVis_) {
            cavaVis_ = std::make_unique<SpectrumVisualizer>(
                VisualizerBackend::Cava, static_cast<std::uint16_t>(bandCount), sampleRate,
                wantStereo);
        } else {
            cavaVis_->configure(VisualizerBackend::Cava, static_cast<std::uint16_t>(bandCount),
                                sampleRate, wantStereo);
        }
        sp.active = true;
        sp.bands = cavaVis_->executeStereo(std::span<const float>(pcm.data(), newFrames * 2));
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

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::VisualizerFrameReq& req) {
#ifndef KANARIV_ENABLE_DSP
    (void)req;
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "DSP support is disabled in this build")};
#else
    using kanariv::dsp::visualizer::parseReactivityPreset;
    using kanariv::dsp::visualizer::parseVisualizerBackend;
    using kanariv::dsp::visualizer::SpectrumVisualizer;
    using kanariv::dsp::visualizer::toString;
    using kanariv::dsp::visualizer::VisualizerBackend;
    using kanariv::dsp::visualizer::VisualizerSignals;
    using kanariv::dsp::visualizer::VisualizerTracker;

    const std::size_t bandCount = std::clamp<std::size_t>(req.bands == 0 ? 32 : req.bands, 1, 128);
    const auto backend = parseVisualizerBackend(
        (req.backend && !req.backend->empty()) ? std::string_view{*req.backend} : "cava");
    const auto preset =
        parseReactivityPreset(req.reactivity ? std::string_view{*req.reactivity} : "balanced");

    VisualizerFrame out{};
    out.backend = std::string{toString(backend)};
    out.reactivity = std::string{toString(preset)};

    if (!engine_) {
        out.bands.assign(bandCount, 0);
        return Result{std::move(out)};
    }

    auto updateTracker = [&](std::uint32_t sampleRate, auto&& feedFn) -> VisualizerSignals {
        if (!visTracker_) {
            visTracker_ = std::make_unique<VisualizerTracker>(sampleRate, preset);
        } else {
            visTracker_->setSampleRate(sampleRate);
            visTracker_->setPreset(preset);
        }
        return feedFn(*visTracker_);
    };

    // Single-pass PCM capture: read the track buffer once per frame and feed both
    // the unified SpectrumVisualizer (cava/smart/fft) and raw-PCM VisualizerTracker.
    if (backend == VisualizerBackend::Smart) {
        std::array<float, 4096> pcm{};
        std::uint32_t sampleRate = 48000;
        std::size_t newSamples = 0;
        std::scoped_lock lock(smartMtx_, visMtx_);
        if (!engine_->currentTrack().copyPcmSince(pcm, sampleRate, smartCursor_, newSamples)) {
            if (smartVis_)
                smartVis_->reset();
            if (visTracker_)
                visTracker_->reset();
            out.active = false;
            out.bands.assign(bandCount, 0);
            return Result{std::move(out)};
        }
        if (!smartVis_) {
            smartVis_ = std::make_unique<SpectrumVisualizer>(
                VisualizerBackend::Smart, static_cast<std::uint16_t>(bandCount), sampleRate, false);
        } else {
            smartVis_->configure(VisualizerBackend::Smart, static_cast<std::uint16_t>(bandCount),
                                 sampleRate, false);
        }
        const std::span<const float> monoSpan(pcm.data(), newSamples);
        out.bands = smartVis_->execute(monoSpan);
        const auto signals = updateTracker(sampleRate, [&](VisualizerTracker& t) {
            return (newSamples > 0) ? t.push(monoSpan) : t.latest();
        });
        out.active = true;
        out.bass_energy = signals.bassEnergy;
        out.bass_punch = signals.bassPunch;
        out.mid_punch = signals.midPunch;
        out.high_energy = signals.highEnergy;
        out.overall_energy = signals.overallEnergy;
        return Result{std::move(out)};
    }

    if (backend == VisualizerBackend::Fft) {
        std::array<float, 4096> pcm{};
        std::uint32_t sampleRate = 48000;
        std::size_t newSamples = 0;
        std::scoped_lock lock(visMtx_);
        if (!engine_->currentTrack().copyPcmSince(pcm, sampleRate, visCursor_, newSamples)) {
            if (fftVis_)
                fftVis_->reset();
            if (visTracker_)
                visTracker_->reset();
            out.active = false;
            out.bands.assign(bandCount, 0);
            return Result{std::move(out)};
        }
        if (!fftVis_) {
            fftVis_ = std::make_unique<SpectrumVisualizer>(
                VisualizerBackend::Fft, static_cast<std::uint16_t>(bandCount), sampleRate, false);
        } else {
            fftVis_->configure(VisualizerBackend::Fft, static_cast<std::uint16_t>(bandCount),
                               sampleRate, false);
        }
        const std::span<const float> monoSpan(pcm.data(), newSamples);
        out.bands = fftVis_->execute(monoSpan);
        const auto signals = updateTracker(sampleRate, [&](VisualizerTracker& t) {
            return (newSamples > 0) ? t.push(monoSpan) : t.latest();
        });
        out.active = true;
        out.bass_energy = signals.bassEnergy;
        out.bass_punch = signals.bassPunch;
        out.mid_punch = signals.midPunch;
        out.high_energy = signals.highEnergy;
        out.overall_energy = signals.overallEnergy;
        return Result{std::move(out)};
    }

    // Default: cava stereo single-pass capture.
    std::array<float, 8192> stereoPcm{};
    std::uint32_t sampleRate = 48000;
    std::size_t newFrames = 0;
    std::scoped_lock lock(cavaMtx_, visMtx_);
    if (!engine_->currentTrack().copyStereoPcmSince(stereoPcm, sampleRate, cavaCursor_,
                                                    newFrames)) {
        if (cavaVis_)
            cavaVis_->reset();
        if (visTracker_)
            visTracker_->reset();
        out.active = false;
        out.bands.assign(bandCount, 0);
        return Result{std::move(out)};
    }
    const bool wantStereo = bandCount >= 2;
    if (!cavaVis_) {
        cavaVis_ = std::make_unique<SpectrumVisualizer>(
            VisualizerBackend::Cava, static_cast<std::uint16_t>(bandCount), sampleRate, wantStereo);
    } else {
        cavaVis_->configure(VisualizerBackend::Cava, static_cast<std::uint16_t>(bandCount),
                            sampleRate, wantStereo);
    }
    const std::span<const float> stereoSpan(stereoPcm.data(), newFrames * 2);
    out.bands = cavaVis_->executeStereo(stereoSpan);
    const auto signals = updateTracker(sampleRate, [&](VisualizerTracker& t) {
        return (newFrames > 0) ? t.pushInterleavedStereo(stereoSpan) : t.latest();
    });
    out.active = true;
    out.bass_energy = signals.bassEnergy;
    out.bass_punch = signals.bassPunch;
    out.mid_punch = signals.midPunch;
    out.high_energy = signals.highEnergy;
    out.overall_energy = signals.overallEnergy;
    return Result{std::move(out)};
#endif
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::AudioFeaturesReq&) {
#ifndef KANARIV_ENABLE_DSP
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "DSP support is disabled in this build")};
#else
    AudioFeatures out{};
    if (!engine_)
        return Result{out};
    std::array<float, 4096> pcm{};
    std::uint32_t sampleRate = 48000;
    std::size_t newSamples = 0;
    std::scoped_lock lock(analyzerMtx_);
    if (!engine_->currentTrack().copyPcmSince(pcm, sampleRate, analyzerCursor_, newSamples)) {
        out.active = false;
        return Result{out};
    }
    if (!analyzer_ ||
        std::fabs(analyzer_->config().sampleRate - static_cast<float>(sampleRate)) > 1.0f) {
        kanariv::dsp::analyzer::AnalyzerConfig cfg{};
        cfg.sampleRate = static_cast<float>(sampleRate);
        cfg.fftSize = 1024;
        cfg.hopSize = 256;
        auto created = kanariv::dsp::analyzer::AudioAnalyzer::create(cfg);
        if (!created)
            return std::unexpected{created.error()};
        analyzer_ = std::move(*created);
    }
    if (newSamples > 0)
        (void)analyzer_->push(std::span<const float>(pcm.data(), newSamples));
    const auto f = analyzer_->latest();
    out.active = true;
    out.bands = f.bands.asArray();
    out.envelopes = f.envelopes.asArray();
    out.harmonic_bands = f.harmonicBands.asArray();
    out.percussive_bands = f.percussiveBands.asArray();
    out.harmonic_energy = f.harmonicEnergy;
    out.percussive_energy = f.percussiveEnergy;
    out.harmonic_ratio = f.harmonicRatio;
    out.kick_strength = f.onsets.kick.strength;
    out.kick_triggered = f.onsets.kick.triggered;
    out.snare_strength = f.onsets.snare.strength;
    out.snare_triggered = f.onsets.snare.triggered;
    out.hat_strength = f.onsets.hat.strength;
    out.hat_triggered = f.onsets.hat.triggered;
    out.overall_strength = f.onsets.overall.strength;
    out.overall_triggered = f.onsets.overall.triggered;
    out.centroid_hz = f.spectral.centroidHz;
    out.flatness = f.spectral.flatness;
    out.rolloff_hz = f.spectral.rolloffHz;
    out.rms = f.spectral.rms;
    out.peak = f.spectral.peak;
    out.crest_factor = f.spectral.crestFactor;
    out.bpm = f.beat.bpm;
    out.beat_confidence = f.beat.confidence;
    out.beat_phase = f.beat.phase;
    out.frame_index = f.frameIndex;
    return Result{out};
#endif
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BuildInfoReq&) {
    BuildInfo bi{};
    bi.json = kanariv_build_info_json();
    return Result{bi};
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::DspGet&) {
    DspSettings ds{};
    if (engine_) {
        std::uint8_t cf = 0;
        engine_->dspSettings(ds.eq_enabled, ds.limiter_enabled, ds.preamp_db, ds.gains_db,
                             ds.balance, ds.mono, cf);
        ds.crossfeed_preset = static_cast<int>(cf);
        ds.speed = engine_->playbackSpeed();
        ds.pitch_semitones = engine_->playbackPitchSemitones();
        std::vector<kanariv::engine::Engine::ParametricBand> pb;
        engine_->parametricEq(ds.parametric_enabled, pb);
        ds.parametric_bands.reserve(pb.size());
        for (const auto& b : pb) {
            ds.parametric_bands.push_back(ParametricBandResult{
                .type = b.type,
                .frequency_hz = b.frequencyHz,
                .q = b.q,
                .gain_db = b.gainDb,
                .enabled = b.enabled,
            });
        }
    } else {
        ds.eq_enabled = config_.base.eqEnabled;
        ds.limiter_enabled = config_.base.limiterEnabled;
        ds.preamp_db = config_.base.eqPreampDb;
        ds.gains_db = config_.base.eqBands;
        ds.balance = config_.base.balance;
        ds.mono = config_.base.mono;
        ds.crossfeed_preset = config_.base.crossfeedPreset;
    }
    return Result{ds};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DspSet& req) {
    DspSettings ds{};
    ds.eq_enabled = req.eq_enabled;
    ds.limiter_enabled = req.limiter_enabled;
    ds.preamp_db = std::clamp(req.preamp_db, -36.0, 24.0);
    for (std::size_t i = 0; i < 10; ++i)
        ds.gains_db[i] = std::clamp(req.gains_db[i], -24.0, 24.0);
    ds.balance = std::clamp(req.balance, -1.0f, 1.0f);
    ds.mono = req.mono;
    ds.crossfeed_preset = std::clamp(req.crossfeed_preset, 0, 3);
    ds.speed = std::clamp(req.speed, 0.5, 2.0);
    ds.pitch_semitones = std::clamp(req.pitch_semitones, -12.0, 12.0);
    ds.parametric_enabled = req.parametric_enabled;
    ds.parametric_bands.reserve(req.parametric_bands.size());
    std::vector<kanariv::engine::Engine::ParametricBand> engineBands;
    engineBands.reserve(req.parametric_bands.size());
    for (const auto& b : req.parametric_bands) {
        const double freq = std::clamp(b.frequency_hz, 20.0, 20000.0);
        const double q = std::clamp(b.q, 0.1, 20.0);
        const double gainDb = std::clamp(b.gain_db, -24.0, 24.0);
        ds.parametric_bands.push_back(ParametricBandResult{
            .type = b.type,
            .frequency_hz = freq,
            .q = q,
            .gain_db = gainDb,
            .enabled = b.enabled,
        });
        engineBands.push_back(kanariv::engine::Engine::ParametricBand{
            .type = b.type,
            .frequencyHz = freq,
            .q = q,
            .gainDb = gainDb,
            .enabled = b.enabled,
        });
    }

    config_.base.eqEnabled = ds.eq_enabled;
    config_.base.limiterEnabled = ds.limiter_enabled;
    config_.base.eqPreampDb = ds.preamp_db;
    config_.base.eqBands = ds.gains_db;
    config_.base.balance = ds.balance;
    config_.base.mono = ds.mono;
    config_.base.crossfeedPreset = ds.crossfeed_preset;
    if (engine_) {
        engine_->setDspSettings(ds.eq_enabled, ds.limiter_enabled, ds.preamp_db, ds.gains_db,
                                ds.balance, ds.mono,
                                static_cast<std::uint8_t>(ds.crossfeed_preset));
        engine_->setPlaybackSpeed(ds.speed);
        engine_->setPlaybackPitchSemitones(ds.pitch_semitones);
        engine_->setParametricEq(ds.parametric_enabled, engineBands);
    }
    if (!config_.base.configPath.empty())
        (void)kanariv::config::saveConfig(config_.base);
    return Result{ds};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::EqPresetList&) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto r = db->eqPresets().list();
    if (!r)
        return std::unexpected{r.error()};
    EqPresets out{};
    out.presets.reserve(r->size());
    for (auto& p : *r) {
        out.presets.push_back(EqPresetItem{
            .id = p.id,
            .name = std::move(p.name),
            .bands_json = std::move(p.bandsJson),
        });
    }
    return Result{std::move(out)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::EqPresetSave& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto saved = db->eqPresets().save(req.name, req.bands_json);
    if (!saved)
        return std::unexpected{saved.error()};
    return handle(EqPresetList{});
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::EqImportAutoEq& req) {
    auto parsed = kanariv::dsp::eq::parseAutoEqText(req.text, req.name);
    if (!parsed)
        return std::unexpected{parsed.error()};

    auto typeName = [](kanariv::dsp::eq::BiquadType t) -> std::string {
        switch (t) {
        case kanariv::dsp::eq::BiquadType::LowPass:
            return "low_pass";
        case kanariv::dsp::eq::BiquadType::HighPass:
            return "high_pass";
        case kanariv::dsp::eq::BiquadType::BandPass:
            return "band_pass";
        case kanariv::dsp::eq::BiquadType::Notch:
            return "notch";
        case kanariv::dsp::eq::BiquadType::LowShelf:
            return "low_shelf";
        case kanariv::dsp::eq::BiquadType::HighShelf:
            return "high_shelf";
        case kanariv::dsp::eq::BiquadType::Peaking:
        default:
            return "peaking";
        }
    };

    kanariv::utils::Json presetObj;
    presetObj["preamp_db"] = parsed->preampDb;
    presetObj["parametric_enabled"] = true;
    presetObj["parametric_bands"] = kanariv::utils::Json::array();
    std::vector<ParametricBandSpec> specs;
    specs.reserve(parsed->bands.size());
    for (const auto& b : parsed->bands) {
        const std::string t = typeName(b.params.type);
        specs.push_back(ParametricBandSpec{
            .type = t,
            .frequency_hz = b.params.frequencyHz,
            .q = b.params.q,
            .gain_db = b.params.gainDb,
            .enabled = b.enabled,
        });
        kanariv::utils::Json jb;
        jb["type"] = t;
        jb["frequency_hz"] = b.params.frequencyHz;
        jb["q"] = b.params.q;
        jb["gain_db"] = b.params.gainDb;
        jb["enabled"] = b.enabled;
        presetObj["parametric_bands"].push_back(jb);
    }

    if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get())) {
        (void)db->eqPresets().save(parsed->name, presetObj.dump());
    }

    if (req.apply_now) {
        DspSet set{};
        if (engine_) {
            bool curEq = false;
            std::uint8_t curCf = 0;
            double curPreamp = 0.0;
            engine_->dspSettings(curEq, set.limiter_enabled, curPreamp, set.gains_db, set.balance,
                                 set.mono, curCf);
            set.eq_enabled = curEq;
            set.crossfeed_preset = static_cast<int>(curCf);
            set.speed = engine_->playbackSpeed();
            set.pitch_semitones = engine_->playbackPitchSemitones();
        } else {
            set.eq_enabled = config_.base.eqEnabled;
            set.limiter_enabled = config_.base.limiterEnabled;
            set.gains_db = config_.base.eqBands;
            set.balance = config_.base.balance;
            set.mono = config_.base.mono;
            set.crossfeed_preset = config_.base.crossfeedPreset;
        }
        set.preamp_db = parsed->preampDb;
        set.parametric_enabled = true;
        set.parametric_bands = std::move(specs);
        return handle(set);
    }
    return handle(DspGet{});
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::EqPresetLoad& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto got = db->eqPresets().get(req.name);
    if (!got)
        return std::unexpected{got.error()};
    auto parsed = kanariv::utils::Json::parse(got->bandsJson);
    if (!parsed.isArray())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt,
                                                         "invalid eq preset bands_json")};
    DspSet set{};
    set.eq_enabled = true;
    if (engine_) {
        bool curEq = false;
        std::uint8_t curCf = 0;
        engine_->dspSettings(curEq, set.limiter_enabled, set.preamp_db, set.gains_db, set.balance,
                             set.mono, curCf);
        set.crossfeed_preset = static_cast<int>(curCf);
        set.speed = engine_->playbackSpeed();
        std::vector<kanariv::engine::Engine::ParametricBand> pb;
        engine_->parametricEq(set.parametric_enabled, pb);
        set.parametric_bands.reserve(pb.size());
        for (const auto& b : pb) {
            set.parametric_bands.push_back(ParametricBandSpec{
                .type = b.type,
                .frequency_hz = b.frequencyHz,
                .q = b.q,
                .gain_db = b.gainDb,
                .enabled = b.enabled,
            });
        }
    } else {
        set.limiter_enabled = config_.base.limiterEnabled;
        set.preamp_db = config_.base.eqPreampDb;
        set.balance = config_.base.balance;
        set.mono = config_.base.mono;
        set.crossfeed_preset = config_.base.crossfeedPreset;
    }
    set.gains_db.fill(0.0);
    const std::size_t n = std::min<std::size_t>(parsed.size(), 10);
    for (std::size_t i = 0; i < n; ++i) {
        if (auto e = parsed.at(i); e && e->isNumber())
            set.gains_db[i] = std::clamp(e->getOrThrow<double>(), -24.0, 24.0);
    }
    return handle(set);
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::EqPresetDelete& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto r = db->eqPresets().remove(req.name);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::WaveformGet& req) {
#ifndef KANARIV_ENABLE_DSP
    (void)req;
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "DSP support is disabled in this build")};
#else
    const int buckets = std::clamp(req.buckets, 8, 512);
    std::string path;
    if (req.path && !req.path->empty()) {
        path = *req.path;
    } else if (engine_) {
        const std::int64_t tid = engine_->currentTrack().id();
        auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
        if (tid > 0 && db) {
            if (auto t = db->tracks().getTrack(tid); t) {
                path = t->path;
            }
        }
    }
    if (path.empty()) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "no track path for waveform")};
    }

    const auto key = std::make_pair(path, buckets);
    {
        std::lock_guard<std::mutex> lk(waveformMtx_);
        for (const auto& entry : waveformCache_) {
            if (entry.first == key) {
                return Result{entry.second};
            }
        }
    }

    auto readerRes = kanariv::media::FileReader::open(std::filesystem::path{path});
    if (!readerRes)
        return std::unexpected{readerRes.error()};
    auto decRes = kanariv::media::Decoder::open(**readerRes);
    if (!decRes)
        return std::unexpected{decRes.error()};
    auto& decoder = *decRes.value();
    const std::size_t ch = decoder.channels() ? decoder.channels() : 2;

    // Decode into compact block peaks (one mono peak per 1024-frame block) so even
    // multi-hour lossless tracks use tiny RAM, then run computeOverview().
    constexpr std::size_t kChunkFrames = 4096;
    constexpr std::size_t kSubBlockFrames = 1024;
    std::vector<float> pcm(kChunkFrames * ch);
    std::vector<float> monoEnvelope;
    std::uint64_t totalFrames = 0;

    while (true) {
        const std::size_t got = decoder.decode(std::span<float>(pcm.data(), pcm.size()));
        if (got == 0)
            break;
        totalFrames += got;
        for (std::size_t off = 0; off < got; off += kSubBlockFrames) {
            const std::size_t end = (std::min)(off + kSubBlockFrames, got);
            float blkPeak = 0.0f;
            for (std::size_t f = off; f < end; ++f) {
                const std::size_t base = f * ch;
                for (std::size_t c = 0; c < ch; ++c) {
                    const float a = std::abs(pcm[base + c]);
                    if (a > blkPeak)
                        blkPeak = a;
                }
            }
            monoEnvelope.push_back(blkPeak);
        }
    }

    WaveformData out{};
    out.path = path;
    out.total_frames = totalFrames;
    if (!monoEnvelope.empty()) {
        auto ov = kanariv::dsp::waveform::computeOverview(
            std::span<const float>(monoEnvelope.data(), monoEnvelope.size()), 1,
            static_cast<std::size_t>(buckets));
        if (!ov)
            return std::unexpected{ov.error()};
        out.global_peak = ov->globalPeak;
        out.peaks = ov->normalizedPeaks();
    } else {
        out.peaks.assign(static_cast<std::size_t>(buckets), 0);
    }

    {
        std::lock_guard<std::mutex> lk(waveformMtx_);
        constexpr std::size_t kMaxCachedWaveforms = 32;
        if (waveformCache_.size() >= kMaxCachedWaveforms)
            waveformCache_.erase(waveformCache_.begin());
        waveformCache_.emplace_back(key, out);
    }
    return Result{std::move(out)};
#endif
}

} // namespace kanariv::service
