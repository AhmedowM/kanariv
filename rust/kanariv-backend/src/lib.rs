//! Single dynamic library (`kanariv.dll` / `libkanariv.so` / `libkanariv.dylib`)
//! bundling the Rust daemon/service, IPC, DB, tag, media, and C++ audio core bridge.

mod daemon_host;

#[allow(unsafe_code)]
mod ffi {
    use std::ffi::{c_char, CStr, CString};
    use std::panic::{catch_unwind, AssertUnwindSafe};
    use std::path::PathBuf;
    use std::sync::atomic::AtomicBool;
    use std::sync::{Arc, OnceLock};

    use kanariv_db::Store;
    use kanariv_ipc::model::RepeatMode;
    use kanariv_service::{CoreMode, Options};

    const _: () = assert!(std::mem::size_of::<AtomicBool>() == 1);

    /// Returns a static, NUL-terminated JSON string describing this shared library's build
    /// provenance (version, commit, compiler, backend, linkage, build profile, OS, arch).
    #[no_mangle]
    pub extern "C" fn kanariv_build_info_json() -> *const c_char {
        static INFO: OnceLock<CString> = OnceLock::new();
        INFO.get_or_init(|| {
            let json = format!(
                "{{\"version\":\"{}\",\"backend\":\"rust\",\"linkage\":\"dynamic\"}}",
                env!("CARGO_PKG_VERSION")
            );
            CString::new(json)
                .unwrap_or_else(|_| CString::new("{}").expect("empty object has no interior NUL"))
        })
        .as_ptr()
    }

    /// Runs the `kanarivd` daemon entry point using process `std::env::args()`.
    #[no_mangle]
    pub extern "C" fn kanariv_rs_daemon_main() -> i32 {
        if let Ok(code) = catch_unwind(crate::daemon_host::run_daemon) {
            code
        } else {
            eprintln!("kanariv_rs_daemon_main: caught Rust panic across FFI boundary");
            1
        }
    }

    /// Runs the Rust `kanariv-service` daemon loop in-process for C++ `Host` consumers.
    ///
    /// # Safety
    /// - All string pointers must be valid, NUL-terminated UTF-8 C strings (or null for empty;
    ///   `db_path` must be non-null and non-empty).
    /// - If `stop_flag` is non-null, it must point to a valid, byte-sized atomic boolean
    ///   (ABI-compatible with `std::atomic<bool>` / `AtomicBool`, size 1, align 1) that
    ///   remains alive and valid for concurrent atomic loads for the entire blocking duration
    ///   of this call.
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
        let res = catch_unwind(AssertUnwindSafe(|| {
            let to_string = |ptr: *const c_char| -> String {
                if ptr.is_null() {
                    String::new()
                } else {
                    unsafe { CStr::from_ptr(ptr) }
                        .to_string_lossy()
                        .into_owned()
                }
            };
            let db_raw = to_string(db_path);
            if db_raw.is_empty() {
                eprintln!("kanariv_rs_service_run: db_path is null or empty");
                return 1;
            }
            let db = PathBuf::from(db_raw);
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
        }));
        if let Ok(code) = res {
            code
        } else {
            eprintln!("kanariv_rs_service_run: caught Rust panic across FFI boundary");
            1
        }
    }
}
