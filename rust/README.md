# kanariv Rust Workspace

The `rust/` Cargo workspace provides the user-facing CLI/TUI client for the
C++23 daemon (`kanarivd`):

- `kanariv-cli` — Standalone `kanariv` CLI executable (`clap` + framed JSON IPC).
- `kanariv-tui` — Interactive Ratatui terminal UI (`kanariv tui`), enabled by default (`KANARIV_ENABLE_TUI=ON`).
- `kanariv-ipc` — Frame parser and typed JSON command/reply wire codec shared by `kanariv-cli` and `kanariv-tui`.
- `kanariv-platform` — Cross-platform Unix socket / Windows named pipe transport and process helpers.

## Build and Test

```sh
cargo fmt --manifest-path rust/Cargo.toml --all -- --check
cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings
cargo test --manifest-path rust/Cargo.toml --workspace
```

CMake invokes Cargo automatically when `KANARIV_BUILD_CLI=ON` (and not targeting Emscripten or Android).
