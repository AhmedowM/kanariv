//! Daemon lifecycle: spawn, readiness, shutdown.
//!
//! The Rust CLI is frontend-only in this phase, so spawning targets the
//! existing C++ daemon binary: `KANARIV_DAEMON_BIN` when set, otherwise a
//! sibling `kanariv` executable. Readiness is a full `StatusReq` round-trip,
//! not just a connect, so a draining daemon is never reported as started.

use std::env;
use std::fmt::Write as _;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::thread;
use std::time::Duration;

use crate::config::{self, Config};
use crate::error::{Error, Result, StatusCode};
use crate::outcome::Outcome;
use crate::{client, ipc};

pub fn start(config: &Config, foreground: bool) -> Result<Outcome> {
    if client::probe(&config.socket_path) {
        return Ok(Outcome::ok(
            None,
            Some(format!("daemon already running at {}", config.socket_path)),
        ));
    }

    wait_for_teardown(config);

    if let Some(parent) = config.db_path.parent() {
        let _ = fs::create_dir_all(parent);
    }

    if foreground {
        return run_foreground(config);
    }

    let binary = daemon_binary()?;
    let mut command = Command::new(&binary);
    command.args(["--daemon", "--foreground"]);
    if !config.config_path.as_os_str().is_empty() {
        command.arg("--config").arg(&config.config_path);
    }
    command
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    detach(&mut command);
    if let Err(err) = command.spawn() {
        return Ok(Outcome::fail(format!(
            "start failed: couldn't start daemon ({err})"
        )));
    }

    let mut last_detail = String::new();
    for _ in 0..50 {
        match client::send(
            &config.socket_path,
            &ipc::Command::StatusReq,
            Duration::from_millis(500),
        ) {
            Ok(payload) if payload.status().is_some() => {
                return Ok(Outcome::ok(
                    None,
                    Some(format!("daemon started at {}", config.socket_path)),
                ));
            }
            Ok(_) => last_detail = "unexpected reply".to_string(),
            Err(err) => last_detail = err.message,
        }
        thread::sleep(Duration::from_millis(100));
    }

    let mut message = format!(
        "daemon start failed: socket not reachable at {}",
        config.socket_path
    );
    if !last_detail.is_empty() {
        let _ = write!(message, "\nlast error: {last_detail}");
    }
    Ok(Outcome::fail(message))
}

pub fn shutdown(config: &Config) -> Outcome {
    let result = client::send(
        &config.socket_path,
        &ipc::Command::Shutdown,
        Duration::from_millis(2000),
    );
    if let Err(err) = result {
        if err.code == StatusCode::State {
            return Outcome::fail("shutdown: daemon not running");
        }
    }

    let pid_path = config::pid_path_for_socket(&config.socket_path);
    for _ in 0..20 {
        thread::sleep(Duration::from_millis(100));
        let pid_exists = pid_path.exists();
        if !client::probe(&config.socket_path) && !pid_exists {
            break;
        }
    }

    if client::probe(&config.socket_path) {
        return Outcome::fail(format!(
            "shutdown: daemon still running at {}",
            config.socket_path
        ));
    }
    Outcome::ok(None, Some("daemon stopped".to_string()))
}

/// `App::Impl::runForeground` (`src/app/host.cpp`): open the library, create the
/// service, announce, then serve. Reached by `kanariv-rs --daemon --foreground`,
/// which is also what `start` spawns.
///
/// A database the host cannot open is a start failure, not a storage-less daemon:
/// the C++ returns before the listener ever comes up. The storage-less mode stays
/// reachable through `kanariv_service::run(options, None, _)`, which is how an
/// embedded host builds one.
///
/// The default `start` path still targets the C++ binary until dispatch covers the
/// write commands, so choosing this binary is opt-in through `KANARIV_DAEMON_BIN`.
pub fn host(config: &Config) -> Outcome {
    use crate::live::StopFlag;

    let db = config::generic_string(&config.db_path);
    let store = match kanariv_db::Store::open(&config.db_path) {
        Ok(store) => store,
        Err(err) => {
            return Outcome::fail(format!("start failed: {err} (db: {db})"));
        }
    };
    let options = kanariv_service::Options {
        db_path: config.db_path.clone(),
        socket_path: config.socket_path.clone(),
        pid_path: config::pid_path_for_socket(&config.socket_path),
        lock_path: config::lock_path_for_socket(&config.socket_path),
        config_path: config.config_path.clone(),
        version: crate::version::FULL.to_string(),
        // `config_.base.repeatDefault`: parsed once at start, so a later `config set`
        // changes the file but not the daemon's new queues.
        repeat_default: match config.repeat_default.as_str() {
            "all" => kanariv_ipc::model::RepeatMode::All,
            "one" => kanariv_ipc::model::RepeatMode::One,
            _ => kanariv_ipc::model::RepeatMode::Off,
        },
        core: core_mode(),
        log_level: config.log_level,
    };
    // Announce before the run blocks, so the line is visible while it started.
    println!(
        "starting daemon foreground at {} db={}",
        options.socket_path, db
    );
    let stop = StopFlag::install();
    match kanariv_service::run(options, Some(store), &stop.shared()) {
        Ok(()) => Outcome::ok(None, Some("daemon stopped".to_string())),
        Err(err) => Outcome::fail(format!("daemon error: {} (dbPath={db})", err.message)),
    }
}

/// Which engine backs the transport commands. `KANARIV_RUST_CORE=simulated` is the
/// parity harness's switch: the C++ engine's `allowSimulatedPlayback` gives a
/// wall-clock position and a silent backend, so a device-less host exercises the
/// whole transport path. `live` plays through a device. Unset keeps the state-only
/// mirror, which is also what a build without `--features core` does whatever this says.
fn core_mode() -> kanariv_service::CoreMode {
    let requested = match std::env::var("KANARIV_RUST_CORE").ok().as_deref() {
        Some("live") => kanariv_service::CoreMode::Live,
        Some("simulated") => kanariv_service::CoreMode::Simulated,
        _ => kanariv_service::CoreMode::Off,
    };
    if requested != kanariv_service::CoreMode::Off && !cfg!(feature = "core") {
        eprintln!(
            "KANARIV_RUST_CORE is set but this binary was built without --features core; \
             the transport commands answer Unsupported."
        );
    }
    requested
}

fn run_foreground(config: &Config) -> Result<Outcome> {
    let binary = daemon_binary()?;
    let status = Command::new(&binary)
        .args(["--config"])
        .arg(&config.config_path)
        .args(["--daemon", "--foreground"])
        .status()
        .map_err(|err| Error::io(format!("start failed: couldn't start daemon ({err})")))?;
    if !status.success() {
        return Ok(Outcome::fail(format!(
            "daemon error: exited with {}",
            status.code().unwrap_or(1)
        )));
    }
    Ok(Outcome::ok(
        None,
        Some(format!(
            "starting daemon foreground at {}",
            config.socket_path
        )),
    ))
}

fn daemon_binary() -> Result<PathBuf> {
    if let Some(path) = env::var_os("KANARIV_DAEMON_BIN").filter(|v| !v.is_empty()) {
        return Ok(PathBuf::from(path));
    }
    let name = if cfg!(windows) {
        "kanariv.exe"
    } else {
        "kanariv"
    };
    let sibling = env::current_exe()
        .ok()
        .and_then(|exe| exe.parent().map(|dir| dir.join(name)));
    sibling.filter(|path| path.exists()).ok_or_else(|| {
        Error::new(
            StatusCode::Unsupported,
            "daemon binary not found; set KANARIV_DAEMON_BIN to the kanariv executable",
        )
    })
}

fn wait_for_teardown(config: &Config) {
    let pid_path = config::pid_path_for_socket(&config.socket_path);
    for _ in 0..20 {
        let connected = client::probe(&config.socket_path);
        let pid_exists = pid_path.exists();
        let alive = pid_exists && pid_file_alive(&pid_path);
        if !connected && !alive {
            if pid_exists {
                let _ = fs::remove_file(&pid_path);
            }
            return;
        }
        thread::sleep(Duration::from_millis(100));
    }
}

/// Conservative liveness check: unreadable or garbage files count as live so
/// a running daemon is never declared dead. Linux uses /proc; other hosts
/// keep the full wait rather than risk a wrong fast path.
fn pid_file_alive(path: &Path) -> bool {
    let Ok(text) = fs::read_to_string(path) else {
        return true;
    };
    let Ok(pid) = text.trim().parse::<i64>() else {
        return true;
    };
    if pid <= 0 {
        return true;
    }
    #[cfg(target_os = "linux")]
    {
        Path::new(&format!("/proc/{pid}")).exists()
    }
    #[cfg(not(target_os = "linux"))]
    {
        let _ = pid;
        true
    }
}

#[cfg(unix)]
fn detach(command: &mut Command) {
    use std::os::unix::process::CommandExt;
    command.process_group(0);
}

#[cfg(windows)]
fn detach(command: &mut Command) {
    use std::os::windows::process::CommandExt;
    const DETACHED_PROCESS: u32 = 0x0000_0008;
    command.creation_flags(DETACHED_PROCESS);
}

#[cfg(not(any(unix, windows)))]
fn detach(_command: &mut Command) {}
