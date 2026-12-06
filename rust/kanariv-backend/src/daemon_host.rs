use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use kanariv_db::Store;
use kanariv_ipc::model::RepeatMode;
use kanariv_service::{CoreMode, Options};
use serde_json::Value;

const FNV_OFFSET: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;

fn fnv1a64(bytes: &[u8]) -> u64 {
    let mut hash = FNV_OFFSET;
    for &b in bytes {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(FNV_PRIME);
    }
    hash
}

fn endpoint_id_for_db(db_path: &Path) -> String {
    let generic = db_path.to_string_lossy().replace('\\', "/");
    format!("{:016x}", fnv1a64(generic.as_bytes()))
}

fn default_config_path() -> PathBuf {
    #[cfg(windows)]
    if let Some(appdata) = env::var_os("APPDATA").filter(|v| !v.is_empty()) {
        return PathBuf::from(appdata).join("kanariv").join("config.json");
    }
    if let Some(xdg) = env::var_os("XDG_CONFIG_HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(xdg).join("kanariv").join("config.json");
    }
    if let Some(home) = env::var_os("HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(home)
            .join(".config")
            .join("kanariv")
            .join("config.json");
    }
    PathBuf::from("config.json")
}

fn default_db_path() -> PathBuf {
    #[cfg(windows)]
    if let Some(local_app) = env::var_os("LOCALAPPDATA").filter(|v| !v.is_empty()) {
        return PathBuf::from(local_app).join("kanariv").join("library.db");
    }
    if let Some(xdg) = env::var_os("XDG_DATA_HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(xdg).join("kanariv").join("library.db");
    }
    if let Some(home) = env::var_os("HOME").filter(|v| !v.is_empty()) {
        return PathBuf::from(home)
            .join(".local")
            .join("share")
            .join("kanariv")
            .join("library.db");
    }
    PathBuf::from("library.db")
}

fn default_socket_path(db_path: &Path) -> String {
    let id = endpoint_id_for_db(db_path);
    #[cfg(windows)]
    {
        format!(r"\\.\pipe\kanariv-{id}")
    }
    #[cfg(not(windows))]
    {
        let dir = env::var_os("XDG_RUNTIME_DIR")
            .filter(|v| !v.is_empty())
            .map(PathBuf::from)
            .unwrap_or_else(env::temp_dir);
        dir.join(format!("kanariv-{id}.sock"))
            .to_string_lossy()
            .into_owned()
    }
}

fn state_dir() -> PathBuf {
    #[cfg(windows)]
    if let Some(local_app) = env::var_os("LOCALAPPDATA").filter(|v| !v.is_empty()) {
        return PathBuf::from(local_app).join("kanariv");
    }
    if let Some(xdg) = env::var_os("XDG_RUNTIME_DIR").filter(|v| !v.is_empty()) {
        return PathBuf::from(xdg).join("kanariv");
    }
    env::temp_dir()
}

fn pid_path_for_socket(socket_path: &str) -> PathBuf {
    let id = format!("{:016x}", fnv1a64(socket_path.as_bytes()));
    state_dir().join(format!("kanariv-{id}.pid"))
}

fn lock_path_for_socket(socket_path: &str) -> PathBuf {
    let id = format!("{:016x}", fnv1a64(socket_path.as_bytes()));
    state_dir().join(format!("kanariv-{id}.lock"))
}

fn core_mode() -> CoreMode {
    match env::var("KANARIV_RUST_CORE").ok().as_deref() {
        Some("simulated") => CoreMode::Simulated,
        Some("off") => CoreMode::Off,
        _ => CoreMode::Live,
    }
}

pub fn run_daemon() -> i32 {
    let mut config_arg: Option<PathBuf> = None;
    let mut db_override: Option<PathBuf> = None;
    let mut socket_override: Option<String> = None;
    let mut foreground = false;
    let mut show_version = false;
    let mut show_help = false;

    let mut args = env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--config" | "-c" => {
                if let Some(v) = args.next() {
                    config_arg = Some(PathBuf::from(v));
                }
            }
            "--db" => {
                if let Some(v) = args.next() {
                    db_override = Some(PathBuf::from(v));
                }
            }
            "--socket" => {
                if let Some(v) = args.next() {
                    socket_override = Some(v);
                }
            }
            "--foreground" | "-f" => foreground = true,
            "--daemon" => {}
            "--version" | "-v" => show_version = true,
            "--help" | "-h" => show_help = true,
            other => {
                eprintln!("kanarivd: unknown argument '{other}'");
                return 2;
            }
        }
    }

    if show_help {
        println!("kanarivd - kanariv music player daemon");
        println!("Usage: kanarivd [--config <path>] [--db <path>] [--socket <path>] [--foreground] [--version]");
        return 0;
    }
    if show_version {
        println!("kanarivd {}", env!("CARGO_PKG_VERSION"));
        return 0;
    }

    let config_path = config_arg.unwrap_or_else(default_config_path);
    let mut db_path = default_db_path();
    let mut socket_path = String::new();
    let mut repeat_default = RepeatMode::Off;
    let mut log_level = 2;

    if let Ok(text) = fs::read_to_string(&config_path) {
        if let Ok(Value::Object(map)) = serde_json::from_str::<Value>(&text) {
            if let Some(Value::String(s)) = map.get("dbPath") {
                if !s.is_empty() {
                    db_path = PathBuf::from(s);
                }
            }
            if let Some(Value::String(s)) = map.get("socketPath") {
                socket_path.clone_from(s);
            }
            if let Some(Value::String(s)) = map.get("repeatDefault") {
                repeat_default = match s.as_str() {
                    "all" => RepeatMode::All,
                    "one" => RepeatMode::One,
                    _ => RepeatMode::Off,
                };
            }
            if let Some(Value::Number(n)) = map.get("logLevel") {
                if let Some(i) = n.as_i64() {
                    log_level = i as i32;
                }
            }
        }
    }

    if let Some(db) = db_override {
        db_path = db;
    }
    if let Some(sock) = socket_override {
        socket_path = sock;
    }
    if socket_path.is_empty() {
        socket_path = default_socket_path(&db_path);
    }

    if !foreground {
        let Ok(exe) = env::current_exe() else {
            eprintln!("start failed: cannot resolve current executable");
            return 1;
        };
        let mut owned: Vec<String> = vec!["--foreground".to_string()];
        if config_path.exists() {
            owned.push("--config".to_string());
            owned.push(config_path.to_string_lossy().into_owned());
        } else {
            owned.push("--db".to_string());
            owned.push(db_path.to_string_lossy().into_owned());
            owned.push("--socket".to_string());
            owned.push(socket_path.clone());
        }
        let refs: Vec<&str> = owned.iter().map(String::as_str).collect();
        if let Err(err) = kanariv_platform::spawn_detached(&exe, &refs) {
            eprintln!("start failed: couldn't daemonize ({err})");
            return 1;
        }
        return 0;
    }

    if let Some(parent) = db_path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let db_display = db_path.to_string_lossy().replace('\\', "/");
    let store = match Store::open(&db_path) {
        Ok(store) => store,
        Err(err) => {
            eprintln!("start failed: {err} (db: {db_display})");
            return 1;
        }
    };

    let options = Options {
        db_path,
        socket_path: socket_path.clone(),
        pid_path: pid_path_for_socket(&socket_path),
        lock_path: lock_path_for_socket(&socket_path),
        config_path,
        version: env!("CARGO_PKG_VERSION").to_string(),
        repeat_default,
        core: core_mode(),
        log_level,
    };

    println!("starting daemon foreground at {socket_path} db={db_display}");
    let stop = Arc::new(AtomicBool::new(false));
    let stop_handler = Arc::clone(&stop);
    let _ = ctrlc::set_handler(move || {
        stop_handler.store(true, Ordering::SeqCst);
    });

    match kanariv_service::run(options, Some(store), &stop) {
        Ok(()) => 0,
        Err(err) => {
            eprintln!("daemon error: {} (dbPath={db_display})", err.message);
            1
        }
    }
}
