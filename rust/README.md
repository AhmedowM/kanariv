# kanariv-rs (Rust rewrite, in progress)

**Destination:** one Rust binary that owns everything except the realtime audio
thread — CLI, daemon, IPC server and client, decode path, ring buffer, audio
output, file tags and persistence. The C++ tree is the reference implementation
every Rust layer is validated against, not a permanent partner.

Work is sequenced from the edges inward so each step has a live oracle. Today
that is four layers plus a pilot:

1. `kanariv-ipc` — a reusable, FFI-free codec and transport for the existing
   IPC wire. It models all 69 commands and all 28 result kinds key-for-key
   against `src/ipc/command_json.cpp` / `src/ipc/result_json.cpp`, with a
   hardened frame parser and mutation tests.
2. `kanariv-platform` — the OS half of that transport: named pipes and Unix
   sockets, file locks, pid liveness, deadline-aware transfers.
3. `kanariv-cli` (binary `kanariv-rs`) — the Rust frontend at CLI parity with the
   C++ shell, and the host of the Rust daemon (`--daemon --foreground`).
4. `kanariv-service` — the daemon: the single-instance rule, the lifecycle files,
   and the dispatch subset that answers without a database or an audio device.
5. `kanariv-media` — the `src/media` side that is not the audio thread yet: today
   the audio-extension set both binaries must agree on, which decides what a scan
   collects and whether a `queue add` argument is a file. Decode, ring and output
   arrive here with the media phase.
6. `kanariv-db` — a link-free reimplementation of the SQLite persistence layer
   (schema, FTS5 search, queue positioning, playlists, history, bookmarks,
   lyrics), promoted during the DB phase.
7. `kanariv-db-ffi` — a read-only C ABI (`cdylib`) over `kanariv-db`, plus a
   standalone C++ parity executable. It measured cross-language cost and is a
   pilot, not the daemon's persistence path.
8. `kanariv-core-bridge` — the `cxx` control plane the C++ audio core is attached
   through. A Rust binary opens the daemon's database through
   `kanariv::db::Database`, attaches a real `kanariv::engine::Engine`, plays the
   queue that `kanariv-db` wrote, and reads the position clock back across the
   boundary — the whole §15.1 shape, proven by eight tests.
   `kanariv-service` consumes it behind `--features core`: the nine transport
   commands, `bookmark goto`, volume and the queue settings (`shuffle`, `repeat`,
   `switch`, and the permutation the playback listing orders by) then answer from the
   engine instead of the daemon's mirror, which is what the same shape looks like from a
   client. It stays opt-in because the feature needs the release-CRT tree below, and
   every other gate runs without one.

Nothing except this bridge links C++ or uses FFI, and no Rust code runs on a decode
or audio thread: the isolation rule is that Rust enters the media path last, with a
benchmark and a latency spike behind it. Until then the C++ `kanariv` binary is
the one built by default, and every Rust target is opt-in.

## Workspace layout

```
rust/
  Cargo.toml          # workspace (ipc + platform + cli + service + media + db + db-ffi + core-bridge)
  kanariv-ipc/        # wire codec, client and server transport (no CLI policy)
    src/frame.rs      # [u32 BE length][JSON], 16 MiB cap
    src/command.rs    # typed Command, exact C++ JSON, both directions
    src/reply.rs      # typed Reply/Payload parsing
    src/serialize.rs  # the write half: every result kind in C++ key order
    src/model.rs      # Track, Playlist, Status records, wire enums
    src/server.rs     # accept loop, envelope, deadlines, client cap
    tests/            # golden schema, reply fixtures, mutation/fuzz, server
  kanariv-platform/   # every platform unsafe call lives here
    src/windows.rs    # named pipes: SDDL DACL, instance recycle, wake-on-close
    src/unix.rs       # 0700 socket dir + socket, stale unlink, wake-on-close
    src/lib.rs        # Endpoint, Listener, Stream, deadline-aware transfers
  kanariv-cli/        # CLI, config discovery, daemon lifecycle
  kanariv-db/         # experimental SQLite parity crate (not linked)
    src/schema.rs     # schema/pragmas/triggers, the C++ ladder's v10 end state
    src/store.rs      # CRUD, 3-stage search, queue gaps, history, playlists
    src/state_store.rs # the engine-state sidecar, byte for byte
    tests/schema_parity.rs  # compares SCHEMA against src/db/migration.cpp
    tests/store.rs          # behavior tests (17 total across both files)
  kanariv-service/    # the daemon: lifecycle, state, dispatch
    src/lib.rs        # run(): single-instance gate, pid/socket, teardown order
    src/state.rs      # Playback behind one lock, status_seq and its condvar
    src/dispatch.rs   # the C++ gate order, then the ported handlers
    src/reads.rs      # the storage-backed reads
    src/queues.rs     # the queue mutations, and the engine's queue state with them
    src/writes.rs     # history, bookmarks, lyrics, rating, library remove, preview
    src/playlists.rs  # the playlist family, including the M3U/PLS/JSON import readers
    src/engine_state.rs # loadState/saveStateLocked for the sidecar
    src/core.rs       # the attached engine, or the reason there is not one (feature `core`)
    src/config.rs     # src/config/raw.cpp: the daemon-side raw key/value store
    src/wire.rs       # kanariv-db rows to the wire's records
    tests/core.rs     # the daemon with a real engine behind the transport
  kanariv-media/      # the audio-extension contract (src/media/audio_ext.hpp)
  kanariv-db-ffi/     # read-only C ABI pilot (cdylib, not linked)
    include/kanariv/db_ffi.h  # C contract: open/close/search/get/string_free
    src/lib.rs                # JSON-returning ABI + status mapping
    parity.cpp                # C++ harness: same DB through both layers
  kanariv-core-bridge/ # cxx control plane over the C++ core (facade + glue, static)
    src/bridge.rs             # the #[cxx::bridge]: HostStatus, Outcome, CoreHost
    src/lib.rs                # safe wrapper: Code, PlaybackState, CoreHost
    include/kanariv/core/host.hpp # the C++ facade, realtime-thread-guarded
    cpp/host.cpp              # its implementation, compiled by build.rs
    tests/handshake.rs        # what the Windows handshake must prove
    build.rs                  # codegen + C++ compile, and the single-SQLite link rule
  CMakeLists.txt      # optional KANARIV_ENABLE_RUST_CLI / _RUST_DB / _RUST_DB_FFI
```

## Scope

Implemented (parity with the C++ shell's slice):

| Group | Commands |
| --- | --- |
| Lifecycle | `start [--foreground]`, `shutdown` |
| Transport | `play`, `pause`, `resume`, `restart`, `stop`, `next`, `prev`, `seek`, direct play (`kanariv PATH... [--save]`) |
| Reporting | `status`, `status --watch` / `--follow`, `info`, `volume`, `version` |
| Queue | `queue list`, `queue queues`, `queue tracks`, `queue switch`, `queue create`, `queue delete`, `queue clear`, `queue shuffle`, `queue repeat` |
| Config | `config get`, `config set`, `config list`, `config export`, `config import`, `config reset` |
| Device | `device list`, `device set`, `device test` |
| Playlist | `playlist list`, `playlist tracks`, `playlist create`, `playlist add`, `playlist load`, `playlist save`, `playlist delete`, `playlist rename`, `playlist export`, `playlist import` |
| Library | `library scan`, `library analyze`, `library search`, `library stats`, `library add`, `library remove`, `library list`, `library favorites`, `library maintenance` |
| Tags | `tag edit`, `tag get` (record, single field, cover art to a file), `tag batch`, `track rate` |
| History | `history list`, `history clear`, `bookmark list`, `bookmark add`, `bookmark remove`, `bookmark goto` |
| Lyrics | `lyrics set` (text or `--file`), `lyrics get` (record, `--out` to a file, `--live` streamed), `lyrics remove` |

`--daemon --foreground` hosting is implemented: `kanariv-rs` spawns itself the way
`shell.cpp` does and runs the Service in-process. What is not is `preview`'s local
player — `App::previewFile` opens a `player::Player` and blocks on it
(`src/app/preview.cpp`), so the media phase owns it; the daemon's half, a bare
acknowledgement, already answers. The command keeps working through the C++ binary until then.
What the daemon phase no longer needs is transport work: `kanariv-ipc::server` is the listening
half; what the daemon still lacks is device control (the bridge has no enumeration
surface yet), the media commands (`scan`, `analyze`, `add`) and the tag writer. The
playback commands and `bookmark goto` are answered by a real engine once the daemon is
built with `--features core`; without it they keep the `Unsupported` reply the phase
boundary asks for.

## Streams

`status --watch` and `lyrics get --live` poll the daemon over one reused
connection (`client::Session`), because a reconnect every 500 ms would churn a
daemon thread per update. Both observe a Ctrl+C stop flag installed by `ctrlc`,
which on Windows costs no crate the CLI does not already compile. The lyric
stream ends on stop, on a track change, or ten seconds past the last timestamp;
the status stream runs until stopped and retries an unreachable daemon with
capped backoff, without the lyric loop's retry limit.

The live parser is `detail::parseLrc` including its quirks: a bracket body needs
the closing `]` at index 9 or later, so a bare `[mm:ss]` line is dropped and only
`[mm:ss.xx]` or longer parses, and the fraction is padded left-to-right so
`[01:02.5]` would mean 500 ms had the gate let it through.

## Build

```sh
cargo build --release            # from rust/
cargo test --workspace
cargo fmt --all --check
cargo clippy -p kanariv-cli -p kanariv-ipc -p kanariv-db -p kanariv-db-ffi --all-targets -- -D warnings
```

`kanariv-core-bridge` is the exception to those four lines: its build script
compiles C++ and links the C++ core statically, so it needs a **release-CRT** tree
— a Debug one fails `link.exe` with LNK2038 on `_ITERATOR_DEBUG_LEVEL`. That is the
same tree §15.5 asks Phase D to add for benchmarks, and it is cheap: about 54
targets and 50 MB.

```sh
python scripts/configure.py release --toolchain clang \
  --define KANARIV_BUILD_STATIC=ON
cargo test -p kanariv-core-bridge
cargo test -p kanariv-service --features core    # the daemon with an engine attached
KANARIV_RUST_CORE=simulated kanariv-rs start     # the same daemon as a client sees it
```

`KANARIV_RUST_CORE=live|simulated` picks the engine's backend: `simulated` is the parity
harness's mode, a wall-clock position and a silent output, so a device-less host still
exercises the whole transport. A core-backed binary imports FFmpeg's DLLs, which have to
be reachable on `PATH`.

The tree comes from `KANARIV_CPP_BUILD_DIR`, else the release candidates under
`build/`, and the bridge takes its compiler from that tree so the C++ build stays
the source of truth. It also leaves the tree's `sqlite3.lib` out of the link: that is an
import library, and beside `kanariv-db`'s bundled SQLite it would put two independent
SQLite engines on one database file — separate page caches, separate lock tables, and no
`SQLITE_BUSY` where the two layers should be coordinating. One bundle, reached by both,
is the rule.

Via CMake (off by default; the C++ build is untouched when disabled):

```sh
python scripts/configure.py dev --toolchain clang \
  --define KANARIV_ENABLE_RUST_CLI=ON --build
# or: cmake -DKANARIV_ENABLE_RUST_CLI=ON ...

python scripts/configure.py dev --toolchain clang \
  --define KANARIV_ENABLE_RUST_DB=ON
cmake --build build/dev-clang-ninja-x64 --target kanariv_db_check

python scripts/configure.py dev --toolchain clang \
  --define KANARIV_ENABLE_RUST_DB_FFI=ON
cmake --build build/dev-clang-ninja-x64 --target test_rust_db_ffi
ctest -R test_rust_db_ffi --output-on-failure
```

The CMake target `kanariv_rs` runs `cargo build --release -p kanariv-cli` and
stages the binary next to the C++ `kanariv` executable. `kanariv_rs_check`
runs rustfmt, clippy, and the CLI/IPC test suites. `kanariv_db_check` runs the
same gates for `kanariv-db`; `kanariv_db_ffi_check` does so for the ABI crate.
Neither is part of the default build.

On memory-constrained hosts (8 GB and below), parallel rustc/clang jobs can
exhaust RAM and fail with `memory allocation ... failed` or
`STATUS_STACK_BUFFER_OVERRUN`. Cap the job counts, for example:

```sh
CARGO_BUILD_JOBS=2 cmake --build build/rust-cli-clang --target kanariv_rs_check
```

## kanariv-db (experimental)

`kanariv-db` reimplements the persistence slice of `kanariv::db::Database`
directly on rusqlite 0.42 with bundled SQLite (FTS5 enabled). It exists to
measure whether a Rust DB is worth pursuing, not to ship.

Parity mechanisms:

- `tests/schema_parity.rs` reads `src/db/migration.cpp`, extracts the
  `baseSchema` literal, and asserts that every statement in it also appears in
  `SCHEMA` (the crate may add its own pragmas). The C++ migration ladder stays
  the single source of truth; the test fails if either side drifts.
- `tests/store.rs` exercises the behaviors that are easy to get subtly wrong:
  fingerprint uniqueness, source/library-id normalization, `date_added == 0`
  -> NULL, the three-stage search (exact MATCH -> prefix MATCH -> escaped
  LIKE with FTS errors tolerated), FTS trigger propagation on update/delete,
  queue gaps/midpoint insertion/renormalization, transactional batch rollback,
  playlist reorder, history + play-count updates, bookmarks/lyrics upsert, and
  cascade deletes.

Implemented surface: tracks (insert/update/get/lookup/delete/rating/dirty/
list/search), queues and queue items (including batch enqueue and positioning),
manual playlists, libraries, playback history and stats, bookmarks, and lyrics.

Known gaps (intentionally untouched in this experiment): write batching, smart
playlists, engine-state persistence, JSON import/export, and
scanning/maintenance. The daemon does not link the crate, so the C++ layer
remains authoritative. Because rusqlite 0.42 needs a newer compiler, the crate
declares `rust-version = "1.89.0"` while the workspace MSRV stays 1.75 for the
IPC/CLI crates.

The parity harness also caught a real defect in this crate: the FTS join used
the unqualified shared SELECT list, so `title`/`artist` were ambiguous and
every FTS stage failed silently into the LIKE fallback. The fields are now
qualified, and `search_uses_fts_stemming_not_only_like` guards the FTS path
(a stemming-only match that LIKE cannot produce).

## kanariv-db-ffi (C ABI pilot)

`rust/kanariv-db-ffi` builds a small `cdylib` exposing:

```c
KanarivDbHandle* kanariv_db_ffi_open(const char* path, char** error);
void             kanariv_db_ffi_close(KanarivDbHandle* handle);
int32_t          kanariv_db_ffi_search_json(KanarivDbHandle*, const char* query,
                                            int32_t limit, char** json, char** error);
int32_t          kanariv_db_ffi_get_track_json(KanarivDbHandle*, int64_t id,
                                               char** json, char** error);
void             kanariv_db_ffi_string_free(char* value);
```

Status codes are 0/1/2/3 (ok / invalid argument / not found / internal), and
every returned string is owned by the caller. Search returns a JSON array;
lookup returns one JSON object. JSON keeps the ABI to scalars and byte strings
while still exercising allocation, serialization, and error mapping.

`parity.cpp` opens a temporary on-disk database, inserts tracks through the
C++ `Database`, then queries the same file through the ABI and compares:
result sets for nine queries (FTS, prefix, LIKE fallback, literal `%`, operator
stripping, quoted phrase, empty/blank, no match), full field equality for
lookup, and the error mappings. It runs as CTest case `test_rust_db_ffi`.

The harness also prints a timing line. Measured with both sides in Release
(`release` intent, clang, 2000 iterations of `search("Abb", 10)` on a
four-track database), the medians were ~320 us for the C++ `searchTracks`
call and ~590 us for `search_json`, with ~10% of the Rust number coming from
JSON plus ABI marshaling (the crate alone measured ~540 us). Most of the
remaining time sits in SQLite statement handling on both sides, not at the
boundary. Treat these as ballpark figures: the corpus is tiny, run-to-run
noise is around 20% on a desktop Windows host, both sides prepare statements
per call, and Rust links bundled SQLite 3.54.1 while C++ uses the system
3.49.1. A realistic-size library benchmark is needed before drawing cost
conclusions.

Deliberately not done: implementing the kanariv persistence ports, sharing an
open connection or
mutex across the boundary, and linking the ABI into the daemon. Those are the
expensive, risky steps this pilot is meant to inform.

## Talking to the daemon

`kanariv-ipc` speaks the wire in both directions. `kanariv-platform` owns the OS
calls, so the crate above it stays free of `unsafe` (`unsafe_code = "forbid"`
holds workspace-wide; only the platform crate declares its own policy):

- It speaks the 4-byte big-endian length + JSON wire protocol
  (`rust/kanariv-ipc/src/frame.rs`), with the same 16 MiB frame cap enforced
  before allocation.
- `Command` covers every variant of `ipc::toJson(const Command&)`, including
  C++'s explicit `null` optionals and `idOrIndex`/`newName`/`deltaPct`
  spellings.
- `Reply` covers every variant of `ipc::toJson(const Result&)` plus
  `LibraryStatsDetailed`; unknown future types become `Reply::Other` and keep
  their raw JSON.
- The CLI locates the socket/pid files exactly like `kanariv::config`,
  including the `kanariv-<endpoint>` name.
- `serialize::result` is the write half of `src/ipc/result_json.cpp`: every
  result kind, in the order the C++ inserts its keys, because `ordered_json` +
  a compact `dump()` means a client transcript diff reads that order. It also
  keeps the two rules the read half is tolerant about and the wire is not: a
  `float` volume is widened to `double` (`0.8` leaves the daemon as
  `0.800000011920929`), and companion strings are dropped when empty
  (`transition`, `detail`, `cover_mime`, `cover_data`) while the strings the CLI
  prints stay as `""`. `tests/serialize.rs` parses each C++-ordered sample and
  asserts the re-emitted bytes match, so key drift fails a test rather than a
  parity run.
- `tests/live_wire.rs` (gitignored driver: `build/parity-serialize.sh`) repeats
  that check against a running C++ daemon instead of a sample, and currently
  rebuilds 23 of the 28 kinds exactly from the bytes the daemon wrote.
- `server::Server` is `src/service/ipc_server.cpp`'s transport half with the
  daemon left out: a `Service` callback receives the typed `Command` and returns
  a result object. It mirrors the C++ contracts that the existing CLI depends on
  — byte-mode pipes behind an owner/admin/system SDDL, 0700 Unix sockets, 32
  concurrent clients then a `Busy` frame, a 16 MiB ceiling that closes without a
  reply, a 5 s idle close, replies kept to 4 KiB writes, and `{"id","ok",…}`
  dumped compact. `tests/server.rs` runs them over a real pipe, including
  keep-alive on one connection and the byte-exact envelope.
- `start` spawns the C++ daemon: `KANARIV_DAEMON_BIN` when set, otherwise a
  `kanariv`/`kanariv.exe` sibling of the running executable.

## The Rust daemon

`kanariv-service` is the daemon half, hosted by `kanariv-rs --daemon
--foreground` — a separate crate inside the same binary, which is how the C++
ships it (`src/service` is a component, `kanariv` is the executable). The CLI
resolves the paths and hands them in as `Options`, so nothing in the crate
rediscovers a database or an endpoint.

Ported and gated:

- `Service::create`'s three gates in order — the flock/`CreateFile` lock, a live
  pid file, a live endpoint — each with the C++'s own `AlreadyExists` wording,
  and the teardown order that ends with the lock name removed while the handle
  is still held (so Windows leaves an empty `.lock`, as the C++ does). The
  pid/lock *names* are keyed by the resolved socket path
  (`service::detail::socketScopedPath`), not by the database: `Config` always
  fills `socketPath`, so a live C++ daemon on `…/library.db` writes
  `kanariv-00868e1413960bd2.lock` for the pipe `…d9f23c4280c1c0e1`, and a
  second daemon on the same database with a different socket gets its own names.
- `dispatch`'s two gates in order: `shuttingDown_` answers `State "service is
  shutting down"` before anything else, then `commandRunsWithoutDatabase`
  decides whether a storage-less daemon answers at all.
- The handlers that need no database: `Status`, `StatusWait` (parked on the
  change counter, wake and timeout indistinguishable), `Shutdown`, `ConfigGet`,
  `ConfigList`, `ConfigSet` with the raw store's JSON-or-string rule and the
  `logLevel` canonicalization, and `VolumeSet` with the C++'s percent-on-the-wire
  and restore-level bookkeeping. Reads never bump the sequence, which is what
  keeps `status --watch` quiet.
- The storage-backed reads, against the `kanariv-db` store the host opened:
  `QueueList`/`QueueQueues`, `LibraryList`/`LibrarySearch`/`LibraryStats`,
  `PlaylistList`/`PlaylistTracks`, `HistoryList`, `BookmarkList`, `LyricsGet`,
  `TagGet`, `Info`, and the database half of `Status` (`q_size`/`q_idx`/title).
  The error texts are the db layer's, including the ones it leaves empty, and
  `library stats` reproduces both the serialization asymmetry (a `top_tracks`
  of `0` still answers `[]`) and the artist splitter's one-character advance.
  `TagGet cover` stays `Unsupported` until the tags phase.
- The exit-time persist guard. `shell.cpp:164` builds it *before* the `--daemon`
  return and `isMutating` counts `o.global.daemon`, so a host that started with
  no config file writes the modeled snapshot on the way out — after teardown,
  which drops raw keys another process added while it served. The harness
  reproduces that, so the omission would be visible rather than theoretical.
- The engine-state sidecar, `<db>.state.json` — the file the *running* C++ daemon also
  reads and writes, so its bytes are part of the contract, not an implementation
  detail. `kanariv-db::StateStore` reproduces `dump(2)` plus a newline, the widened
  `f32`→`f64` volume (`0.4` prints as `0.4000000059604645`), the one-generation `.prev`
  rotation and the atomic temp-and-rename, with `parseState`'s rule that a wrong version
  or a mistyped `shuffle`/`shuffle_perm` makes the whole record unusable rather than
  partly trusted. The daemon loads it when it attaches a library — which is the *only*
  source of its volume, since `EngineConfig` has no volume field — normalizes it the way
  `loadState` does (queue by name, permutation dropped when the queue changed size, the
  cursor clamped against it, the track resolved by id hint then by path), and writes it at
  `setVolume`'s once-a-second throttle and unconditionally on shutdown.
  `build/parity-daemon.sh` compares the live record, the exited record and the rotated
  generation.
- The queue mutations, which brought the engine's queue half with them: `QueueCreate`,
  `QueueDelete`, `QueueSwitch`, `QueueAdd`, `QueueAddBatch`, `QueueRemove`,
  `QueueRemoveBatch`, `QueueMove`, `QueueClear`, `QueueShuffle`, `QueueRepeat`. A queue is not
  just rows in a table — the daemon also holds which queue is active, where its cursor sits,
  which permutation shuffle plays it in, and its repeat mode — so `src/queues.rs` is
  `dispatch_queue.cpp` and `engine_queue.cpp` together: `#pos:`/`#id:` selectors (a bare number
  is rejected, not guessed), the `added|duplicate|failed` report both add forms share, the K5
  re-read after a chunked enqueue fails partway, the permutation that a move translates and an
  add extends, and the record write each of those owns. A permutation reference that no longer
  matches the queue stays in memory on purpose — valid entries first, then whatever is left in
  listing order — because C++ does not renumber on remove or clear either.
  `Engine::Impl::switchQueue`'s and `setShuffle`'s rollback survives: the change is applied,
  persisted, and put back if the persist fails, so memory never runs ahead of the record.
  Two things are deliberately *not* here: `PlayFiles`, and `queue add` of a file the library
  has never seen — `ensureLibraryTrack` fingerprints, decodes and tags it first, so those
  arrive with the media phase. The `queue clear` stop is unreachable for the same reason: with
  `Play` unported the transport is always stopped, which is also why the harness's stop branch
  cannot diverge.
- The engine-free writes. `src/writes.rs` is `HistoryClear`, `BookmarkAdd`/`Remove`,
  `LyricsSet`/`Remove`, `TrackRate`, `LibraryRemove` and `Preview` — the last because the daemon's
  half of `preview` really is an acknowledgement, the local player running in the CLI process.
  `src/playlists.rs` is the playlist family: `Create`/`Add`/`Delete`/`Rename`/`Save`/`Export`/
  `Import`/`Load`, including the `--play` form once a core is attached and the M3U/PLS/JSON
  readers that turn a file into track
  ids and the `matched|skipped|duplicates` report. Three contracts came out of the live gate
  rather than out of the source: bookmarks list as `ORDER BY created, id` and not by position;
  `playlistGetTracks` resolves the playlist row *before* the join, so an unknown id is `NotFound`
  rather than the empty list that `export` would write as a zero-track file; and the C++ db layer
  carries a `NotFound` message in exactly one place — `no lyrics for track` — which is why those
  texts live in `kanariv-db` while the handlers blank everything else.
  The unported commands answer `Unsupported` naming the phase that owns them — media layer for
  `library scan|add|analyze|maintenance` and for `device list|set|test`, tag writer for `tag
  edit|batch`, and the missing core for the transport set and `bookmark goto` in a daemon built
  without `--features core` — so `dispatch fell through:` means only a routing bug. That matters
  for `playlist add <path>`: the C++ CLI sends a `LibraryAdd` for an unseen path first, so the
  path form belongs to the media phase while the `--id` form is already served.
- Library maintenance: `src/writes.rs`'s handler plus `kanariv-db`'s `maintenance` module,
  which is `src/db/maintenance.cpp` -- the pass that classifies every row's path, counts the
  paths more than one row shares, and prunes the rows whose files are gone. It needs no
  decoder, so it ported before scan. Three of the C++'s distinctions are the point of the
  module: a path is only *missing* when the filesystem says so cleanly (a path the OS will not
  name is `Unknown`, and an `Unknown` row is never deleted); duplicates are grouped by path
  rather than fingerprint and are report-only, because choosing a canonical row would need
  queue, history, bookmark and metadata policies; and a prune re-checks each path the instant
  before it deletes the row, then answers `Empty` -- the count it removed never reaches the
  client. `Store::library_report` in the C++ is this maintenance pass, so the stats method is
  now `library_stats`, matching `Database::libraryStats`.
- The config family, completing `dispatch_config.cpp`: `ConfigReset` for one key, for nothing
  (`""` is an argument error, checked twice), or for the whole file -- where the C++ *deletes* it,
  because a missing config is the compiled defaults and an empty one is a corrupt read.
  `ConfigExport`/`ConfigImport` are file copies around `resolveConfigPath`, which every config
  handler calls at entry and which the Rust handlers had been skipping. Import validates the
  contents before the live file is touched and only the keys the loader reads: five must be
  strings, two may be a number, a null or a parseable level name, and unknown keys are copied
  through untouched so a newer build's config still imports. The gate dumps a nested config file
  for the first time, which is what pins `dump(2)`'s indentation, array form and -- because
  `kanariv::utils::Json` is `ordered_json` and the workspace builds serde_json with
  `preserve_order` -- its key order.
- One C++ bug the gate caught and fixed: `ipc::LibraryList` declared `sort`/`order`
  and `App::libraryList` filled them, but `command_json.cpp` wrote neither and read
  neither, so `library list --sort title` was answered with `ORDER BY id` for as long
  as the flag has existed. `b5e89c7` puts both keys on the wire with a tolerant read,
  and `e20b906` threads them into the store's sort whitelist. `kanariv-ipc` still
  parses a payload without either key (`a_library_list_request_without_the_sort_keys_parses`),
  because a client built before the fix sends exactly that.

`build/parity-daemon.sh` is the interop gate: one side launches the C++ daemon,
the other the Rust one, and the *same* C++ `kanariv.exe` CLI drives both. Its
transcript — status renders, `--json` payloads, ~45 read commands, ~45 queue mutations, ~60 write
commands with the three playlist export files they leave behind, ~30 config commands with the file
they export, and a maintenance pass whose prune deletes rows and leaves the audio files behind,
config and volume replies, the config file while serving and after exit, the engine record and
its rotated generation, the lifecycle file list — diffs empty. Device commands answer
`Unsupported` on both sides of that gate. Playback has its own: `build/parity-playback.sh` runs
the same C++ CLI's transport commands against the C++ daemon and against the Rust daemon built
with `--features core` and `KANARIV_RUST_CORE=live` -- both on the machine's real output -- and
diffs the transcript with only the wall clock normalized. Track ids, every error code and text,
the volume family, the engine record and its cursor are compared as they came. The gate still seeds both sides with the
C++ daemon, because creating a library row needs a fingerprint, a decoded duration and tags.
The queue block keeps its shuffle cases on a one-row queue: the C++ builds its permutation from
`std::random_device`, so `[0]` is the only permutation two binaries can agree on byte for byte,
and multi-row permutation behaviour is pinned by Rust unit tests instead.
Note that the C++ `start` spawns *itself* (`GetModuleFileNameW`), so a harness must use
each side's own `start`: `KANARIV_DAEMON_BIN` is a Rust-CLI hook, and pointing the C++
CLI at it quietly leaves the C++ in charge.

The codec tests are the executable schema contract: golden JSON for every
command, fixtures for every reply kind, and deterministic random/mutation
tests that assert the frame and reply parsers never panic on arbitrary input
(no nightly or libFuzzer required).

The socket name embeds `endpointIdForDb`, a specified FNV-1a 64-bit hash of
the generic UTF-8 database path rendered as 16 hex digits
(`src/config/paths.cpp`). Because the algorithm is specified rather than
`std::hash`, the name is identical on every toolchain and target, and
`src/hash.rs` reproduces the C++ test vectors exactly.

## Notes

- Exit codes match the C++ shell: `106` invalid argument, `109` not found,
  `105` daemon not running / bad state, `1` other runtime errors, and `2`
  (`exitUsage`) for rejected parses and hand-written grammar checks.
- Human output mirrors `cli/src/shell/output_formatter.cpp`; `--json` re-encodes
  the same IPC result payload.
- Epoch dates (`history` rows, `info`'s `last_played`) render in the machine's
  local zone through `chrono`, whose `"%Y-%m-%d %H:%M"` is the same pattern the
  C++ formatter hands to `strftime`. It is a `kanariv-cli` dependency only, with
  default features off, and adds just `num-traits` and `windows-link` to the tree.
- `version` reports Rust build provenance in the C++ label layout; the values
  naturally differ (compiler/std/runtime).

Known output differences (content-equivalent):

- Windows line endings: C++ stdout runs in text mode and emits CRLF; Rust
  writes LF. Strip `\r` when diffing captures.
- JSON key order: the daemon preserves insertion order, serde_json emits
  sorted keys. Payloads are structurally identical; object key order is not
  part of the wire contract.
- Malformed invocations: clap and CLI11 word their parse errors differently.
  The process status matches: rejected parses and hand-written grammar checks
  exit 2 (`exitUsage`), help and version exit 0. Direct play is the one place
  the grammar is hand-written on both sides, and it agrees: `PATH...` and
  `--save` take no subcommand, `--save` alone needs a `PATH`, a glob or folder
  that matches nothing warns, and a path that does not exist fails the run.
