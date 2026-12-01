//! Static CLI binary entrypoint for `kanariv-rs`.

use std::process::ExitCode;

fn main() -> ExitCode {
    ExitCode::from(u8::try_from(kanariv_cli::run()).unwrap_or(1))
}
