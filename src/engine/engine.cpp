#include <algorithm>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <thread>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

#include "engine_access.hpp"
#include "engine_impl.hpp"
#include "replay_gain.hpp"

namespace kanariv::engine {

Engine::Engine(const kanariv::engine::EngineConfig& cfg)
    : impl_(std::make_unique<Impl>(cfg)),
      queueManager_(std::unique_ptr<QueueManager>(new QueueManager(*this))) {}

Engine::ExpectedVoid Engine::attachStorage(kanariv::contracts::Storage storage) {
    return impl_->attachStorage(std::move(storage));
}

void Engine::shutdown() {
    impl_->shutdown();
}

Engine::ExpectedVoid Engine::play() {
    return impl_->play();
}

Engine::ExpectedVoid Engine::playEntry(int64_t entryId) {
    return impl_->playEntry(entryId);
}

Engine::ExpectedVoid Engine::playTrack(int64_t trackId) {
    return impl_->playTrack(trackId);
}

Engine::ExpectedVoid Engine::pause() {
    return impl_->pause();
}

Engine::ExpectedVoid Engine::resume() {
    return impl_->resume();
}

Engine::ExpectedVoid Engine::stop() {
    return impl_->stop();
}

Engine::ExpectedVoid Engine::seek(double seconds) {
    return impl_->seek(seconds);
}

Engine::ExpectedVoid Engine::setVolume(float g) {
    return impl_->setVolume(g);
}

float Engine::volume() const noexcept {
    return impl_->volume();
}

kanariv::types::PlaybackState Engine::playbackState() const noexcept {
    return impl_->state();
}

QueueManager& Engine::queueManager() noexcept {
    return *queueManager_;
}

const QueueManager& Engine::queueManager() const noexcept {
    return *queueManager_;
}

CurrentTrackView Engine::currentTrack() const noexcept {
    return CurrentTrackView(*this);
}

EngineEventBus Engine::events() noexcept {
    return EngineEventBus(*this);
}

Engine::ExpectedVoid Engine::next() {
    return impl_->next();
}

Engine::ExpectedVoid Engine::prev() {
    return impl_->prev();
}

std::optional<kanariv::types::TrackRow> Engine::peekNext() const {
    return impl_->peekNext();
}

std::optional<kanariv::types::TrackRow> Engine::peekPrev() const {
    return impl_->peekPrev();
}

void Engine::setSourceResolver(SourceResolver resolver) {
    impl_->setSourceResolver(std::move(resolver));
}

void Engine::setPlaybackPolicy(const PlaybackPolicy& policy) noexcept {
    impl_->setPlaybackPolicy(policy);
}

Engine::PlaybackPolicy Engine::playbackPolicy() const noexcept {
    return impl_->playbackPolicy();
}

Engine::ExpectedVoid Engine::tick() {
    return impl_->tick();
}

int64_t CurrentTrackView::id() const noexcept {
    return engine_.impl_->currentTrackId();
}

double CurrentTrackView::positionSeconds() const noexcept {
    return engine_.impl_->position();
}

double CurrentTrackView::durationSeconds() const noexcept {
    return engine_.impl_->duration();
}

bool CurrentTrackView::copyRecentPcm(std::span<float> out,
                                     std::uint32_t& sampleRateOut) const noexcept {
    return engine_.impl_->copyRecentPcm(out, sampleRateOut);
}

bool CurrentTrackView::copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                    std::uint64_t& cursor, std::size_t& countOut) const noexcept {
    return engine_.impl_->copyPcmSince(out, sampleRateOut, cursor, countOut);
}

bool CurrentTrackView::copyStereoPcmSince(std::span<float> out, std::uint32_t& sampleRateOut,
                                          std::uint64_t& cursor,
                                          std::size_t& framesOut) const noexcept {
    return engine_.impl_->copyStereoPcmSince(out, sampleRateOut, cursor, framesOut);
}

Engine::ExpectedVoid EngineEventBus::setCallbacks(const kanariv::engine::EngineCallbacks& cbs) {
    return engine_.impl_->setCallbacks(cbs);
}

kanariv::utils::Expected<kanariv::engine::EngineEvent> EngineEventBus::poll() {
    return engine_.impl_->pollEvent();
}

Engine::ExpectedVoid EngineEventBus::drain(kanariv::engine::EngineEvent* buf, size_t cap,
                                           size_t* n) {
    return engine_.impl_->drainEvents(buf, cap, n);
}

std::vector<kanariv::engine::EngineEvent> EngineEventBus::drainAll() {
    return engine_.impl_->drainAll();
}

Engine::ExpectedEngine Engine::create(const kanariv::engine::EngineConfig& cfg) {
    auto e = std::unique_ptr<Engine>(new Engine(cfg));
    auto err = e->impl_->init();
    if (err)
        return std::unexpected(*err);
    if (cfg.logger)
        cfg.logger->debug("engine created monitor={}", cfg.enableMonitorThread);
    return e;
}

Engine::~Engine() {
    shutdown();
}

void Engine::Impl::shutdown() {
    // stop monitor
    monRun_.store(false, std::memory_order_release);
    monCv_.notify_all();
    if (monitorThread_.joinable()) {
        monitorThread_.request_stop();
        monCv_.notify_all();
        monitorThread_.join();
    }
    // Freeze the clock before the graph goes: a closed pipeline reports 0, and
    // this is the position the next session resumes from. A second shutdown
    // (the destructor always calls one) has no graph left and must not
    // overwrite the saved position with that zero.
    if (!pipeline_)
        return;
    const int64_t liveMs = static_cast<int64_t>(position() * 1000.0);
    // Quiesce the producer and release the sink before the decoder (the
    // producer decodes under decodeMtx_, the callback reads the ring).
    pipeline_->close();
    // persist state and transition to Stopped while pipeline_ is still joined below.
    {
        std::lock_guard<detail::QueueLock> qlk(queueMutex_);
        transition(kanariv::types::PlaybackState::Stopped, "shutdown");
        if (hasDb()) {
            saveStateBestEffort(liveMs);
        }
    }
    // Join the parked producer thread BEFORE dropping decoder_/reader_ so no
    // in-flight produce() can observe freed decoder state or null pipeline_.
    auto deadPipeline = std::move(pipeline_);
    deadPipeline.reset();
    {
        std::lock_guard<std::mutex> lk(decodeMtx_);
        decoder_.reset();
        reader_.reset();
        resetCrossfadeLocked();
    }
    source_.reset();
}

Engine::Impl::Impl(const kanariv::engine::EngineConfig& cfg) : cfg_(cfg), state_{}, queue_{} {
    cfg_.pollMs = cfg.pollMs ? cfg.pollMs : 10;
    cfg_.gaplessMs = std::clamp(cfg.gaplessMs > 0 ? cfg.gaplessMs : 300, 0, 2000);
    cfg_.historyThresholdPct =
        std::clamp(cfg.historyThresholdPct > 0 ? cfg.historyThresholdPct : 60, 1, 100);
    cfg_.historyThresholdSecs =
        std::clamp(cfg.historyThresholdSecs > 0 ? cfg.historyThresholdSecs : 90, 1, 3600);
    cfg_.fadeInMs = std::clamp(cfg.fadeInMs, 0, 30000);
    cfg_.fadeOutMs = std::clamp(cfg.fadeOutMs, 0, 30000);
    cfg_.crossfadeMs = std::clamp(cfg.crossfadeMs, 0, 30000);
    cfg_.interTrackGapMs = std::clamp(cfg.interTrackGapMs, 0, 30000);
    replayGainMode_.store(cfg_.replayGain, std::memory_order_relaxed);
    fadeInMs_.store(cfg_.fadeInMs, std::memory_order_relaxed);
    fadeOutMs_.store(cfg_.fadeOutMs, std::memory_order_relaxed);
    crossfadeMs_.store(cfg_.crossfadeMs, std::memory_order_relaxed);
    interTrackGapMs_.store(cfg_.interTrackGapMs, std::memory_order_relaxed);
    gaplessMs_.store(cfg_.gaplessMs, std::memory_order_relaxed);
    historyThresholdPct_.store(cfg_.historyThresholdPct, std::memory_order_relaxed);
    historyThresholdSecs_.store(cfg_.historyThresholdSecs, std::memory_order_relaxed);
    state_.volume = 1.0f;
    volume_.store(1.0f, std::memory_order_relaxed);
    state_.repeatMode = kanariv::types::RepeatMode::Off;
    queue_.repeat = kanariv::types::RepeatMode::Off;
    queue_.queue_id = 1;
    transition(kanariv::types::PlaybackState::Stopped, "init");
    hasCurrent_.store(false, std::memory_order_release);
    markedPlayed_.store(false, std::memory_order_release);
    resetPlaybackAccounting();
    gaplessArmed_.store(false, std::memory_order_release);
    lastProgressMs_.store(0, std::memory_order_release);
    fadeSample_.store(0, std::memory_order_release);
    fadeInSamples_ = 0;
    fadeOutSamples_ = 0;
    fadeOutStart_ = 0;
    interTrackGapArmed_.store(false, std::memory_order_release);
    interTrackGapStartMs_ = 0;
    crossfadeActive_ = false;
    crossfadePending_ = false;
    crossfadeSamples_ = 0;
    crossfadeSample_ = 0;
    // callbacks from config
    callbacks_ = cfg.callbacks;
    // The shared playback pipeline owns the ring, sink and producer thread for
    // the engine's whole lifetime; open() installs a graph per track.
    source_ = std::make_shared<EngineSource>(*this);
    kanariv::player::detail::PipelineConfig pcfg;
    pcfg.volume = volume_.load(std::memory_order_relaxed);
    pcfg.logger = cfg_.logger;
    pcfg.deviceId = cfg_.device;
    pcfg.deviceName = cfg_.deviceName;
    pcfg.enableProducerThread = cfg_.enableProducerThread;
    pcfg.useNullBackend = cfg_.useNullBackend;
    pipeline_ = std::make_unique<kanariv::player::detail::Pipeline>(std::move(pcfg));
}

std::optional<kanariv::utils::Error> Engine::Impl::init() {
    // start monitor thread if enabled
    if (cfg_.enableMonitorThread) {
        monRun_.store(true, std::memory_order_release);
        monitorThread_ = std::jthread([this](std::stop_token st) { monitorLoop(st); });
    }
    return std::nullopt;
}

bool Engine::Impl::hasDb() const noexcept {
    return storageReady_.load(std::memory_order_acquire) && storage_.hasQueues() &&
           storage_.queues->isOpen();
}

void Engine::Impl::setPlaybackPolicy(const Engine::PlaybackPolicy& policy) noexcept {
    const int fadeIn = std::clamp(policy.fadeInMs, 0, 30000);
    const int fadeOut = std::clamp(policy.fadeOutMs, 0, 30000);
    const int crossfade = std::clamp(policy.crossfadeMs, 0, 30000);
    const int gap = std::clamp(policy.interTrackGapMs, 0, 30000);
    const int gapless = std::clamp(policy.gaplessMs, 0, 2000);
    const int histPct = std::clamp(policy.historyThresholdPct, 1, 100);
    const int histSecs = std::clamp(policy.historyThresholdSecs, 1, 3600);
    replayGainMode_.store(policy.replayGain, std::memory_order_release);
    fadeInMs_.store(fadeIn, std::memory_order_release);
    fadeOutMs_.store(fadeOut, std::memory_order_release);
    crossfadeMs_.store(crossfade, std::memory_order_release);
    interTrackGapMs_.store(gap, std::memory_order_release);
    gaplessMs_.store(gapless, std::memory_order_release);
    historyThresholdPct_.store(histPct, std::memory_order_release);
    historyThresholdSecs_.store(histSecs, std::memory_order_release);
    if (crossfade == 0) {
        crossfadePending_.store(false, std::memory_order_release);
    }
    std::lock_guard<std::mutex> lk(decodeMtx_);
    cfg_.replayGain = policy.replayGain;
    cfg_.fadeInMs = fadeIn;
    cfg_.fadeOutMs = fadeOut;
    cfg_.crossfadeMs = crossfade;
    cfg_.interTrackGapMs = gap;
    cfg_.gaplessMs = gapless;
    cfg_.historyThresholdPct = histPct;
    cfg_.historyThresholdSecs = histSecs;
    if (decoder_) {
        const uint32_t sr = decoder_->sampleRate();
        fadeInSamples_ = fadeIn > 0 && sr > 0 ? static_cast<uint64_t>(fadeIn) * sr / 1000 : 0;
        if (fadeOut > 0 && sr > 0 && duration_ > 0.0) {
            fadeOutSamples_ = static_cast<uint64_t>(fadeOut) * sr / 1000;
            fadeOutStart_ = duration_ - static_cast<double>(fadeOut) / 1000.0;
            if (fadeOutStart_ < 0.0)
                fadeOutStart_ = 0.0;
        } else {
            fadeOutSamples_ = 0;
            fadeOutStart_ = 0.0;
        }
        if (pipeline_) {
            pipeline_->setGain(detail::replayGainLinear(policy.replayGain, currentTrackGainMeta_));
        }
    }
}

Engine::PlaybackPolicy Engine::Impl::playbackPolicy() const noexcept {
    return Engine::PlaybackPolicy{
        .replayGain = replayGainMode_.load(std::memory_order_acquire),
        .fadeInMs = fadeInMs_.load(std::memory_order_acquire),
        .fadeOutMs = fadeOutMs_.load(std::memory_order_acquire),
        .crossfadeMs = crossfadeMs_.load(std::memory_order_acquire),
        .interTrackGapMs = interTrackGapMs_.load(std::memory_order_acquire),
        .gaplessMs = gaplessMs_.load(std::memory_order_acquire),
        .historyThresholdPct = historyThresholdPct_.load(std::memory_order_acquire),
        .historyThresholdSecs = historyThresholdSecs_.load(std::memory_order_acquire),
    };
}

void Engine::Impl::setSourceResolver(Engine::SourceResolver resolver) {
    std::lock_guard<std::mutex> lk(resolverMtx_);
    sourceResolver_ = std::move(resolver);
}

Engine::ExpectedVoid Engine::Impl::tick() {
    if (pipeline_ && !cfg_.enableProducerThread) {
        pipeline_->pump();
    }
    engineTick();
    return {};
}

kanariv::utils::Expected<std::unique_ptr<kanariv::media::Reader>>
Engine::Impl::openTrackReader(const kanariv::types::TrackRow& track) {
    Engine::SourceResolver resolver;
    {
        std::lock_guard<std::mutex> lk(resolverMtx_);
        resolver = sourceResolver_;
    }
    if (resolver) {
        auto res = resolver(track);
        if (res || res.error().code != kanariv::utils::StatusCode::NotFound) {
            return res;
        }
    }
    return kanariv::media::FileReader::open(kanariv::utils::detail::pathFromUtf8(track.path));
}

// EngineAccess forwarders -- defined here where Impl is complete.
Engine::ExpectedVoid detail::EngineAccess::suspendCurrentTrack(Engine& eng) {
    return eng.impl_->suspendCurrentTrack();
}

Engine::ExpectedVoid detail::EngineAccess::resumeAfterTagWrite(Engine& eng,
                                                               const kanariv::types::TrackRow& t,
                                                               double pos, bool wasPaused) {
    return eng.impl_->resumeAfterTagWrite(t, pos, wasPaused);
}

float detail::EngineAccess::preMuteVolume(const Engine& eng) noexcept {
    return eng.impl_->preMuteVolume();
}

Engine::ExpectedVoid detail::EngineAccess::setPreMuteVolume(Engine& eng, float g) {
    return eng.impl_->setPreMuteVolume(g);
}

} // namespace kanariv::engine
