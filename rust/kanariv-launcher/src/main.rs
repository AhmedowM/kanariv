//! Thin dynamic-linked CLI launcher that delegates to `libkanariv` (`kanariv_rs_main`).

use std::process::ExitCode;

#[allow(unsafe_code)]
extern "C" {
    fn kanariv_rs_main() -> i32;
}

#[allow(unsafe_code)]
fn main() -> ExitCode {
    let code = unsafe { kanariv_rs_main() };
    ExitCode::from(u8::try_from(code).unwrap_or(1))
}
