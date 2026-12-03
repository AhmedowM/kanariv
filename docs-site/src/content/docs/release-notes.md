---
title: Release Notes
description: kanariv release history and changelog
---

# Release Notes

## v3.0.0-rc1 (latest)

- **WebAssembly (`wasm32-unknown-emscripten`):** Single-threaded `.js`/`.wasm` builds for both C++ (`kanariv_cpp`) and Rust (`kanariv_rust`) with `IDBFS`/`WASMFS` persistence, `Engine::tick()` / `Daemon::tick()`, `MemorySource`, `navigator.mediaSession`, and the ESM/TS wrapper (`bindings/wasm/kanariv.mjs`).
- **Rust backend parity:** `--backend rust` workspace (`kanariv-cli`, `kanariv-service`, `kanariv-db`, `kanariv-ipc`, `kanariv-platform`, `kanariv-tag`, `kanariv-media-session`, `kanariv-backend`, `kanariv-launcher`) bridged to the shared C++ audio/media core via `kanariv-core-bridge`.
- **Lyrics & batch tagging:** `lyrics set|get|remove` (including `--synced` and `lyrics get --live`) and `tag batch --file <path> [--dry-run] [--json]`.
- **DSP & ReplayGain 2.0:** Dedicated per-track `AudioOutput` gain factor (`ReplayGain` survives user volume changes and crossfades), `kanariv::dsp`, and `kanariv::library`.
- **Breaking / ABI cleanup:** `Engine` now drives shared `player::Pipeline`; removed `PlayerOptions::sampleRate`/`channels` and retired legacy `engine_state` table and shared-memory status channel in favor of `StatusReq`/`StatusWait`. `service::ServiceConfig` composes `kanariv::config::Config` via `.base`.

## v2.0.0

- **BREAKING — Project rename (`caudio` → `kanariv`):** Namespace is now `kanariv::`, headers live under `include/kanariv/`, CMake package is `kanariv::*`, CLI binary is `kanariv`, build options use `KANARIV_*`, and runtime paths moved to `~/.config/kanariv` and `~/.local/share/kanariv`.
- **OS media-session integration:** Windows SMTC, Linux MPRIS v2.2 over D-Bus, and macOS Now Playing / remote commands with metadata, artwork, and playback controls.
- **Event-driven status & library analytics:** `Client::waitForStatus()` + `StatusWait` IPC (`status --watch`), `library stats --top-tracks/--top-albums/--top-genres/--top-artists`, `library list --sort/--order`, `tag get cover`, smart playlists (`playlist create --smart`), track ratings, and `library maintenance report|prune`.

## v1.8.0

- Daemon soak gate green (`minsize`, 300/300 audio and no-audio decks)
- 206/206 tests on `dev-clang` and `dev-msvc`
- C++23 modules support with import-graph scanning on GCC 14+ and Clang 19+

## v1.7.0

- Installable component libraries and umbrella shared target
- JSON IPC with 4-byte big-endian framing
- Gapless playback with sample-accurate seeking

## Earlier releases (`v1.0.0` – `v1.6.0`)

See [CHANGELOG.md](https://github.com/AhmedowM/kanariv/blob/master/CHANGELOG.md)
for the complete per-version history back to `v0.4.0`.

## Versioning

kanariv follows semantic versioning. Releases are built from:
- Linux: `release-lto-gcc`
- macOS/Windows: `release-lto-clang`
