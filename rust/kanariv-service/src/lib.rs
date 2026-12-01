//! Daemon-side service state and command dispatch.
//!
//! The daemon is a library here and a mode of the `kanariv-rs` binary in
//! production, which is how the C++ ships it too: `src/service` is its own
//! component, and one executable hosts it (`kanariv --daemon`). Keeping the crate
//! independent of path discovery means the CLI hands this code a resolved
//! database, endpoint and configuration rather than both sides deriving them.
//!
//! Ported so far: the single-instance rules, the lifecycle file contract, the status
//! snapshot with its change counter and `StatusWait`, the raw config store, volume,
//! the database-backed reads -- queue, library list/search/stats with the top-N
//! reports, playlists, history, bookmarks, lyrics, `tag get` and `info` -- the
//! engine-state sidecar, the queue mutations with the engine's queue state they
//! drive, and, under `feature = "core"`, the transport commands answered by a real
//! `kanariv::engine::Engine` attached through `kanariv-core-bridge`, the tag writes
//! (`kanariv-tag` over `lofty`, with only the re-measurement crossing) and `library add`.
//! Devices, the library scan and analyze, and direct-file playback are still missing: with a
//! database attached they answer `Unsupported`, and without one every command
//! outside `commandRunsWithoutDatabase` answers the same `State` error the C++ uses
//! for a storage-less service.
//!
//! Without an attached core, playback is state-only: the playhead advances on a wall
//! clock exactly as the C++ engine computes it (`Engine::position` is time-based),
//! with no audio device behind it. With one -- `CoreMode::Live`, or `Simulated` for a
//! host with no device -- the engine owns state, position, duration, track, volume
//! and the sidecar, and the mirror only carries what the daemon's own commands drive.

#![forbid(unsafe_code)]

pub mod config;
mod core;
pub mod dispatch;
mod engine_state;
mod log;
mod media;
mod media_session;
mod playlists;
mod queues;
mod reads;
pub mod state;
mod tags;
mod util;
pub mod wire;
mod writes;

use std::fs;
use std::io::{ErrorKind, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;

use kanariv_db::Store;
use kanariv_ipc::{Connection, Server, StatusCode, WireError};
use kanariv_platform::{pid_alive, Endpoint, FileLock};

pub use dispatch::Daemon;
pub use state::Playback;

/// Poll slice while checking the caller-owned external `stop: &AtomicBool` signal;
/// IPC `Shutdown` commands wake the loop immediately via `State::shutdown_cv`.
const RUN_POLL: Duration = Duration::from_millis(100);

/// Everything the daemon needs that the CLI has already resolved.
#[derive(Clone, Debug)]
pub struct Options {
    /// The library database, which is also what the endpoint name is keyed on.
    pub db_path: PathBuf,
    /// `\\.\pipe\kanariv-<endpoint>` on Windows, a socket path elsewhere.
    pub socket_path: String,
    /// Path to the daemon PID file.
    pub pid_path: PathBuf,
    /// Path to the exclusive daemon lock file.
    pub lock_path: PathBuf,
    /// Path to the INI configuration file.
    pub config_path: PathBuf,
    /// The same string `kanariv::version::version()` reports, because `status`
    /// prints it and a transcript diff notices.
    pub version: String,
    /// `config_.base.repeatDefault`, which `QueueCreate` gives every new queue. The C++
    /// composes it once at service start and a live `config set` does not change it, so the
    /// CLI resolves it from the config file and hands it in here.
    pub repeat_default: kanariv_ipc::model::RepeatMode,
    /// Whether the transport commands reach a real engine. See [`CoreMode`].
    pub core: CoreMode,
    /// `cfg.base.logLevel`: the level the daemon's log file starts at. The C++ composes
    /// it from the config file once at start, and `config set logLevel` is the one key
    /// that also moves the running daemon's filter (`ConfigImport`/`ConfigReset` rewrite
    /// the file only).
    pub log_level: i32,
}

/// Where playback comes from.
///
/// `Off` is the default and the shape every existing test runs on: the daemon's
/// `Playback` mirror answers, so no C++ tree is needed to build or test the crate.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum CoreMode {
    /// No core attached; the transport commands keep answering `Unsupported`.
    #[default]
    Off,
    /// The engine plays through an audio device.
    Live,
    /// The engine's `allowSimulatedPlayback`: a wall-clock position and a silent
    /// backend, which is how a device-less host -- CI included -- still exercises
    /// the whole transport path.
    Simulated,
}

/// Starts the listener, serves until asked to stop, and tears the lifecycle files
/// down in the C++'s order.
///
/// `store` is the attached library; `None` is the C++'s storage-less mode, which
/// answers `S4` for everything outside `commandRunsWithoutDatabase`. The CLI host
/// opens one and hands it in, because `host.cpp` treats a database it cannot open as
/// a start failure rather than a degraded daemon.
///
/// `stop` is the process signal flag the CLI installs; the `Shutdown` command sets
/// the daemon's own request flag, and either one ends the run loop.
///
/// # Errors
/// `AlreadyExists` when another daemon holds the endpoint, `State`/`Io` when the
/// listener cannot start.
pub fn run(options: Options, store: Option<Store>, stop: &AtomicBool) -> Result<(), WireError> {
    let instance_lock = acquire_single_instance(&options)?;
    let daemon = Arc::new(Daemon::new(options, store));
    if let Some(parent) = daemon
        .options()
        .pid_path
        .parent()
        .filter(|parent| !parent.as_os_str().is_empty())
    {
        fs::create_dir_all(parent).map_err(|err| io_wire("endpoint directory", err))?;
    }

    let server = Server::start(
        &Endpoint::new(daemon.options().socket_path.as_str()),
        Arc::clone(&daemon) as _,
    )
    .map_err(|err| io_wire("listen", err))?;
    write_pid(&daemon.options().pid_path)?;
    // Attach the C++ audio core off the listen path so `Server::start` answers
    // `StatusReq` immediately without waiting for `Engine::create`.
    let warmup_daemon = Arc::clone(&daemon);
    let warmup = std::thread::spawn(move || warmup_daemon.warm_core());
    let media_worker = if daemon.options().core == CoreMode::Live {
        media_session::MediaSessionWorker::start(Arc::clone(&daemon))
    } else {
        None
    };
    // `Service::create` logs once the service exists, so a log reader can tell which
    // process served a window. The version is the same string `status` reports.
    daemon.log().info(&format!(
        "daemon started version={} pid={} db={} socket={}",
        daemon.options().version,
        std::process::id(),
        util::generic_path(&daemon.options().db_path),
        daemon.options().socket_path
    ));

    let mut shutdown_guard = daemon
        .state()
        .shutdown_lock
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner);
    while !stop.load(Ordering::Acquire)
        && !daemon.state().shutdown_requested.load(Ordering::Acquire)
    {
        let (next, _) = daemon
            .state()
            .shutdown_cv
            .wait_timeout(shutdown_guard, RUN_POLL)
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        shutdown_guard = next;
    }
    drop(shutdown_guard);
    if let Some(worker) = media_worker {
        worker.stop();
    }
    let _ = warmup.join();
    daemon.log().info("daemon stopping");
    // Everything a racing starter observes must already be released by the time this
    // returns, which is why teardown runs here rather than in a destructor.
    teardown(daemon.options(), daemon.state(), server, &daemon);
    drop(instance_lock);
    Ok(())
}

/// `Service::create`'s three gates, in order: the lock is the real one, then a live
/// pid, then a live endpoint. Returns the acquired `FileLock` so the caller releases it
/// cleanly on startup error or daemon teardown.
fn acquire_single_instance(options: &Options) -> Result<FileLock, WireError> {
    let taken = |reason: &str| {
        WireError::new(
            StatusCode::AlreadyExists,
            format!("service already running ({reason})"),
        )
    };
    let lock = FileLock::acquire(&options.lock_path).map_err(|_| taken("lock held"))?;

    if let Some(pid) = read_pid(&options.pid_path) {
        if pid_alive(pid) {
            return Err(taken("pid alive"));
        }
        let _ = fs::remove_file(&options.pid_path);
    }

    if Connection::connect(&options.socket_path).is_ok() {
        let reason = if cfg!(windows) {
            "pipe alive"
        } else {
            "socket alive"
        };
        return Err(taken(reason));
    }
    #[cfg(unix)]
    if !options.socket_path.starts_with(r"\\") {
        let _ = fs::remove_file(&options.socket_path);
    }
    Ok(lock)
}

fn write_pid(path: &Path) -> Result<(), WireError> {
    let mut file = fs::File::create(path).map_err(|err| io_wire("cannot write pid file", err))?;
    // Decimal pid and a newline, nothing else: the CLI parses it with `>> pid`.
    file.write_all(format!("{}\n", std::process::id()).as_bytes())
        .map_err(|err| io_wire("cannot write pid file", err))?;
    Ok(())
}

/// `pidFileAlive`'s conservative read: an unreadable or malformed file is treated
/// as a live pid rather than as stale.
fn read_pid(path: &Path) -> Option<u32> {
    match fs::read_to_string(path) {
        Ok(text) => text.trim().parse::<u32>().ok(),
        Err(err) if err.kind() == ErrorKind::NotFound => None,
        Err(_) => Some(u32::MAX),
    }
}

fn teardown(options: &Options, state: &state::State, mut server: Server, daemon: &Daemon) {
    // First the flag, so any command already queued answers the shutdown state,
    // then the joins, then the names.
    state
        .shutting_down
        .store(true, std::sync::atomic::Ordering::Release);
    state.changed.notify_all();
    server.shutdown();
    // With a core attached this is the write that persists the engine record; the
    // daemon's own save below is gated on the same question.
    daemon.shutdown_core();
    // `Engine::Impl::shutdown` freezes the clock and persists the sidecar before the
    // decoder goes, and only when a database is attached. The position survives because
    // the next session resumes from it.
    if daemon.has_store() {
        let live_ms = engine_state::live_position_ms(&state.snapshot());
        daemon.persist_engine_state(live_ms);
    }
    let _ = fs::remove_file(&options.pid_path);
    #[cfg(unix)]
    if !options.socket_path.starts_with(r"\\") {
        let _ = fs::remove_file(&options.socket_path);
    }
    // The C++ removes the lock name while still holding the handle. On Windows that
    // remove fails and an empty `.lock` lingers, which is harmless: the handle is
    // the lock, not the name.
    let _ = fs::remove_file(&options.lock_path);
}

fn io_wire(what: &str, err: impl std::fmt::Display) -> WireError {
    WireError::new(StatusCode::Io, format!("{what}: {err}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::util::generic_path;
    use kanariv_ipc::{parse_reply, Command, Dispatch, Reply, Service};

    fn options(tag: &str) -> Options {
        let root =
            std::env::temp_dir().join(format!("kanariv-service-{tag}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&root);
        fs::create_dir_all(&root).expect("root");
        Options {
            db_path: root.join("library.db"),
            socket_path: test_endpoint(tag),
            pid_path: root.join("kanariv-test.pid"),
            lock_path: root.join("kanariv-test.lock"),
            config_path: root.join("config.json"),
            version: "2.0.0".to_string(),
            repeat_default: kanariv_ipc::model::RepeatMode::Off,
            core: CoreMode::Off,
            log_level: 2,
        }
    }

    #[cfg(windows)]
    fn test_endpoint(tag: &str) -> String {
        format!(
            r"\\.\pipe\kanariv-service-test-{tag}-{}",
            std::process::id()
        )
    }

    #[cfg(unix)]
    fn test_endpoint(tag: &str) -> String {
        std::env::temp_dir()
            .join(format!(
                "kanariv-service-test-{tag}-{}.sock",
                std::process::id()
            ))
            .to_string_lossy()
            .into_owned()
    }

    trait QueueProbe {
        fn dispatch_queue(&self) -> Dispatch;
    }

    impl QueueProbe for Daemon {
        fn dispatch_queue(&self) -> Dispatch {
            kanariv_ipc::Service::dispatch(
                self,
                &Command::QueueList {
                    order: String::new(),
                },
            )
        }
    }

    fn ask(path: &str, command: &Command) -> Reply {
        let mut connection = Connection::connect(path).expect("connect");
        let envelope = kanariv_ipc::encode_request(1, command).expect("encode");
        connection
            .send_bytes(
                &kanariv_ipc::encode(&serde_json::to_vec(&envelope).expect("dump")).expect("frame"),
            )
            .expect("send");
        let reply = connection.recv_bytes().expect("recv");
        parse_reply(&reply).expect("reply").reply
    }

    /// A daemon that answers `status` the way a storage-less C++ one does, which is
    /// the shape `kanariv start` waits for.
    #[test]
    fn a_started_daemon_answers_status_and_shuts_down_cleanly() {
        let opts = options("status");
        let socket = opts.socket_path.clone();
        let pid_path = opts.pid_path.clone();
        let db_path = opts.db_path.clone();
        let stop = Arc::new(AtomicBool::new(false));
        let runner_stop = Arc::clone(&stop);
        let handle = std::thread::spawn(move || run(opts, None, &runner_stop));

        let mut reachable = false;
        for _ in 0..100 {
            if Connection::connect(&socket).is_ok() {
                reachable = true;
                break;
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        assert!(reachable, "the listener must come up");

        match ask(&socket, &Command::StatusReq) {
            Reply::Status(status) => {
                assert_eq!(status.state, kanariv_ipc::PlaybackState::Stopped);
                assert_eq!(status.version, "2.0.0");
                assert!(status.pos.abs() < f64::EPSILON);
                assert_eq!(status.title, "");
                assert_eq!(status.transition, "");
            }
            other => panic!("expected a status, got {other:?}"),
        }

        let pid_text = fs::read_to_string(&pid_path).expect("pid file");
        assert_eq!(pid_text.trim(), std::process::id().to_string());

        // The `Shutdown` command ends the run loop on its own, no signal needed.
        ask(&socket, &Command::Shutdown);
        handle.join().expect("run returns").expect("clean exit");
        assert!(
            Connection::connect(&socket).is_err(),
            "the endpoint must be released"
        );
        assert!(!pid_path.exists(), "the pid file is removed on teardown");
        assert!(!stop.load(Ordering::Acquire));

        // The lifecycle lines the C++ daemon writes beside its database: started once
        // before it serves, stopping once after the loop, in `run`'s own order.
        let log_text = fs::read_to_string(
            db_path
                .parent()
                .expect("a db in a directory")
                .join("kanariv.log"),
        )
        .expect("the daemon log beside the database");
        let body = |line: &str| line.splitn(4, "] ").nth(3).unwrap_or(line).to_string();
        let lines: Vec<String> = log_text.lines().map(body).collect();
        assert_eq!(
            lines,
            vec![
                format!(
                    "daemon started version=2.0.0 pid={} db={} socket={}",
                    std::process::id(),
                    generic_path(&db_path),
                    socket
                ),
                "daemon stopping".to_string()
            ]
        );
    }

    /// The storage-less gate: a command outside `commandRunsWithoutDatabase` gets the
    /// C++'s own message, so a client's wording does not change with the transport.
    #[test]
    fn a_database_command_answers_the_storage_error() {
        let opts = options("gate");
        let socket = opts.socket_path.clone();
        let daemon = Daemon::new(opts, None);
        let err = daemon
            .dispatch_queue()
            .expect_err("queue list needs a database");
        assert_eq!(err.code, StatusCode::State);
        assert_eq!(
            err.message,
            "database unavailable: command requires a database"
        );
        let _ = socket;
    }

    #[test]
    fn config_reads_and_writes_go_through_the_resolved_file() {
        let opts = options("config");
        let socket = opts.socket_path.clone();
        fs::write(&opts.config_path, r#"{"theme":"dark","volume":0.8}"#).expect("seed");
        let daemon = Daemon::new(opts, None);
        let value = |key: &str| match daemon
            .dispatch(&Command::ConfigGet {
                key: key.to_string(),
            })
            .expect("config value")
        {
            serde_json::Value::Object(map) => map["value"].as_str().unwrap_or("?").to_string(),
            other => other.to_string(),
        };
        assert_eq!(value("theme"), "dark");
        assert_eq!(value("volume"), "0.8");

        daemon
            .dispatch(&Command::ConfigSet {
                key: "theme".to_string(),
                value: "light".to_string(),
            })
            .expect("set");
        assert_eq!(value("theme"), "light");
        let _ = socket;
    }

    /// `handle(ConfigSet)` applies `logLevel` to the running logger, then confirms it at
    /// the new level -- so raising past Info writes no confirmation and silences the
    /// lifecycle lines after it, which is the difference the log-aware daemon gate found.
    #[test]
    fn config_set_log_level_applies_to_the_running_daemon() {
        let opts = options("live-level");
        let root = opts.db_path.parent().expect("root").to_path_buf();
        let log_file = root.join("kanariv.log");
        let _ = fs::remove_file(&log_file);
        let daemon = Daemon::new(opts, None);
        let body = |line: &str| line.splitn(4, "] ").nth(3).unwrap_or(line).to_string();
        let messages = || -> Vec<String> {
            fs::read_to_string(&log_file)
                .expect("log file")
                .lines()
                .map(&body)
                .collect()
        };
        let set = |value: &str| {
            daemon
                .dispatch(&Command::ConfigSet {
                    key: "logLevel".to_string(),
                    value: value.to_string(),
                })
                .expect("set level");
        };
        daemon.log().info("before");
        set("warn");
        assert_eq!(daemon.log().level(), log::Level::Warn);
        daemon.log().info("muted");
        set("error");
        set("debug");
        // Only the drop to Debug writes: the confirmation is an `info`, and at Warn
        // and Error the filter has already moved above it.
        assert_eq!(messages(), ["before", "log level set to Debug"]);
    }

    /// A `StatusWait` that times out still answers with a successful snapshot, which
    /// is what `status --watch` relies on.
    #[test]
    fn a_status_wait_timeout_is_a_plain_snapshot() {
        let opts = options("wait");
        let daemon = Daemon::new(opts, None);
        let started = std::time::Instant::now();
        let reply = daemon
            .dispatch(&Command::StatusWait { timeout_ms: 150 })
            .expect("wait answers");
        assert!(started.elapsed() >= Duration::from_millis(120));
        assert_eq!(reply["type"], serde_json::json!("Status"));
    }

    /// The C++ persists on shutdown whatever the volume throttle skipped, which is what
    /// keeps a skipped mid-drag write from becoming a lost setting.
    #[test]
    fn a_shutdown_persists_the_record_the_throttle_left_behind() {
        let opts = options("sidecar");
        let socket = opts.socket_path.clone();
        let root = opts.db_path.parent().expect("root").to_path_buf();
        let sidecar = root.join("library.db.state.json");
        let previous = root.join("library.db.state.json.prev");
        let _ = fs::remove_file(&sidecar);
        let _ = fs::remove_file(&previous);
        let stop = Arc::new(AtomicBool::new(false));
        let runner_stop = Arc::clone(&stop);
        let handle = std::thread::spawn(move || {
            run(
                opts,
                Some(kanariv_db::Store::open_in_memory().expect("store")),
                &runner_stop,
            )
        });

        let mut reachable = false;
        for _ in 0..100 {
            if Connection::connect(&socket).is_ok() {
                reachable = true;
                break;
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        assert!(reachable, "the listener must come up");

        for level in [40.0, 70.0] {
            ask(
                &socket,
                &Command::VolumeSet {
                    level: Some(level),
                    mute: None,
                    delta_pct: None,
                },
            );
        }
        ask(&socket, &Command::Shutdown);
        handle.join().expect("run returns").expect("clean exit");

        let text = fs::read_to_string(&sidecar).expect("the shutdown save lands");
        assert!(
            text.contains("\"volume\": 0.699999988079071,"),
            "the record holds the last set, not the one that wrote: {text}"
        );
        let rolled = fs::read_to_string(&previous).expect("the shutdown save rotated");
        assert!(
            rolled.contains("\"volume\": 0.4000000059604645,"),
            "the throttled window's write is the previous generation: {rolled}"
        );
    }

    #[test]
    fn shutdown_wakes_parked_status_wait_immediately() {
        let opts = options("wait-shutdown");
        let daemon = Arc::new(Daemon::new(opts.clone(), None));
        let waiter = Arc::clone(&daemon);
        let started = std::time::Instant::now();
        let handle =
            std::thread::spawn(move || waiter.dispatch(&Command::StatusWait { timeout_ms: 5_000 }));
        std::thread::sleep(Duration::from_millis(40));
        daemon
            .state()
            .shutting_down
            .store(true, std::sync::atomic::Ordering::Release);
        daemon.state().changed.notify_all();
        let reply = handle
            .join()
            .expect("wait thread finishes")
            .expect("wait answers cleanly on shutdown");
        assert!(
            started.elapsed() < Duration::from_secs(1),
            "StatusWait hung for {:?}",
            started.elapsed()
        );
        assert_eq!(reply["type"], serde_json::json!("Status"));
    }
}
