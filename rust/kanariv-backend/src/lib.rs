//! Single dynamic library (`kanariv_rs.dll`) bundling the Rust CLI, IPC, service, DB, tag,
//! media, and C++ audio core bridge.

#[allow(unsafe_code)]
mod ffi {
    use std::ffi::{c_char, CStr};
    use std::path::PathBuf;
    use std::sync::atomic::AtomicBool;
    use std::sync::Arc;

    use kanariv_db::Store;
    use kanariv_ipc::model::RepeatMode;
    use kanariv_service::{CoreMode, Options};

    /// Runs the full `kanariv-rs` CLI / daemon entry point using process `std::env::args()`.
    #[no_mangle]
    pub extern "C" fn kanariv_rs_main() -> i32 {
        kanariv_cli::run()
    }

    /// Runs the Rust `kanariv-service` daemon loop in-process for C++ `Host` consumers.
    ///
    /// # Safety
    /// All string pointers must be valid, NUL-terminated UTF-8 C strings (or null for empty).
    #[no_mangle]
    pub unsafe extern "C" fn kanariv_rs_service_run(
        db_path: *const c_char,
        socket_path: *const c_char,
        pid_path: *const c_char,
        lock_path: *const c_char,
        config_path: *const c_char,
        version: *const c_char,
        simulated: bool,
        stop_flag: *const AtomicBool,
    ) -> i32 {
        let to_string = |ptr: *const c_char| -> String {
            if ptr.is_null() {
                String::new()
            } else {
                unsafe { CStr::from_ptr(ptr) }
                    .to_string_lossy()
                    .into_owned()
            }
        };
        let db = PathBuf::from(to_string(db_path));
        let store = match Store::open(&db) {
            Ok(s) => Some(s),
            Err(err) => {
                eprintln!("kanariv_rs_service_run: db open failed: {err}");
                return 1;
            }
        };
        let options = Options {
            db_path: db,
            socket_path: to_string(socket_path),
            pid_path: PathBuf::from(to_string(pid_path)),
            lock_path: PathBuf::from(to_string(lock_path)),
            config_path: PathBuf::from(to_string(config_path)),
            version: to_string(version),
            repeat_default: RepeatMode::Off,
            core: if simulated {
                CoreMode::Simulated
            } else {
                CoreMode::Live
            },
            log_level: 2,
        };
        let local_stop = Arc::new(AtomicBool::new(false));
        let stop_ref: &AtomicBool = if stop_flag.is_null() {
            &local_stop
        } else {
            unsafe { &*stop_flag }
        };
        match kanariv_service::run(options, store, stop_ref) {
            Ok(()) => 0,
            Err(err) => {
                eprintln!("kanariv_rs_service_run: {}", err.message);
                1
            }
        }
    }
}
