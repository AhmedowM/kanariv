use std::ffi::{c_char, c_int, CStr};
use std::path::PathBuf;

unsafe fn opt_cstr(ptr: *const c_char) -> Option<String> {
    if ptr.is_null() {
        return None;
    }
    let s = unsafe { CStr::from_ptr(ptr) }
        .to_string_lossy()
        .into_owned();
    if s.is_empty() {
        None
    } else {
        Some(s)
    }
}

/// C ABI entry point called by the C++ `kanariv tui` subcommand.
///
/// # Safety
/// `config_path`, `socket_path`, `daemon_bin`, and `build_info_json` must each
/// be either null or a valid null-terminated UTF-8/platform C string.
#[no_mangle]
pub unsafe extern "C" fn kanariv_tui_run(
    config_path: *const c_char,
    socket_path: *const c_char,
    daemon_bin: *const c_char,
    build_info_json: *const c_char,
) -> c_int {
    let options = kanariv_tui::LaunchOptions {
        config_path: unsafe { opt_cstr(config_path) }.map(PathBuf::from),
        socket_path: unsafe { opt_cstr(socket_path) },
        daemon_bin: unsafe { opt_cstr(daemon_bin) }.map(PathBuf::from),
        build_info_json: unsafe { opt_cstr(build_info_json) },
    };
    match kanariv_tui::run(options) {
        Ok(()) => 0,
        Err(err) => {
            eprintln!("kanariv tui: {err}");
            1
        }
    }
}
