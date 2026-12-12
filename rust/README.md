# kanariv Rust Workspace

The `rust/` Cargo workspace provides the user-facing CLI/TUI client and the
embedded `lofty` tag-writing static library for the C++23 daemon (`kanarivd`):

- `kanariv-cli` — Standalone `kanariv` CLI executable (`clap` + framed JSON IPC).
- `kanariv-tui` — Interactive Ratatui terminal UI (`kanariv tui`), enabled by default (`KANARIV_ENABLE_TUI=ON`).
- `kanariv-ipc` — Frame parser and typed JSON command/reply wire codec shared by `kanariv-cli` and `kanariv-tui`.
- `kanariv-platform` — Cross-platform Unix socket / Windows named pipe transport and process helpers.
- `kanariv-tag` & `kanariv-tag-ffi` — `lofty`-based audio tag and cover-art reader/writer exposed as a C ABI static library (`kanariv::tag_ffi`) linked into C++ `kanariv::service`.

## Build and Test

```sh
cargo fmt --manifest-path rust/Cargo.toml --all -- --check
cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings
cargo test --manifest-path rust/Cargo.toml --workspace
```

CMake invokes Cargo automatically when `KANARIV_BUILD_CLI=ON`,
`KANARIV_ENABLE_TUI=ON`, or `KANARIV_ENABLE_TAG_WRITER=ON`.
