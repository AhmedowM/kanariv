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
use std::process::Command;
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
    let mut owned_args: Vec<String> = vec!["--foreground".to_string()];
    if !config.config_path.as_os_str().is_empty() {
        owned_args.push("--config".to_string());
        owned_args.push(config.config_path.to_string_lossy().into_owned());
    } else {
        if !config.db_path.as_os_str().is_empty() {
            owned_args.push("--db".to_string());
            owned_args.push(config.db_path.to_string_lossy().into_owned());
        }
        if !config.socket_path.is_empty() {
            owned_args.push("--socket".to_string());
            owned_args.push(config.socket_path.clone());
        }
    }
    let arg_refs: Vec<&str> = owned_args.iter().map(String::as_str).collect();
    if let Err(err) = kanariv_platform::spawn_detached(&binary, &arg_refs) {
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
fn run_foreground(config: &Config) -> Result<Outcome> {
    let binary = daemon_binary()?;
    let mut cmd = Command::new(&binary);
    cmd.arg("--foreground");
    if !config.config_path.as_os_str().is_empty() {
        cmd.arg("--config").arg(&config.config_path);
    } else {
        if !config.db_path.as_os_str().is_empty() {
            cmd.arg("--db").arg(&config.db_path);
        }
        if !config.socket_path.is_empty() {
            cmd.arg("--socket").arg(&config.socket_path);
        }
    }
    let status = cmd
        .status()
        .map_err(|err| Error::io(format!("start failed: couldn't start daemon ({err})")))?;
    if !status.success() {
        return Ok(Outcome::fail(format!(
            "start failed: daemon exited with {}",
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
    let names: &[&str] = if cfg!(windows) {
        &["kanarivd.exe", "kanariv.exe"]
    } else {
        &["kanarivd", "kanariv"]
    };
    if let Ok(exe) = env::current_exe() {
        if let Some(dir) = exe.parent() {
            for name in names {
                let sibling = dir.join(name);
                if sibling.exists() {
                    return Ok(sibling);
                }
            }
        }
    }
    Err(Error::new(
        StatusCode::Unsupported,
        "daemon binary not found; set KANARIV_DAEMON_BIN to the kanarivd executable",
    ))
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
/// a running daemon is never declared dead.
fn pid_file_alive(path: &Path) -> bool {
    let Ok(text) = fs::read_to_string(path) else {
        return true;
    };
    let Ok(pid) = text.trim().parse::<u32>() else {
        return true;
    };
    if pid == 0 {
        return true;
    }
    kanariv_platform::pid_alive(pid)
}


