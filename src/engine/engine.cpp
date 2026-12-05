#include <atomic>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/engine/config.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/types/db.hpp>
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

namespace kanariv::engine {

Engine::Engine(const kanariv::engine::EngineConfig& cfg) : impl_(std::make_unique<Impl>(cfg)) {}

Engine::ExpectedVoid Engine::attachStorage(kanariv::contracts::Storage storage) {
    return impl_->attachStorage(std::move(storage));
}

void Engine::shutdown() {
    impl_->shutdown();
}

Engine::ExpectedVoid Engine::play(int64_t queueId) {
    return impl_->play(queueId);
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

kanariv::types::PlaybackState Engine::state() const noexcept {
    return impl_->state();
}

double Engine::duration() const noexcept {
    return impl_->duration();
}

double Engine::position() const noexcept {
    return impl_->position();
}

bool Engine::copyRecentPcm(std::span<float> out, std::uint32_t& sampleRateOut) const noexcept {
    return impl_->copyRecentPcm(out, sampleRateOut);
}

bool Engine::copyPcmSince(std::span<float> out, std::uint32_t& sampleRateOut, std::uint64_t& cursor,
                          std::size_t& countOut) const noexcept {
    return impl_->copyPcmSince(out, sampleRateOut, cursor, countOut);
}

int64_t Engine::currentTrackId() const noexcept {
    return impl_->currentTrackId();
}

bool Engine::shuffle() const noexcept {
    return impl_->shuffle();
}

kanariv::types::RepeatMode Engine::repeat() const noexcept {
    return impl_->repeat();
}

kanariv::utils::Expected<kanariv::types::LibraryStats> Engine::stats() {
    return impl_->stats();
}

kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>> Engine::listHistory(int limit) {
    return impl_->listHistory(limit);
}

kanariv::utils::Expected<void> Engine::clearHistory() {
    return impl_->clearHistory();
}

Engine::ExpectedVoid Engine::setShuffle(bool on) {
    return impl_->setShuffle(on);
}

Engine::ExpectedVoid Engine::toggleShuffle() {
    return impl_->setShuffle(std::nullopt);
}

Engine::ExpectedVoid Engine::setRepeat(kanariv::types::RepeatMode m) {
    return impl_->setRepeat(m);
}

int64_t Engine::activeQueueId() const noexcept {
    return impl_->activeQueueId();
}

Engine::ExpectedVoid Engine::switchQueue(int64_t qid) {
    return impl_->switchQueue(qid);
}

Engine::ExpectedVoid Engine::next() {
    return impl_->next();
}

Engine::ExpectedVoid Engine::prev() {
    return impl_->prev();
}

Engine::ExpectedVoid Engine::setCallbacks(const kanariv::engine::EngineCallbacks& cbs) {
    return impl_->setCallbacks(cbs);
}

void Engine::setSourceResolver(SourceResolver resolver) {
    impl_->setSourceResolver(std::move(resolver));
}

Engine::ExpectedVoid Engine::tick() {
    return impl_->tick();
}

kanariv::utils::Expected<kanariv::engine::EngineEvent> Engine::pollEvent() {
    return impl_->pollEvent();
}

Engine::ExpectedVoid Engine::drainEvents(kanariv::engine::EngineEvent* buf, size_t cap, size_t* n) {
    return impl_->drainEvents(buf, cap, n);
}

std::vector<kanariv::engine::EngineEvent> Engine::drainAll() {
    return impl_->drainAll();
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
            state_.cursorPos = static_cast<int64_t>(queue_.cursor);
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
    cfg_.gaplessMs = cfg.gaplessMs ? cfg.gaplessMs : 300;
    cfg_.historyThresholdPct = cfg.historyThresholdPct ? cfg.historyThresholdPct : 60;
    cfg_.historyThresholdSecs = cfg.historyThresholdSecs ? cfg.historyThresholdSecs : 90;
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
    kanariv::player::detail::Pipeline::Config pcfg;
    pcfg.volume = volume_.load(std::memory_order_relaxed);
    pcfg.logger = cfg_.logger;
    pcfg.deviceId = cfg_.device;
    pcfg.deviceName = cfg_.deviceName;
    // allowSimulatedPlayback means "this process may run without a device", so
    // a failed real device falls back to the silent backend instead of a bare
    // clock (same contract the engine's own output setup had).
    pcfg.nullFallback = cfg_.allowSimulatedPlayback;
    pcfg.enableProducerThread = cfg_.enableProducerThread;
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
    return storageReady_.load(std::memory_order_acquire) && storage_.complete() &&
           storage_.queues->isOpen();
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

std::vector<int64_t> detail::EngineAccess::shufflePermFor(Engine& eng, int64_t qid) {
    return eng.impl_->shufflePermFor(qid);
}

void detail::EngineAccess::noteEnqueued(Engine& eng, int64_t qid, std::size_t count) {
    eng.impl_->noteEnqueued(qid, count);
}

void detail::EngineAccess::noteQueueMoved(Engine& eng, int64_t qid, std::size_t from,
                                          std::size_t to) {
    eng.impl_->noteQueueMoved(qid, from, to);
}

} // namespace kanariv::engine
