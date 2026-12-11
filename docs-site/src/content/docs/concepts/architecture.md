---
title: Architecture
description: kanariv system architecture, component graph, and daemon design
---

# Architecture

kanariv is a headless music player built as a reusable C++23 library with a
client-daemon architecture.

## Component graph

<figure class="architecture-diagram" aria-label="kanariv client daemon architecture">
  <div class="architecture-node"><strong>kanariv CLI</strong><small>Rust clap, Ratatui TUI, framed JSON IPC</small></div>
  <div class="architecture-arrow" aria-hidden="true">â†“ JSON IPC Â· 4-byte big-endian framing</div>
  <div class="architecture-node">
    <strong>Daemon / Service</strong>
    <small>Coordinates the runtime components</small>
    <div class="architecture-services">
      <div class="architecture-node"><strong>Engine</strong><small>Queue and playback state</small></div>
      <div class="architecture-node"><strong>Database</strong><small>SQLite and FTS5</small></div>
      <div class="architecture-node"><strong>Player</strong><small>Decode and output</small></div>
      <div class="architecture-node"><strong>IPC</strong><small>Server and framing</small></div>
      <div class="architecture-node"><strong>Media</strong><small>Scan and decode</small></div>
      <div class="architecture-node"><strong>Config</strong><small>Paths and loading</small></div>
    </div>
  </div>
  <div class="architecture-arrow" aria-hidden="true">â†“ StatusWait Â· event-driven</div>
  <div class="architecture-node"><strong>Status snapshots</strong><small>Clients receive the next state change over IPC</small></div>
  <figcaption class="sr-only">Architecture diagram showing kanariv CLI communicating via framed JSON IPC with the Daemon/Service (Engine, Database, Player, IPC, Media, Config), which emits event-driven StatusWait snapshots.</figcaption>
</figure>

## Library targets

| Target | Responsibility |
|---|---|
| `kanariv::utils` | Errors, logging, JSON, queues, threads, versioning |
| `kanariv::types` | Shared value types |
| `kanariv::contracts` | Backend-neutral persistence ports (`Storage`, `ITrackStore`, ...) |
| `kanariv::media` | Reading, decoding, metadata, library discovery |
| `kanariv::player` | Audio output and playback primitives |
| `kanariv::storage` | SQLite storage and FTS5 search |
| `kanariv::engine` | Queue, shuffle, repeat, history, playback state |
| `kanariv::ipc` | Daemon protocol, framing, synchronous `Client` / `Session` |
| `kanariv::dsp` | EBU R128 loudness, FFT, and `cavacore` spectrum analysis |
| `kanariv::library` | Library scan, fingerprinting, and ReplayGain analysis |
| `kanariv::service` | Daemon service and in-process service host |
| `kanariv::config` | Configuration management |
| `kanariv::combined` | Single shared library (`kanariv.dll` / `libkanariv.so`) bundling the SDK |

The `kanariv` CLI/TUI binary is a thin IPC client with zero audio, database, or
DSP dependencies; the `kanarivd` daemon binary hosts the `Service` and links
`kanariv.dll` (`libkanariv.so`).

## Daemon design

The daemon owns the `Service`, which coordinates:

1. **Database** â€” SQLite with FTS5, WAL mode, `cache_size=-8000`,
   `busy_timeout=5000`
2. **Engine** â€” Queue, shuffle, repeat, cursor, playback state
3. **Player** â€” Decode thread, ring buffer, miniaudio output
4. **IPC server** â€” JSON-over-socket/named-pipe with 4-byte big-endian framing;
   `StatusReq`/`StatusWait` serve playback state with no second channel

## Client design

The `Client` is synchronous: each `send()` opens a transport connection, sends
one length-prefixed IPC request, waits for the reply, and closes the connection.
Clients do not own or start the daemon.

## Thread model

- **Control thread:** Application calls `play()`, `pause()`, `stop()`, `seek()`
- **Decode thread:** Dedicated `jthread` running `decodeLoop()`
- **Audio thread:** miniaudio callback (real-time priority)
- **IPC server thread:** Handles client connections serially

State transitions use `compare_exchange` for lock-free control where possible.

## Error handling

All fallible operations return `std::expected<T, kanariv::utils::Error>`.
Errors are not thrown across module boundaries.

## C++23 modules

Modules mirror the public headers and are opt-in. Consumers rebuild BMIs with
their own compiler; prebuilt BMIs are not portable across compilers.

## Rust backend

When configured with `--backend rust` (`-DKANARIV_USE_RUST_BACKEND=ON`), the
CLI, IPC transport, daemon service, SQLite persistence, tag writing, and OS
media-session integration are implemented by the Rust workspace under `rust/`
(`kanariv-cli`, `kanariv-service`, `kanariv-db`, `kanariv-ipc`,
`kanariv-platform`, `kanariv-tag`, `kanariv-media-session`, `kanariv-backend`,
and `kanariv-launcher`), while FFmpeg decoding, loudness analysis, and
`miniaudio` playback remain in the C++ core bridged via `kanariv-core-bridge`.
