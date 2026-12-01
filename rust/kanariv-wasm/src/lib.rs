//! WebAssembly (`wasm32-unknown-emscripten`) C-ABI adapter for the Rust backend.

#[allow(unsafe_code)]
mod ffi {
    use std::ffi::{c_char, CStr, CString};
    use std::panic::catch_unwind;
    use std::path::PathBuf;
    use std::sync::{Mutex, OnceLock};

    use kanariv_db::Store;
    use kanariv_ipc::model::RepeatMode;
    use kanariv_ipc::Service;
    use kanariv_service::{CoreMode, Daemon, Options};

    static WASM_DAEMON: Mutex<Option<Daemon>> = Mutex::new(None);
    static WASM_LAST_JSON: Mutex<Option<CString>> = Mutex::new(None);

    fn store_json(json: String) -> *const c_char {
        let cstr = CString::new(json)
            .unwrap_or_else(|_| CString::new("{}").expect("empty object has no interior NUL"));
        let ptr = cstr.as_ptr();
        if let Ok(mut guard) = WASM_LAST_JSON.lock() {
            *guard = Some(cstr);
        }
        ptr
    }

    /// Returns a static, NUL-terminated JSON string describing this WASM build.
    #[no_mangle]
    pub extern "C" fn kanariv_wasm_build_info_json() -> *const c_char {
        static INFO: OnceLock<CString> = OnceLock::new();
        INFO.get_or_init(|| {
            let json = format!(
                r#"{{"version":"{}","backend":"rust","os":"{}","arch":"{}"}}"#,
                env!("CARGO_PKG_VERSION"),
                std::env::consts::OS,
                std::env::consts::ARCH,
            );
            CString::new(json)
                .unwrap_or_else(|_| CString::new("{}").expect("empty object has no interior NUL"))
        })
        .as_ptr()
    }

    /// Initializes an in-process `Daemon` backed by an in-memory `Store`.
    #[no_mangle]
    pub extern "C" fn kanariv_wasm_init() -> i32 {
        let res = catch_unwind(|| {
            let Ok(mut guard) = WASM_DAEMON.lock() else {
                return 1;
            };
            if guard.is_some() {
                return 0;
            }
            let store = match Store::open_in_memory() {
                Ok(s) => s,
                Err(err) => {
                    eprintln!("kanariv_wasm_init: db open failed: {err}");
                    return 2;
                }
            };
            let options = Options {
                db_path: PathBuf::from(":memory:"),
                socket_path: String::new(),
                pid_path: PathBuf::new(),
                lock_path: PathBuf::new(),
                config_path: PathBuf::new(),
                version: env!("CARGO_PKG_VERSION").to_string(),
                repeat_default: RepeatMode::Off,
                core: CoreMode::Simulated,
                log_level: 2,
            };
            *guard = Some(Daemon::new(options, Some(store)));
            0
        });
        res.unwrap_or(1)
    }

    /// Dispatches `Command::StatusReq` to the in-process `Daemon` and returns JSON.
    #[no_mangle]
    pub extern "C" fn kanariv_wasm_status_json() -> *const c_char {
        let json = catch_unwind(|| {
            let Ok(guard) = WASM_DAEMON.lock() else {
                return r#"{"initialized":false}"#.to_string();
            };
            let Some(daemon) = guard.as_ref() else {
                return r#"{"initialized":false}"#.to_string();
            };
            match daemon.dispatch(&kanariv_ipc::Command::StatusReq) {
                Ok(val) => serde_json::to_string(&val).unwrap_or_else(|_| "{}".to_string()),
                Err(err) => format!(r#"{{"error":"{}"}}"#, err.message),
            }
        })
        .unwrap_or_else(|_| r#"{"error":"panic"}"#.to_string());
        store_json(json)
    }

    /// Parses a JSON `Command` and dispatches it to the in-process `Daemon`, returning JSON.
    ///
    /// # Safety
    /// `cmd_json` must be a valid, non-null NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn kanariv_wasm_dispatch_json(cmd_json: *const c_char) -> *const c_char {
        let json = catch_unwind(|| {
            if cmd_json.is_null() {
                return r#"{"ok":false,"error":"null command"}"#.to_string();
            }
            let raw = unsafe { CStr::from_ptr(cmd_json) }.to_string_lossy();
            let cmd: kanariv_ipc::Command = match serde_json::from_str(&raw) {
                Ok(c) => c,
                Err(err) => return format!(r#"{{"ok":false,"error":"{err}"}}"#),
            };
            let Ok(guard) = WASM_DAEMON.lock() else {
                return r#"{"ok":false,"error":"lock poisoned"}"#.to_string();
            };
            let Some(daemon) = guard.as_ref() else {
                return r#"{"ok":false,"error":"not initialized"}"#.to_string();
            };
            match daemon.dispatch(&cmd) {
                Ok(val) => serde_json::to_string(&val).unwrap_or_else(|_| "{}".to_string()),
                Err(err) => format!(r#"{{"ok":false,"error":"{}"}}"#, err.message),
            }
        })
        .unwrap_or_else(|_| r#"{"ok":false,"error":"panic"}"#.to_string());
        store_json(json)
    }

    /// Shuts down and drops the in-process `Daemon`.
    #[no_mangle]
    pub extern "C" fn kanariv_wasm_shutdown() {
        if let Ok(mut guard) = WASM_DAEMON.lock() {
            *guard = None;
        }
    }
}
