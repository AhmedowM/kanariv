#ifdef _WIN32
#include <process.h>
#else
#include <unistd.h>
#endif

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <expected>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <kanariv/config/config.hpp>
#include <kanariv/contracts/storage.hpp>
#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/command.hpp>
#ifdef KANARIV_ENABLE_IPC
#include <kanariv/ipc/protocol.hpp>
#endif
#include <kanariv/service/service.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/base64.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/version.hpp>
#include <memory>
#include <optional>
#include <service/ipc_server.hpp>
#ifndef KANARIV_ENABLE_IPC
namespace kanariv::service {
struct IpcServer::Impl {};
IpcServer::~IpcServer() = default;
void IpcServer::shutdown() {}
} // namespace kanariv::service
#endif
#include <span>
#include <stop_token>
#include <string>
#include <string_view>
#include <system_error>
#include <thread>
#include <utility>
#include <utils/log_sink.hpp>
#include <variant>

#include "config/detail.hpp"
#include "memory_queue.hpp"
#include "service_impl.hpp"
#include "service_paths.hpp"
#include "service_status.hpp"

namespace kanariv::service {

Service::~Service() {
    shutdown();
}

Service::ExpectedService Service::create(const ServiceConfig& cfg,
                                         kanariv::contracts::Storage storage) {
    // Host-supplied runtime paths are authoritative over the base fields.
    // Desktop callers leave RuntimePaths empty and keep the existing behavior.
    ServiceConfig resolved = cfg;
    if (!cfg.runtime.database.empty())
        resolved.base.dbPath = cfg.runtime.database;
    if (!cfg.runtime.configuration.empty())
        resolved.base.configPath = cfg.runtime.configuration;
    if (!cfg.runtime.socket.empty())
        resolved.base.socketPath = cfg.runtime.socket;

    if (auto dirs = cfg.runtime.ensureDirectories(); !dirs)
        return std::unexpected{dirs.error()};

    const bool inProcess = cfg.inProcess;
    const std::filesystem::path& dbPath = resolved.base.dbPath;

    std::string spStr;
    std::filesystem::path lockPath;
    std::filesystem::path pidPath;
    std::intptr_t lockFd = -1;
    std::error_code ec;

    if (!inProcess) {
        // Determine socket path: explicit override, else derived from the database.
        // Only an explicit socket re-keys the pid/lock files; a derived one
        // must keep the database-derived names clients already look for.
        const bool explicitSocket = !resolved.base.socketPath.empty();
        if (explicitSocket) {
            spStr = resolved.base.socketPath;
        } else {
            spStr = detail::socketPathForDb(dbPath);
        }
        resolved.base.socketPath = spStr;
        const std::string socketKey = explicitSocket ? spStr : std::string{};

        // Single-instance enforcement via flock lock file
        lockPath = detail::lockPathForSocket(dbPath, socketKey);
        if (!detail::tryAcquireLock(lockPath, lockFd)) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::AlreadyExists, "service already running (lock held)")};
        }

        // Check for stale PID file
        pidPath = detail::pidPathForSocket(dbPath, socketKey);
        if (std::filesystem::exists(pidPath, ec)) {
            auto existingPid = detail::readPidFile(pidPath);
            if (existingPid && detail::checkPidAlive(*existingPid)) {
                // Process is alive, daemon already running
                detail::releaseLock(lockFd);
                return std::unexpected{
                    kanariv::utils::makeError(kanariv::utils::StatusCode::AlreadyExists,
                                              "service already running (pid alive)")};
            }
            // Stale PID - remove it
            std::filesystem::remove(pidPath, ec);
        }

        // Check for stale socket
#ifdef _WIN32
        if (!spStr.empty() && spStr.starts_with("\\\\")) {
            if (detail::probeSocketAlive(spStr)) {
                detail::releaseLock(lockFd);
                return std::unexpected{
                    kanariv::utils::makeError(kanariv::utils::StatusCode::AlreadyExists,
                                              "service already running (pipe alive)")};
            }
        } else
#endif
            if (!spStr.empty() && !spStr.starts_with("\\\\")) {
            std::filesystem::path sockP(spStr);
            if (std::filesystem::exists(sockP, ec)) {
                if (detail::probeSocketAlive(spStr)) {
                    detail::releaseLock(lockFd);
                    return std::unexpected{
                        kanariv::utils::makeError(kanariv::utils::StatusCode::AlreadyExists,
                                                  "service already running (socket alive)")};
                } else {
                    // Stale socket - remove
                    std::filesystem::remove(sockP, ec);
                }
            }
        }
    }

    // ensure db parent dirs exist before open (fixes "unable to open database file")
    if (!dbPath.empty()) {
        std::error_code ec2;
        auto parent = dbPath.parent_path();
        if (!parent.empty())
            std::filesystem::create_directories(parent, ec2);
    }

    // Log first: rotating file next to the db (see logPathFor), so db/engine
    // creation below already emit. A host-supplied log directory wins. An
    // in-process host without a log directory stays silent instead of
    // inferring a desktop location. A log that cannot be opened degrades to
    // silence — logging must never block startup.
    kanariv::utils::Logger::Callback logCb = [](kanariv::utils::LogLevel, std::string_view) {};
    std::filesystem::path logFile;
    if (!cfg.runtime.logs.empty()) {
        logFile = cfg.runtime.logs / "kanariv.log";
    } else if (!inProcess) {
        if (auto lp = kanariv::config::logPathFor(dbPath))
            logFile = *lp;
    }
    std::shared_ptr<kanariv::utils::FileLogSink> fileSink;
    if (!logFile.empty()) {
        kanariv::utils::FileSinkOptions sinkOpts;
        sinkOpts.teeStderr = cfg.logToStderr;
        fileSink = kanariv::utils::FileLogSink::open(logFile, sinkOpts);
        if (fileSink)
            logCb = fileSink->callback();
    }
    auto loggerPtr = std::make_unique<kanariv::utils::Logger>(
        std::move(logCb),
        static_cast<kanariv::utils::LogLevel>(
            std::clamp(cfg.base.logLevel, std::to_underlying(kanariv::utils::LogLevel::Trace),
                       std::to_underlying(kanariv::utils::LogLevel::Error))));
    kanariv::utils::Logger* logger = loggerPtr.get();
    for (const auto& key : cfg.base.unknownKeys)
        logger->warn("config: ignoring unknown key '{}'", key);

    // create Engine
    kanariv::engine::EngineConfig ecfg{};
    ecfg.logger = logger;
    ecfg.autoResumeOnPlay = cfg.base.autoResumeOnPlay;
    ecfg.replayGain = cfg.base.replayGain;
    ecfg.fadeInMs = cfg.base.fadeInMs;
    ecfg.fadeOutMs = cfg.base.fadeOutMs;
    ecfg.crossfadeMs = cfg.base.crossfadeMs;
    ecfg.interTrackGapMs = cfg.base.interTrackGapMs;
    ecfg.gaplessMs = cfg.base.gaplessMs;
    ecfg.historyThresholdPct = cfg.base.historyThresholdPct;
    ecfg.historyThresholdSecs = cfg.base.historyThresholdSecs;
    ecfg.device = cfg.base.device;
    ecfg.deviceName = cfg.base.deviceName;
#if defined(__EMSCRIPTEN__) && !defined(__EMSCRIPTEN_PTHREADS__)
    ecfg.enableMonitorThread = false;
    ecfg.enableProducerThread = false;
#endif
    auto engRes = kanariv::engine::Engine::create(ecfg);
    if (!engRes) {
        detail::releaseLock(lockFd);
        return std::unexpected{engRes.error()};
    }
    std::unique_ptr<kanariv::engine::Engine> eng = std::move(engRes.value());
    eng->setDspSettings(cfg.base.eqEnabled, cfg.base.limiterEnabled, cfg.base.eqPreampDb,
                        cfg.base.eqBands, cfg.base.balance, cfg.base.mono,
                        static_cast<std::uint8_t>(std::clamp(cfg.base.crossfeedPreset, 0, 3)));
    if (!storage.hasQueues() && cfg.enableMemoryQueue) {
        storage.queues = std::make_shared<detail::MemoryQueueStore>();
        if (!storage.state)
            storage.state = std::make_shared<detail::NullPlaybackStateStore>();
    }
    if (storage.hasQueues()) {
        if (auto e = eng->attachStorage(storage); !e) {
            detail::releaseLock(lockFd);
            return std::unexpected{e.error()};
        }
    }

    // IPC server / PID file exist only for the desktop daemon.
    std::unique_ptr<IpcServer> srvPtr;
    std::string pidStr;
    if (!inProcess) {
#ifdef KANARIV_ENABLE_IPC
        srvPtr = std::make_unique<IpcServer>();
        auto listenRes = srvPtr->listen(dbPath, spStr);
        if (!listenRes) {
            detail::releaseLock(lockFd);
            return std::unexpected{listenRes.error()};
        }
#else
        detail::releaseLock(lockFd);
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                         "IPC server is disabled in this build")};
#endif

        // Create PID file with current PID
        try {
            auto parent = pidPath.parent_path();
            if (!parent.empty()) {
                std::filesystem::create_directories(parent, ec);
            }
            std::ofstream pf(pidPath);
            if (pf) {
#ifdef _WIN32
                pidStr = std::to_string(::_getpid());
#else
                pidStr = std::to_string(::getpid());
#endif
                pf << pidStr << "\n";
            }
        } catch (...) {
        }
    }

    auto svc = std::unique_ptr<Service>(new Service(resolved, std::move(storage), std::move(eng),
                                                    std::move(srvPtr), std::move(loggerPtr),
                                                    pidPath, lockPath, spStr, lockFd));
    if (inProcess) {
        svc->impl_->logger_->info("service started in-process version={} db={}",
                                  kanariv::version::version(), dbPath.generic_string());
    } else {
        svc->impl_->logger_->info("daemon started version={} pid={} db={} socket={}",
                                  kanariv::version::version(), pidStr, dbPath.generic_string(),
                                  spStr);
    }
    // Info lines are buffered; make the startup line visible to tail -f and
    // to anything probing the log for liveness.
    if (fileSink)
        fileSink->flush();
    return svc;
}

Service::Service(const ServiceConfig& cfg, kanariv::contracts::Storage storage,
                 std::unique_ptr<kanariv::engine::Engine> eng, std::unique_ptr<IpcServer> srv,
                 std::unique_ptr<kanariv::utils::Logger> logger, std::filesystem::path pidPath,
                 std::filesystem::path lockPath, std::string socketPath, std::intptr_t lockFd)
    : impl_(std::make_unique<Impl>(cfg, std::move(storage), std::move(eng), std::move(srv),
                                   std::move(logger), std::move(pidPath), std::move(lockPath),
                                   std::move(socketPath), lockFd)) {}

Service::Impl::Impl(const ServiceConfig& cfg, kanariv::contracts::Storage storage,
                    std::unique_ptr<kanariv::engine::Engine> eng, std::unique_ptr<IpcServer> srv,
                    std::unique_ptr<kanariv::utils::Logger> logger, std::filesystem::path pidPath,
                    std::filesystem::path lockPath, std::string socketPath, std::intptr_t lockFd)
    : config_(cfg), storage_(std::move(storage)), engine_(std::move(eng)), server_(std::move(srv)),
      logger_(std::move(logger)), pidPath_(std::move(pidPath)), lockPath_(std::move(lockPath)),
      socketPath_(std::move(socketPath)), lockFd_(lockFd) {
    // Engine track events (natural end / auto-advance) must refresh the
    // OS now-playing UI and bump the status sequence for StatusWait waiters,
    // even when the OS media session is unavailable (headless Linux/Docker).
    (void)engine_->events().setCallbacks({
        .on_track_started = [this](int64_t) -> void {
            noteStateChanged();
            requestMediaSessionRefresh();
        },
        .on_track_ended = [this](int64_t, double) -> void {
            noteStateChanged();
            requestMediaSessionRefresh();
        },
    });

    if (!config_.inProcess) {
        // Create the OS media-session backend (internal, daemon-only). A missing
        // backend is not fatal: the daemon runs fine without OS integration.
        auto msRes = kanariv::media_session::MediaSession::create("kanariv", "", true, true);
        if (!msRes) {
            if (logger_)
                logger_->debug("media session unavailable: {}", msRes.error().message);
        } else {
            mediaSession_ = std::move(*msRes);
            mediaSession_->setLogger(logger_.get());
            // OS media-key intents run on backend threads. They are routed through
            // dispatch() instead of touching the engine directly, so there is
            // exactly one serialized writer into Engine/Database (S2/S8) and the
            // command handlers keep owning the media-session refresh.
            mediaSession_->setCallbacks({
                .onPlay = [this] { (void)dispatch(kanariv::ipc::Play{}); },
                .onPause = [this] { (void)dispatch(kanariv::ipc::Pause{}); },
                .onStop = [this] { (void)dispatch(kanariv::ipc::Stop{}); },
                .onNext = [this] { (void)dispatch(kanariv::ipc::Next{}); },
                .onPrev = [this] { (void)dispatch(kanariv::ipc::Prev{}); },
                .onSeek = [this](double delta) { (void)dispatch(kanariv::ipc::SeekBy{delta}); },
                .onSeekTo =
                    [this](double position) { (void)dispatch(kanariv::ipc::Seek{position}); },
                .onRepeat =
                    [this](kanariv::types::RepeatMode repeat) {
                        (void)dispatch(kanariv::ipc::QueueRepeat{.mode = repeat});
                    },
                .onShuffle =
                    [this](bool shuffle) {
                        (void)dispatch(kanariv::ipc::QueueShuffle{.on = shuffle});
                    },
                .onVolume =
                    [this](float volume, bool muted) {
                        // VolumeSet already owns the pre-mute bookkeeping, so an OS
                        // unmute restores the level the CLI would have restored.
                        const float pct = std::clamp(volume, 0.0f, 1.0f) * 100.0f;
                        (void)dispatch(kanariv::ipc::VolumeSet{.level = pct, .mute = muted});
                    },
            });
            // Activate the OS media session so media keys and now-playing UI work.
            if (auto e = mediaSession_->activate(); !e && logger_)
                logger_->debug("media session activate: {}", e.error().message);
            // Publishes on its own thread: a transport command must never pay for
            // a database lookup, a cover read or a Base64 encode (S7).
#if !(defined(__EMSCRIPTEN__) && !defined(__EMSCRIPTEN_PTHREADS__))
            mediaThread_ = std::thread([this] { mediaWorkerLoop(); });
#endif
        }
    }
}

kanariv::utils::Expected<void> Service::run(std::stop_token st) {
    return impl_->run(st);
}

bool Service::running() const noexcept {
    return impl_->running_.load(std::memory_order_acquire);
}

bool Service::waitUntilRunning() const {
    return impl_->waitUntilRunning();
}

kanariv::utils::Expected<void> Service::Impl::run(std::stop_token st) {
    auto signalLoopExit = [this] {
        {
            std::lock_guard<std::mutex> lk(lifeMtx_);
            loopExited_ = true;
        }
        lifeCv_.notify_all();
    };
    if (running_.exchange(true)) {
        signalLoopExit();
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "already running")};
    }
    runStop_ = st;
    {
        // Publish readiness under the lock the waiter reads it under, so a
        // waiter cannot miss the notification between predicate and sleep.
        std::lock_guard<std::mutex> lk(lifeMtx_);
        ready_ = true;
    }
    lifeCv_.notify_all();
#ifdef KANARIV_ENABLE_IPC
    // build dispatcher
    auto dispatcher =
        [this](const kanariv::ipc::Command& cmd) -> kanariv::utils::Expected<kanariv::ipc::Result> {
        return this->dispatch(cmd);
    };
    if (server_)
        server_->run(st, dispatcher);
#endif
    // block until stop requested (ticking daemon-side A-B repeat & sleep timers)
    while (!st.stop_requested() && !shutdownRequested_.load(std::memory_order_acquire)) {
        const bool fastLoop = tickPlaybackTimers();
        std::this_thread::sleep_for(std::chrono::milliseconds(fastLoop ? 20 : 50));
    }
    if (logger_)
        logger_->info("daemon stopping");
    // Tear down here (not only in the destructor): pid/lock/socket release
    // must be sequenced before run() returns so a racing starter observes a
    // truthful state. shutdown() is idempotent; the destructor re-entry is
    // harmless.
    this->shutdown();
    signalLoopExit();
    return {};
}

bool Service::Impl::waitUntilRunning() const {
    std::unique_lock<std::mutex> lk(lifeMtx_);
    lifeCv_.wait(lk, [this] { return ready_ || loopExited_; });
    return ready_ && !loopExited_;
}

void Service::shutdown() {
    impl_->shutdown();
}

void Service::Impl::shutdown() {
    std::lock_guard<std::mutex> shutdownLk(shutdownMtx_);
    (void)running_.exchange(false);
    shutdownRequested_.store(true, std::memory_order_release);
    // Reject late media-key intents and wake any StatusWait waiters BEFORE
    // server_->shutdown() joins client threads.
    shuttingDown_.store(true, std::memory_order_release);
    {
        std::lock_guard<std::mutex> lk(status_mtx_);
        status_cv_.notify_all();
    }
    if (engine_)
        (void)engine_->events().setCallbacks({});
    {
        std::lock_guard<std::mutex> lk{mediaReqMtx_};
        mediaStop_ = true;
    }
    mediaReqCv_.notify_all();
    if (mediaThread_.joinable())
        mediaThread_.join();
    if (mediaSession_) {
        {
            std::lock_guard<std::mutex> lk(mediaMtx_);
            mediaSession_->setCallbacks({});
        }
        (void)mediaSession_->deactivate();
    }
    if (server_)
        server_->shutdown();
    stopPreview();
    {
        std::lock_guard<std::mutex> dlk(dispatchMtx_);
        if (engine_)
            engine_->shutdown();
        // Drop ephemeral direct-play queues (their tracks stay in the library).
        if (storage_.queues) {
            if (auto qs = storage_.queues->listQueues()) {
                for (auto& q : *qs) {
                    if (q.temp)
                        (void)storage_.queues->deleteQueue(q.id);
                }
            }
        }
    }
    // cleanup pid file and socket
    try {
        std::error_code ec;
        if (!pidPath_.empty() && std::filesystem::exists(pidPath_, ec)) {
            std::filesystem::remove(pidPath_, ec);
        }
        if (!socketPath_.empty()) {
            std::string s = socketPath_;
            if (!s.starts_with("\\\\") && !s.empty()) {
                std::filesystem::path sp(s);
                if (std::filesystem::exists(sp, ec)) {
                    std::filesystem::remove(sp, ec);
                }
            }
        }
        if (lockFd_ != -1) {
#ifdef _WIN32
            std::error_code rmEc;
            if (!lockPath_.empty())
                std::filesystem::remove(lockPath_, rmEc);
#endif
            detail::releaseLock(lockFd_);
            lockFd_ = -1;
        }
    } catch (...) {
    }
}

kanariv::contracts::Storage Service::storage() noexcept {
    return impl_->storage_;
}

kanariv::utils::Expected<void> Service::attachStorage(kanariv::contracts::Storage storage) {
    if (!storage.hasQueues() || !storage.queues->isOpen()) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "null queue store")};
    }
    std::lock_guard<std::mutex> dlk(impl_->dispatchMtx_);
    impl_->storage_ = std::move(storage);
    return engine().attachStorage(impl_->storage_);
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::dispatchCommand(const kanariv::ipc::Command& cmd) noexcept {
    return impl_->dispatch(cmd);
}

/**
 * @brief Access the audio engine instance.
 * @return Reference to the Engine.
 */
kanariv::engine::Engine& Service::engine() noexcept {
    return *impl_->engine_;
}
/**
 * @brief Access the IPC server instance.
 * @return Reference to the IpcServer.
 */
IpcServer& Service::server() noexcept {
    return *impl_->server_;
}

void Service::Impl::noteStateChanged() {
    // Called only for real state changes: mutating command handlers and engine
    // track events. Lock status_mtx_ so waiters cannot miss a wakeup between
    // predicate evaluation and CV sleep.
    {
        std::lock_guard<std::mutex> lk(status_mtx_);
        status_seq_.fetch_add(1, std::memory_order_release);
    }
    status_cv_.notify_all();
}

void Service::Impl::waitForStatusChange(std::chrono::milliseconds timeout) {
    constexpr std::chrono::milliseconds maxWait{60000};
    if (timeout < std::chrono::milliseconds::zero())
        timeout = std::chrono::milliseconds::zero();
    else if (timeout > maxWait)
        timeout = maxWait;
    const uint64_t seq = status_seq_.load(std::memory_order_acquire);
    std::unique_lock<std::mutex> lk(status_mtx_);
    status_cv_.wait_for(lk, timeout, [this, seq] {
        return shuttingDown_.load(std::memory_order_acquire) ||
               status_seq_.load(std::memory_order_acquire) != seq;
    });
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::statusResult() {
    // Pure read: does not bump the status sequence (S5).
    auto st = detail::buildStatus(*engine_, storage_);
    if (!st)
        return std::unexpected{st.error()};
    populatePreviewStatus(*st);
    populateTimerStatus(*st);
    return kanariv::ipc::Result{*st};
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::statusAfterChange() {
    noteStateChanged();
    return statusResult();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::statusAfterChange(std::string_view transition) {
    auto res = statusAfterChange();
    if (res && !transition.empty()) {
        if (auto* st = std::get_if<kanariv::ipc::Status>(&*res))
            st->transition = transition;
    }
    return res;
}

void Service::Impl::requestMediaSessionRefresh() {
    if (!mediaSession_)
        return;
    {
        std::lock_guard<std::mutex> lk{mediaReqMtx_};
        if (mediaStop_)
            return;
        ++mediaReqSeq_;
    }
    mediaReqCv_.notify_one();
}

void Service::Impl::mediaWorkerLoop() {
    for (;;) {
        std::uint64_t requested = 0;
        {
            std::unique_lock lk{mediaReqMtx_};
            mediaReqCv_.wait(lk, [this] { return mediaStop_ || mediaReqSeq_ != mediaDoneSeq_; });
            if (mediaStop_)
                return;
            requested = mediaReqSeq_;
        }
        publishMediaSession();
        {
            std::lock_guard lk{mediaReqMtx_};
            if (requested > mediaDoneSeq_)
                mediaDoneSeq_ = requested;
        }
    }
}

std::optional<ArtCacheEntry> Service::Impl::artworkFor(const kanariv::types::TrackRow& track) {
    std::filesystem::path source;
    bool embedded = false;
    if (!track.cover_art_path.empty())
        source = track.cover_art_path;
    else if (!track.path.empty()) {
        source = track.path;
        embedded = true;
    } else {
        return std::nullopt;
    }

    std::error_code ec;
    const auto mtime = std::filesystem::last_write_time(source, ec);
    if (ec)
        return std::nullopt;
    const auto size = std::filesystem::file_size(source, ec);
    if (ec)
        return std::nullopt;

    if (auto hit = artCache_.get(track.id, source, mtime, size))
        return hit;

    ArtCacheEntry entry;
    if (embedded) {
        if (auto art = extractEmbeddedCoverArt(source, logger_.get())) {
            entry.bytes = std::make_shared<std::vector<std::byte>>(std::move(art->first));
            entry.mime = std::move(art->second);
        }
    } else {
        std::ifstream ifs(source, std::ios::binary | std::ios::ate);
        if (ifs) {
            const auto sz = ifs.tellg();
            if (sz > 0) {
                ifs.seekg(0, std::ios::beg);
                auto vec = std::make_shared<std::vector<std::byte>>(static_cast<std::size_t>(sz));
                if (ifs.read(reinterpret_cast<char*>(vec->data()), sz)) {
                    entry.bytes = std::move(vec);
                    entry.mime = kanariv::utils::Base64::mimeTypeFromPath(source.string());
                }
            }
        }
    }
    // Misses are cached too: a track without art is demuxed once, not per
    // command, and the stat check still invalidates it when the file changes.
    artCache_.put(track.id, source, mtime, size, entry);
    if (!entry.bytes || entry.bytes->empty())
        return std::nullopt;
    return entry;
}

void Service::Impl::publishMediaSession() {
    std::lock_guard<std::mutex> lk(mediaMtx_);
    if (!mediaSession_ || !mediaSession_->active() || !engine_)
        return;

    try {
        const int64_t track_id = engine_->currentTrack().id();
        double duration = lastMediaDuration_;

        if (track_id != 0) {
            std::optional<kanariv::types::TrackRow> tr;
#ifdef KANARIV_ENABLE_DATABASE
            if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get())) {
                if (auto got = db->tracks().getTrack(track_id); got)
                    tr = *got;
            }
#endif
            if (!tr) {
                if (auto* mq = dynamic_cast<detail::MemoryQueueStore*>(storage_.queues.get()))
                    tr = mq->findTrack(track_id);
            }
            if (tr) {
                duration = tr->duration;
                std::optional<std::string> artworkPath;
                if (!tr->cover_art_path.empty())
                    artworkPath = tr->cover_art_path;
                const bool metaChanged =
                    (track_id != lastMediaTrackId_) || (tr->title != lastMediaTitle_) ||
                    (tr->artist != lastMediaArtist_) || (tr->album != lastMediaAlbum_) ||
                    (artworkPath != lastMediaArtworkPath_);
                if (metaChanged) {
                    auto art = artworkFor(*tr);
                    if (auto e = mediaSession_->setMetadata(kanariv::media_session::Metadata{
                            .title = tr->title,
                            .artist = tr->artist,
                            .album = tr->album,
                            .artworkPath = artworkPath,
                            .artworkBytes = art ? art->bytes : nullptr,
                            .artworkMime = art ? art->mime : std::string{},
                            .trackId = track_id});
                        !e && logger_) {
                        logger_->warn("media session setMetadata failed: {}", e.error().message);
                    }
                    lastMediaTrackId_ = track_id;
                    lastMediaTitle_ = tr->title;
                    lastMediaArtist_ = tr->artist;
                    lastMediaAlbum_ = tr->album;
                    lastMediaArtworkPath_ = std::move(artworkPath);
                    lastMediaDuration_ = duration;
                }
            }
        }

        if (auto e = mediaSession_->setPlaybackState(
                engine_->playbackState(), engine_->currentTrack().positionSeconds(), duration);
            !e && logger_)
            logger_->warn("media session setPlaybackState failed: {}", e.error().message);

        if (auto e = mediaSession_->setPlaybackMode(engine_->queueManager().activeShuffle(),
                                                    engine_->queueManager().activeRepeat());
            !e && logger_)
            logger_->warn("media session setPlaybackMode failed: {}", e.error().message);

        if (auto e = mediaSession_->setVolume(engine_->volume(), engine_->volume() == 0.0f);
            !e && logger_)
            logger_->warn("media session setVolume failed: {}", e.error().message);
    } catch (const std::exception& error) {
        if (logger_)
            logger_->error("media session publish failed: {}", error.what());
    } catch (...) {
        if (logger_)
            logger_->error("media session publish failed with unknown exception");
    }
}

namespace {

/**
 * @brief Reports whether a command can run without an attached database.
 * @details The transport commands and config/device inspection only touch the
 * engine or the config file; everything else reads or writes library data and
 * must fail cleanly instead of dereferencing a null database (S4).
 */
#ifdef KANARIV_ENABLE_DATABASE
bool commandRunsWithoutDatabase(const kanariv::ipc::Command& cmd) {
    return std::holds_alternative<kanariv::ipc::Play>(cmd) ||
           std::holds_alternative<kanariv::ipc::Pause>(cmd) ||
           std::holds_alternative<kanariv::ipc::Resume>(cmd) ||
           std::holds_alternative<kanariv::ipc::Restart>(cmd) ||
           std::holds_alternative<kanariv::ipc::Stop>(cmd) ||
           std::holds_alternative<kanariv::ipc::Next>(cmd) ||
           std::holds_alternative<kanariv::ipc::Prev>(cmd) ||
           std::holds_alternative<kanariv::ipc::Seek>(cmd) ||
           std::holds_alternative<kanariv::ipc::SeekBy>(cmd) ||
           std::holds_alternative<kanariv::ipc::AbRepeatSet>(cmd) ||
           std::holds_alternative<kanariv::ipc::SleepTimerSet>(cmd) ||
           std::holds_alternative<kanariv::ipc::VolumeSet>(cmd) ||
           std::holds_alternative<kanariv::ipc::StatusReq>(cmd) ||
           std::holds_alternative<kanariv::ipc::StatusWait>(cmd) ||
           std::holds_alternative<kanariv::ipc::Shutdown>(cmd) ||
           std::holds_alternative<kanariv::ipc::ConfigList>(cmd) ||
           std::holds_alternative<kanariv::ipc::ConfigGet>(cmd) ||
           std::holds_alternative<kanariv::ipc::ConfigSet>(cmd) ||
           std::holds_alternative<kanariv::ipc::ConfigReset>(cmd) ||
           std::holds_alternative<kanariv::ipc::ConfigExport>(cmd) ||
           std::holds_alternative<kanariv::ipc::ConfigImport>(cmd) ||
           std::holds_alternative<kanariv::ipc::DeviceList>(cmd) ||
           std::holds_alternative<kanariv::ipc::DeviceSet>(cmd) ||
           std::holds_alternative<kanariv::ipc::DeviceTest>(cmd);
}

bool commandIsQueueOp(const kanariv::ipc::Command& cmd) {
    return std::holds_alternative<kanariv::ipc::QueueAdd>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueRemove>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueMove>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueClear>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueList>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueJump>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueCreate>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueSwitch>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueDelete>(cmd) ||
           std::holds_alternative<kanariv::ipc::QueueQueues>(cmd);
}
#endif

bool commandRequiresDatabase(const kanariv::ipc::Command& cmd,
                             const kanariv::contracts::Storage& st) {
#ifndef KANARIV_ENABLE_DATABASE
    (void)cmd;
    (void)st;
    return false;
#else
    if (st.hasDatabase())
        return false;
    if (st.hasQueues() && commandIsQueueOp(cmd))
        return false;
    return !commandRunsWithoutDatabase(cmd);
#endif
}

} // namespace

void Service::Impl::stopPreview(bool resumeDuckedQueue) noexcept {
    std::unique_ptr<kanariv::player::Player> active;
    bool shouldResume = false;
    {
        std::lock_guard<std::mutex> lk(previewMtx_);
        active = std::move(previewPlayer_);
        previewFile_.clear();
        previewDuration_ = 0.0;
        if (resumeDuckedQueue) {
            shouldResume = std::exchange(previewPausedQueue_, false);
        } else {
            previewPausedQueue_ = false;
        }
    }
    if (active) {
        (void)active->stop();
        active.reset();
    }
    if (shouldResume && engine_ &&
        engine_->playbackState() == kanariv::types::PlaybackState::Paused) {
        if (engine_->resume()) {
            requestMediaSessionRefresh();
            noteStateChanged();
        }
    }
}

void Service::Impl::populatePreviewStatus(kanariv::ipc::Status& status) noexcept {
    std::unique_ptr<kanariv::player::Player> finished;
    bool shouldResume = false;
    {
        std::lock_guard<std::mutex> lk(previewMtx_);
        if (!previewPlayer_)
            return;
        const auto pState = previewPlayer_->playbackState();
        if (pState == kanariv::types::PlaybackState::Stopped ||
            pState == kanariv::types::PlaybackState::Error) {
            finished = std::move(previewPlayer_);
            previewFile_.clear();
            previewDuration_ = 0.0;
            shouldResume = std::exchange(previewPausedQueue_, false);
        } else {
            status.preview_active = true;
            status.preview_pos = previewPlayer_->position().count();
            status.preview_dur = previewDuration_;
            status.preview_file = previewFile_;
            return;
        }
    }
    finished.reset();
    if (shouldResume && engine_ &&
        engine_->playbackState() == kanariv::types::PlaybackState::Paused) {
        if (engine_->resume()) {
            status.state = engine_->playbackState();
            requestMediaSessionRefresh();
            noteStateChanged();
        }
    }
}

void Service::Impl::syncEnginePlaybackPolicy() noexcept {
    if (!engine_)
        return;
    engine_->setPlaybackPolicy(kanariv::engine::Engine::PlaybackPolicy{
        .replayGain = config_.base.replayGain,
        .fadeInMs = config_.base.fadeInMs,
        .fadeOutMs = config_.base.fadeOutMs,
        .crossfadeMs = config_.base.crossfadeMs,
        .interTrackGapMs = config_.base.interTrackGapMs,
        .gaplessMs = config_.base.gaplessMs,
        .historyThresholdPct = config_.base.historyThresholdPct,
        .historyThresholdSecs = config_.base.historyThresholdSecs,
    });
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::dispatch(const kanariv::ipc::Command& cmd) {
    // Per-command trace at debug: what the daemon was asked to do. Guarded
    // by enabled() (dump() walks the whole command) and try/catch (a log
    // line must never break dispatch on adversarial input).
#ifdef KANARIV_ENABLE_IPC
    if (logger_ && logger_->enabled(kanariv::utils::LogLevel::Debug)) {
        try {
            logger_->debug("dispatch {}", kanariv::ipc::toJson(cmd).dump());
        } catch (...) {
        }
    }
#endif
    // A handler that throws (e.g. a filesystem call on a path outside the
    // ANSI code page) must surface as an error reply, not escape into the
    // connection thread -- which used to close the pipe and leave the client
    // with a bare `ReadFile hdr failed: 109` (ERROR_BROKEN_PIPE).
    try {
        if (shuttingDown_.load(std::memory_order_acquire)) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                             "service is shutting down")};
        }
        // StatusWait blocks on a condition variable; holding the dispatch lock
        // while waiting would serialize every other client behind a long poll.
        // StatusReq, SpectrumReq and AudioFeaturesReq are pure reads against
        // lock-free engine atomics, SQLite's own mutex, or per-analyzer mutexes,
        // so running them outside dispatchMtx_ guarantees status/visualizers
        // never freeze behind long-running commands (e.g. LibraryScan/Analyze).
        if (const auto* wait = std::get_if<kanariv::ipc::StatusWait>(&cmd)) {
            waitForStatusChange(std::chrono::milliseconds(wait->timeout_ms));
            if (shuttingDown_.load(std::memory_order_acquire)) {
                return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                                 "service is shutting down")};
            }
            return statusResult();
        }
        if (const auto* statusReq = std::get_if<kanariv::ipc::StatusReq>(&cmd)) {
            return handle(*statusReq);
        }
        if (const auto* specReq = std::get_if<kanariv::ipc::SpectrumReq>(&cmd)) {
            return handle(*specReq);
        }
        if (const auto* featReq = std::get_if<kanariv::ipc::AudioFeaturesReq>(&cmd)) {
            return handle(*featReq);
        }
        // LibraryScan and LibraryAnalyze perform heavy disk/decoder I/O; serialize
        // them on scanAnalyzeMtx_ instead of dispatchMtx_ so transport controls
        // (Play/Pause/Next/Prev/Seek) stay instantaneous while scanning/analyzing.
        if (const auto* scanCmd = std::get_if<kanariv::ipc::LibraryScan>(&cmd)) {
            if (commandRequiresDatabase(cmd, storage_)) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::State,
                    "database unavailable: command requires a database")};
            }
            std::lock_guard<std::mutex> slk(scanAnalyzeMtx_);
            return handle(*scanCmd);
        }
        if (const auto* analyzeCmd = std::get_if<kanariv::ipc::LibraryAnalyze>(&cmd)) {
            if (commandRequiresDatabase(cmd, storage_)) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::State,
                    "database unavailable: command requires a database")};
            }
            std::lock_guard<std::mutex> slk(scanAnalyzeMtx_);
            return handle(*analyzeCmd);
        }
        // WaveformGet decodes the entire track file on cache miss; running that
        // outside dispatchMtx_ keeps Play/Pause/Seek/StatusReq/SpectrumReq
        // responsive while the overview computes (waveformCache_ has its own
        // waveformMtx_). When no path is provided, resolve it briefly under the
        // lock first.
        if (const auto* wf = std::get_if<kanariv::ipc::WaveformGet>(&cmd)) {
            kanariv::ipc::WaveformGet resolved = *wf;
            if (!resolved.path || resolved.path->empty()) {
                std::lock_guard<std::mutex> lk(dispatchMtx_);
                if (commandRequiresDatabase(cmd, storage_)) {
                    return std::unexpected{kanariv::utils::makeError(
                        kanariv::utils::StatusCode::State,
                        "database unavailable: command requires a database")};
                }
                if (engine_) {
                    const std::int64_t tid = engine_->currentTrack().id();
#ifdef KANARIV_ENABLE_DATABASE
                    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
                    if (tid > 0 && db) {
                        if (auto t = db->tracks().getTrack(tid); t)
                            resolved.path = t->path;
                    }
#endif
                }
            }
            if (!resolved.path || resolved.path->empty()) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::NotFound, "no track path for waveform")};
            }
            return handle(resolved);
        }
        // Serialized dispatch (S2): one writer into Engine/Database at a time,
        // matching the documented IPC model and keeping the status sequence a
        // single ordered stream for StatusWait.
        std::lock_guard<std::mutex> lk(dispatchMtx_);
        if (commandRequiresDatabase(cmd, storage_)) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                          "database unavailable: command requires a database")};
        }
        return std::visit(DispatchVisitor{this}, cmd);
    } catch (const std::exception& e) {
        // The reply text is fixed: what() can embed user paths, locale text or
        // library internals, and clients branch on the status code, not the
        // message. The log keeps the detail.
        if (logger_)
            logger_->error("dispatch failed: {}", e.what());
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         "internal error handling command")};
    } catch (...) {
        if (logger_)
            logger_->error("dispatch failed with unknown exception");
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Internal,
                                                         "internal error handling command")};
    }
}

} // namespace kanariv::service
