---
title: Release Notes
description: kanariv release history and changelog
---

# Release Notes

## Unreleased (upcoming v3.0.0-rc4)

- **Compose Multiplatform Android & Desktop GUI (`android/`):** Unified `:shared`, Android `:app`, and Desktop `:desktop` frontend with 4 surface themes (`Frosted Glass`, `Liquid Glass`, `Liquid Metal`, `Material`), 5 backdrop modes, live 60 fps Cava visualizer, interactive waveform seekbar, synced `.lrc` lyrics, live `AudioFeaturesReq` analysis, multi-queue inspection & drag-reorder, custom playlist drag-reorder & `.m3u`/`.pls`/`.json` import/export, batch tag editing (`TagBatchEdit`), non-blocking quick-audition `Preview`, Android `ACTION_VIEW` (`PlayFiles`), Graphic/Parametric EQ & DSP controls, and Desktop Named Pipe + Unix socket transport.
- **Live engine policy reload & async `Preview`:** `ConfigSet`, `ConfigImport`, and `ConfigReset` now apply `replayGain`, `crossfadeMs`, `fadeInMs`, `fadeOutMs`, `interTrackGapMs`, and `clearStopsPlayback` live via `Engine::setPlaybackPolicy()`; `Preview` is non-blocking and cancellable (`Preview::stop`); Android JNI unlocks `dispatchCommand` for `StatusWait` and `WaveformGet`.
- **Time-range Most Played analytics:** Added optional `since_ms` filter to `LibraryStats` (`history(started_at)`) powering `All Time | 30 Days | 7 Days` Most Played charts across tracks, artists, albums, and genres.

## v3.0.0-rc3 (latest)

- **DSP & inline audio processing:** Added real-time `AudioAnalyzer` and `SmartSpectrumAnalyzer` (`Smart` visualizer backend), RBJ 10-band `GraphicEq10`, `ParametricEq`, `SoftLimiter`, Bauer `bs2b` headphone `Crossfeed`, balance/mono downmix, 8 ms start micro-fade-in, `waveform` overview generator, pure C++ WSOLA `timestretch`, `EqPresetStore` CRUD, `kanariv eq` CLI subcommands, and `[6] EQ` TUI tab.
- **Stereo tap & `cava` 1.0.0 parity:** Interleaved stereo PCM tap (`copyStereoPcmSince`) and `CavaAnalyzer` aligned with official `cava` `1.0.0` (noise reduction `0.77`, steady chunks, exact band count, center-mirrored stereo output).
- **C++ Build provenance (`BuildInfoReq`/`BuildInfo`):** `kanariv-rs version` and `Settings → About / Build` now show **`Engine (C++)`** (`kanarivd + kanariv.dll`) with baked library versions and C++ standard alongside **`Frontend (Rust)`**.
- **Packaging & signing:** Added Linux `DEB`/`RPM`, Windows `NSIS` installer, Android (`arm64-v8a`, `armeabi-v7a`, `x86_64`) and WASM release archives, ad-hoc macOS `codesign`, optional GPG signing of `SHA256SUMS`, Sigstore build provenance attestations, and bake-off install/smoke verification.
- **Bug fixes & cleanup:** Fixed `[6] EQ` tab panic, preroll fade-in playback-start volume spike, TUI UTF-8 mojibake, `cava_plan` free order, `scripts/build-ffmpeg.py` MSYS2 detection, and switched shell completions to `clap_complete`.

## v3.0.0-rc2

- **Multi-queue management & API composition:** Per-queue persisted playback state, `QueueManager` (`Engine::queueManager()`), `CurrentTrackView` (`Engine::currentTrack()`), `EngineEventBus` (`Engine::events()`), `Storage::bookmarks()`, `Storage::lyrics()`, and global queue/shuffle policy settings (`queueActivationPolicy`, `playingEntryPolicy`, `shuffleMode`, `shuffleCyclePolicy`).
- **TagLib v2.3.2 restored & header cleanup:** Replaced `lofty` (`kanariv-tag-ffi`) with TagLib v2.3.2, removed dead `vendor/nlohmann` and `ipc/{command,result}.hpp` forwarders, flattened `types/command.hpp` and `types/result.hpp`, and renamed `types/db.hpp` → `types/storage.hpp`.
- **CLI & TUI parity:** Added `kanariv queue jump <id>` and `queue tracks --queue <id>`; added TUI queue/playlist authoring, Lyrics & Bookmarks modals, track rating (`Alt+0..5`), ReplayGain analysis (`A`), device test (`t`), enum config cycling, and dirty-rect cover skipping to eliminate visualizer lag.

## v3.0.0-rc1

- **WebAssembly (`wasm32-unknown-emscripten`):** Single-threaded `.js`/`.wasm` C++ build (`kanariv_cpp`) with `IDBFS`/`WASMFS` persistence, `Engine::tick()`, `MemorySource`, `navigator.mediaSession`, and the ESM/TS wrapper (`bindings/wasm/kanariv.mjs`).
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
