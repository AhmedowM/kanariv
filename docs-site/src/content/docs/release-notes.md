---
title: Release Notes
description: kanariv release history and changelog
---

# Release Notes

## v3.3.0 (latest)

- **Audiophile DSP & Playback Engine:** Lock-free `SilenceDetector` (RMS/dBFS silence skipping with cosine resume splice), Extended DSP Effects Suite (`BassBoost`, Schroeder/Freeverb `Reverb`, Mid/Side `StereoWidener` + Vocal Removal, 8D `AutoPanner`), and `miniaudio` AAudio Exclusive + Bit-Perfect bypass modes.
- **CUE Sheet Support (Schema `v15`) & Local Enhanced LRC (ELRC):** Parse `.cue` sheets into virtual track ranges (`cue_start_ms`..`cue_end_ms`) and parse local word-by-word `<mm:ss.xx>` Enhanced LRC synced lyrics completely offline.
- **Offline Audio Converter & A-B Clip Cutter (`AudioExport`):** Export full tracks or `A-B` loop segments with fade-in/out via `kanariv::media::transcodeAudio()` and `AudioExport` IPC.

## v3.2.0

- **Android Home-Screen Widgets (Jetpack Glance):** 3 Material You home-screen widgets (`4×1` Compact, `4×2` Full, `4×2` Synced Lyrics) wired directly to Kanariv's playback engine.
- **Android Auto (`Media3` `MediaLibraryService`):** Native Android Auto browsing (`Recently Played`, `All Songs`, `Playlists`) and offline FTS5 voice search.
- **Per-Device Audio & EQ Auto-Profiles (Schema `v14`):** Automatically switches saved EQ preset, preamp, crossfeed, and volume per connected Bluetooth device, USB-C DAC, wired headset, or speaker.
- **True Folder-Tree Browser & Batch Filename Tagging:** Hierarchical `LibraryFolderTree` browsing + `%track% - %artist% - %title%` tag extraction and safe file renaming (`TagsFromFilename`, `RenameFromTags`).
- **Multi-Skin Now Playing & Foldable Support:** Selectable `NowPlayingSkin` templates (`Kanariv Glass`, `Classic`, `Expressive`, `Minimal`) + Jetpack `WindowInfoTracker` foldable tabletop/book posture detection.

## v3.1.0

- **Independent Pitch Shift (`±12` semitones):** Pitch transposition independent of playback speed via `signalsmith-stretch`, wired across C++23 SDK, IPC, `kanariv eq pitch`, and the Compose EQ screen.
- **Sleep Timer Volume Fade-Out:** Smooth equal-power fade-out over the final seconds of a timed or track-count sleep timer without altering saved user volume.
- **AutoEQ Parametric Profile Import & Offline Catalog:** Equalizer APO `ParametricEQ.txt` parser (`EqImportAutoEq`, `kanariv eq import-autoeq`) plus a bundled offline searchable catalog of popular headphones & IEMs.
- **Library Exclusions, Short-Clip Filter, Duplicate Finder & Audiobook Resume (Schema `v13`):** Skip excluded folders and short clips during scans, detect duplicate tracks, and auto-resume long-form tracks or audiobook folders from their last position.
- **On-Device Listening Calendar & Recaps:** 100% local listening heatmap (last 12 weeks), streaks, peak listening hour, and top highlights inside Library → Most Played → Recap.

## v3.0.0

- **Compose Multiplatform Android & Desktop GUI:** Unified `:shared`, Android `:app`, and Desktop `:desktop` frontend with 4 surface themes, 5 backdrop modes (including GPU-offloaded reactive 3D studio sculptures), multi-layer customizable visualizers (`Auto`/`Cava`/`Raw FFT`/`Smart FFT`), scrubbable gesture transitions, stationary drag-reorder, two-pane landscape layouts, Sleep Timer, synced `.lrc` lyrics, live `AudioFeaturesReq` analysis, multi-queue & custom playlist management, batch tag editing, non-blocking `Preview`, and Graphic/Parametric EQ & DSP controls.
- **Real-time DSP, Visualizers & Playback:** `signalsmith-stretch` v1.3.2 `TimeStretcher`, RBJ 10-band `GraphicEq10`, `ParametricEq`, `SoftLimiter`, Bauer `bs2b` `Crossfeed`, `AudioAnalyzer` / `SpectrumAnalyzer` / `SpectrumVisualizer` (`cava` 1.0.0 parity) / Butterworth `VisualizerTracker`, ReplayGain 2.0, A-B repeat, and live `Engine::setPlaybackPolicy()` reload.
- **Multi-queue, Bookmarks & Synced Lyrics:** `QueueManager` with per-queue persisted playback state, `Storage::bookmarks()`, `Storage::lyrics()`, `CurrentTrackView`, `EngineEventBus`, and TagLib v2.3.2 tagging.
- **WebAssembly & Build Provenance:** Single-threaded `wasm32-unknown-emscripten` build (`kanariv`) with `IDBFS`/`WASMFS` persistence and ESM/TS wrapper, plus `BuildInfoReq`/`BuildInfo` C++ build provenance.
- **Multi-platform Packaging:** 4-ABI universal Android APK (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`), Linux `DEB`/`RPM`, Windows `NSIS` installer, macOS `codesign`, and WASM release archives.

## v3.0.0-rc4

- **Compose Multiplatform Android & Desktop GUI (`android/`):** Unified `:shared`, Android `:app`, and Desktop `:desktop` frontend with 4 surface themes (`Frosted Glass`, `Liquid Glass`, `Liquid Metal`, `Material` 3), 5 backdrop modes (including a GPU-offloaded AGSL/GLES 2.0 reactive 3D studio sculpture backdrop), multi-layer customizable visualizers (`Auto`/`Cava`/`Raw FFT`/`Smart FFT` + 60Hz/120Hz pacing), scrubbable gesture transitions, stationary drag-reorder, two-pane landscape layouts, redesigned Sleep Timer (`N` minutes / `N` songs + finish track), synced `.lrc` lyrics, live `AudioFeaturesReq` analysis, multi-queue & custom playlist management, batch tag editing, non-blocking quick-audition `Preview`, Graphic/Parametric EQ & DSP controls, and 4-ABI universal Release APK (`arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`) packaging.
- **SDK DSP, Visualizer & Playback upgrades:** Replaced WSOLA with MIT `signalsmith-stretch` v1.3.2 (`TimeStretcher`), unified `SpectrumVisualizer`, added Butterworth raw-PCM `VisualizerTracker` + `VisualizerFrameReq`, moved A-B repeat / Sleep Timer / `.lrc` parsing into the C++ SDK, added native paused track switching + `peekNext`/`peekPrev` metadata, optional `qid`/`play_next` queue insertion, and vendored `third_party/` with `versions.json`.
- **Live engine policy reload, async `Preview` & time-range stats:** `ConfigSet`, `ConfigImport`, and `ConfigReset` apply playback policies live via `Engine::setPlaybackPolicy()`; `Preview` is non-blocking, seekable, and cancellable; `LibraryStats` supports optional `since_ms` for `All Time | 30 Days | 7 Days` Most Played analytics; background MediaSession callbacks throttled for ~46% lower background CPU.

## v3.0.0-rc3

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
