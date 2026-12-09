#pragma once

/**
 * @file service.hpp
 * @brief Service: owns Engine, Database, Logger, IPC server, and dispatches
 * commands (daemon runtime used by the CLI service host).
 * @ingroup kanariv_service
 * @details Command handlers, the internal dispatch visitor and component ownership live in
 * Service::Impl (defined in the non-installed src/service/service_impl.hpp),
 * so this header exposes only the public daemon surface.
 */

#include <cstdint>
#include <expected>
#include <filesystem>
#include <kanariv/config/config.hpp>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <memory>
#include <stop_token>
#include <string>

namespace kanariv::service {

/**
 * @brief Configuration for Service creation.
 * @ingroup kanariv_service
 * @details Composes the user-facing `kanariv::config::Config` instead of
 * inheriting it: the service adds only its own switches, and every base field
 * stays reachable through `base` (`cfg.base.dbPath`, ...).
 */
struct ServiceConfig {
    /** @brief User-facing configuration (paths, engine defaults, log level). */
    kanariv::config::Config base;

    /** @brief Echo log lines to stderr (foreground mode). Default: false. */
    bool logToStderr{false};

    /**
     * @brief Run without desktop daemon scaffolding. Default: false.
     *
     * When true, Service::create does not acquire a lock file, write a PID
     * file, create a socket/named pipe, listen for IPC, or allocate shared
     * status memory. Commands are dispatched directly through Service::run's
     * in-process loop and Host. This is the mode an Android foreground service
     * uses; desktop CLI and daemon behavior is unchanged when false.
     */
    bool inProcess{false};

    /**
     * @brief Populate an in-memory queue when no SQLite database is provided.
     * @details Used for DB-less minimal playback (`KANARIV_ENABLE_DATABASE=OFF` or `--no-db`).
     */
    bool enableMemoryQueue{false};

    /**
     * @brief Explicit host-supplied directories and transport path.
     *
     * Empty fields retain existing desktop behavior. When `database` is set it
     * takes precedence over `base.dbPath`; `socket` takes precedence over
     * `base.socketPath`. In-process hosts should set at least `database` so no
     * desktop path discovery is required.
     */
    kanariv::config::RuntimePaths runtime{};
};

/**
 * @brief Main service class that owns core components and dispatches IPC commands.
 * @ingroup kanariv_service
 *
 * @par Thread safety
 * Command dispatch is serialized internally: IPC connection threads, media-key
 * callbacks and dispatchCommand() all pass through one dispatch mutex, so
 * Engine/store never see concurrent writers. The remaining Service methods
 * (destroy the instance, engine(), storage()) are not synchronized and must not be
 * called concurrently with server->run().
 *
 * @par Lifetime
 * Created via create(), runs via run(stop_token), cleaned up via shutdown() in
 * destructor. Uses RAII for all resources (DB, Engine, IPC server, PID file, lock file, shared
 * memory).
 */
class KANARIV_API Service final {
  public:
    /**
     * @brief Result type returned by Service creation.
     * @ingroup kanariv_service
     * @details Contains an owning service instance on success. On failure,
     * the error identifies configuration, single-instance, database, or IPC
     * initialization failure.
     */
    using ExpectedService = kanariv::utils::Expected<std::unique_ptr<Service>>;

    /**
     * @brief Factory method to create and initialize a Service instance.
     * @ingroup kanariv_service
     * @param cfg Service configuration (`base` paths/engine defaults plus the
     * service's own switches).
     * @param storage Optional already-open persistence ports; when omitted, the
     * service runs without persistence (commands that need it fail with
     * StatusCode::State).
     * @return Expected unique_ptr to Service, or Error if initialization fails.
     *
     * Resolves host-supplied runtime paths first (`runtime.database`,
     * `runtime.configuration`, `runtime.socket` take precedence over the
     * corresponding `base` fields) and creates any supplied directories.
     *
     * When `cfg.inProcess` is false, performs single-instance enforcement via
     * flock lock file and PID file checks, creates a PID file, and starts the
     * IPC server listening on the derived or explicit socket path.
     *
     * When `cfg.inProcess` is true, none of the desktop scaffolding is
     * created: no lock, PID, socket, or IPC server. Only the
     * database, engine, and optional log file are initialized; callers drive
     * the loop through `run()` and the `Host` wrapper.
     *
     * @see Host
     */
    static ExpectedService create(const ServiceConfig& cfg,
                                  kanariv::contracts::Storage storage = {});

    /**
     * @brief Destructor: ensures cleanup via shutdown().
     * @ingroup kanariv_service
     */
    ~Service();

    Service(const Service&) = delete;
    Service& operator=(const Service&) = delete;
    Service(Service&&) = delete;
    Service& operator=(Service&&) = delete;

    /**
     * @brief Run the service event loop until stop_token is triggered.
     * @ingroup kanariv_service
     * @param st Stop token to request graceful shutdown.
     * @return void on success, Error if already running.
     *
     * Starts the IPC server with an internal dispatcher for incoming commands.
     * Blocks until stop_token signals or shutdown() is called.
     * @par Thread safety
     * Must not be called concurrently with another run().
     * The token is observed between dispatch iterations; call `shutdown()` to
     * request immediate teardown from another thread.
     */
    kanariv::utils::Expected<void> run(std::stop_token st);

    /**
     * @brief Reports whether the service loop is active.
     * @ingroup kanariv_service
     * @return True from the moment `run()` starts until `shutdown()` begins.
     *
     * Host implementations use this to wait for readiness after starting
     * `run()` on a worker thread.
     */
    [[nodiscard]] bool running() const noexcept;

    /**
     * @brief Blocks until the service loop is running or has already exited.
     * @ingroup kanariv_service
     * @return True when the loop is running; false when `run()` returned before
     * readiness was observed (startup failure or an early stop).
     *
     * Host implementations call this instead of polling running(): the worker
     * publishes readiness (and loop exit) through a condition variable, so a
     * fast start costs no wake-up loop.
     */
    [[nodiscard]] bool waitUntilRunning() const;

    /**
     * @brief Replaces the attached persistence ports and reloads engine state.
     * @ingroup kanariv_service
     * @param storage Complete port aggregate (every port populated and open).
     * @return Success or Error InvalidArg if a port is missing or closed.
     */
    kanariv::utils::Expected<void> attachStorage(kanariv::contracts::Storage storage);

    /**
     * @brief Dispatch an IPC command through the same path used by the socket
     * IPC server. Host integrations (e.g. Android foreground service) can use
     * this to send commands in-process instead of calling service methods
     * directly, keeping all business logic in one place.
     * @ingroup kanariv_service
     * @param cmd Command to dispatch (LibraryAdd, Play, Pause, Seek, etc.).
     * @return Result of command execution.
     * @par Thread safety
     * Thread-safe; serializes through the internal dispatch visitor.
     */
    kanariv::utils::Expected<kanariv::ipc::Result>
    dispatchCommand(const kanariv::ipc::Command& cmd) noexcept;

    /**
     * @brief Access the audio engine instance.
     * @return Reference to the Engine.
     * @details Exposed for host integrations (e.g. Android foreground service)
     * that need direct engine access without going through IPC.
     */
    kanariv::engine::Engine& engine() noexcept;

    /**
     * @brief Access the persistence ports the service was created with.
     * @return Port aggregate; `complete()` is false when none was supplied.
     * @details Exposed for host integrations (e.g. Android foreground service)
     * that need direct storage access without going through IPC. Commands
     * that require persistence fail with StatusCode::State while it is absent.
     */
    [[nodiscard]] kanariv::contracts::Storage storage() noexcept;

    /**
     * @brief Gracefully shut down the service.
     * @ingroup kanariv_service
     *
     * Signals shutdown to IPC server and Engine, removes PID file, socket file (Unix),
     * and releases the flock lock file.
     * Safe to call multiple times; idempotent.
     */
    void shutdown();

  private:
    /**
     * @brief Access the IPC server instance.
     * @return Reference to the IpcServer.
     */
    IpcServer& server() noexcept;

    /**
     * @brief Private constructor used by create().
     */
    Service(const ServiceConfig& cfg, kanariv::contracts::Storage storage,
            std::unique_ptr<kanariv::engine::Engine> eng, std::unique_ptr<IpcServer> srv,
            std::unique_ptr<kanariv::utils::Logger> logger, std::filesystem::path pidPath,
            std::filesystem::path lockPath, std::string socketPath, std::intptr_t lockFd);

    struct Impl;
    std::unique_ptr<Impl> impl_;
};

} // namespace kanariv::service
