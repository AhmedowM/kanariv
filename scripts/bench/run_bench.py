#!/usr/bin/env python3
"""Phase D benchmark harness (§15.5): one scripted client, both Release daemons.

Usage:
    py -3 scripts/bench/run_bench.py --quick          # smoke counts, about a minute
    py -3 scripts/bench/run_bench.py                 # §15.5's full counts
    py -3 scripts/bench/run_bench.py --metrics size,cold,readiness,latency
    py -3 scripts/bench/run_bench.py --cpp build/release-clang-ninja-x64/kanariv.exe \
                                     --rs  rust/target/release/kanariv-rs.exe

Writes JSON to `--out` (default `build/bench/results-<stamp>.json`) and the Markdown report to
`--report` (default `.dev/reports/rust-bench.md`).

Release-vs-Release, one corpus, both sides in the same run. The library is seeded once --
`library scan` through the C++ daemon, the only binary here that can build a row (fingerprint,
decode, tags) -- and the resulting `library.db` is copied into each side's root, so both daemons
open identical bytes and neither pays for a second scan. Ratios are Rust/C++: above 1.00 means
the Rust binary is slower. §15.5's thresholds are eligibility inputs, not adoption gates (§0).

`--quick` shrinks every count. It exists to prove the harness runs, and the report says so on
its face, because a quick number read as a pass is the failure mode this script was written to
avoid.
"""

from __future__ import annotations

import argparse
import ctypes
import math
import json
import os
import platform
import shutil
import statistics
import struct
import subprocess
import sys
import time
from array import array
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import benchlib as B  # noqa: E402

REPO = Path(__file__).resolve().parents[2]

FULL = {
    "tracks": 10_000,
    "cold_runs": 30,
    "ready_runs": 30,
    "latency_reps": 5,
    "latency_calls": 200,
    "tag_files": 100,
    "search_reps": 5,
    "rss_samples": 3,
    "idle_seconds": 60,
    "rss_marks": (1000, 10_000),
}
QUICK = {
    "tracks": 200,
    "cold_runs": 5,
    "ready_runs": 5,
    "latency_reps": 3,
    "latency_calls": 40,
    "tag_files": 12,
    "search_reps": 3,
    "rss_samples": 1,
    "idle_seconds": 5,
    "rss_marks": (1000, 2000),
}

THRESHOLDS = {
    "cli_cold_start": 1.10,
    "daemon_readiness": 1.20,
    "command_p95": 1.15,
    "daemon_rss": 1.10,
}

GROUPS = {
    "status": [{"type": "StatusReq"}, {"type": "Info"}],
    "queue": [
        {"type": "QueueList", "order": "added"},
        {"type": "QueueQueues"},
        {"type": "HistoryList", "limit": 20},
    ],
    "library": [
        {"type": "LibraryList", "limit": 50, "offset": 0},
        {"type": "LibraryStats"},
        {"type": "PlaylistList"},
    ],
    "search": [
        {"type": "LibrarySearch", "query": "tone", "limit": 20},
        {"type": "LibrarySearch", "query": "Track 7", "limit": 20},
        {"type": "LibrarySearch", "query": "zznomatch", "limit": 20},
    ],
    # Both binaries reach the same C++ engine for these, so the group compares dispatch cost
    # and the engine's own lock rather than two implementations of a transport.
    "transport": [
        {"type": "VolumeSet", "level": 30.0},
        {"type": "Pause"},
        {"type": "Seek", "seconds": 5.0},
        {"type": "StatusReq"},
    ],
}

TAG_FORMATS = {
    "mp3": ["-codec:a", "libmp3lame", "-q:a", "9"],
    "flac": ["-codec:a", "flac"],
    "ogg": ["-codec:a", "libvorbis", "-q:a", "4"],
    "m4a": ["-codec:a", "aac", "-b:a", "192k"],
}


class Side:
    """One binary, its own data root, and the daemon answering for it.

    `core` is `KANARIV_RUST_CORE`: the Rust daemon without it runs `CoreMode::Off`, which answers
    the transport commands, `bookmark goto` and the whole tag family with `Unsupported`. A bench
    that forgets it measures two error paths and calls the ratio a win. The C++ binary ignores the
    variable.
    """

    def __init__(self, name: str, binary: Path, root: Path, core: str = "simulated"):
        self.name = name
        self.binary = binary.resolve()
        self.root = root.resolve()
        self.data = self.root / "kanariv"
        self.db = self.data / "library.db"
        self.pipe = B.endpoint(self.db)
        self.env = B.data_dir(self.root)
        self.env["KANARIV_RUST_CORE"] = core
        self.core = core
        self.proc = None
        self.notes: list[str] = []

    def start(self) -> float:
        self.proc = B.spawn_daemon(self.binary, self.env)
        self.pipe = B.discover_endpoint(self.root, self.db)
        return B.wait_ready(self.db, path=self.pipe)

    def ensure(self) -> None:
        if self.proc is None or self.proc.poll() is not None:
            self.start()

    def stop(self) -> None:
        if self.proc is None:
            return
        B.shutdown(self.db, path=self.pipe)
        try:
            self.proc.wait(timeout=8)
        except subprocess.TimeoutExpired:
            self.proc.kill()
            self.notes.append("daemon needed kill after Shutdown")
        self.proc = None

    def client(self) -> B.Client:
        return B.Client(self.pipe)

    def cli(self, args: list[str], timeout: float = 120.0) -> tuple[float, int, str]:
        return B.run(self.binary, args, self.env, timeout)


# --- corpus ---------------------------------------------------------------------------------


def make_music(directory: Path, count: int, seconds: float = 0.25) -> None:
    """`count` deterministic 8 kHz tones, each distinct so no two fingerprints collide."""
    directory.mkdir(parents=True, exist_ok=True)
    rate = 8000
    frames = int(rate * seconds)
    for index in range(count):
        hz = 180 + 7 * index
        values = array(
            "h",
            (int(12000 * math.sin(2.0 * math.pi * hz * step / rate)) for step in range(frames)),
        )
        samples = values.tobytes()
        header = bytearray(44)
        header[0:4] = b"RIFF"
        struct.pack_into("<I", header, 4, 36 + len(samples))
        header[8:12] = b"WAVE"
        header[12:16] = b"fmt "
        struct.pack_into("<IHHIIHH", header, 16, 16, 1, 1, rate, rate * 2, 2, 16)
        header[36:40] = b"data"
        struct.pack_into("<I", header, 40, len(samples))
        (directory / f"tone-{index:05d}.wav").write_bytes(bytes(header) + bytes(samples))


PRIME_FILE = "zz-prime.wav"


def make_prime_tone(directory: Path, seconds: float = 300.0) -> Path:
    """One long tone, so a primed `Play` is still playing when the transport group runs.

    The corpus tones are 0.25 s, and an ended track answers `Pause` with "not playing" and
    `Seek` with "no track" -- measured, that is the cheapest reply the engine makes, so an
    unprimed transport column is an error path, not latency.
    """
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / PRIME_FILE
    if not path.exists():
        rate = 8000
        frames = int(rate * seconds)
        tone = array(
            "h",
            (int(9000 * math.sin(2.0 * math.pi * 200 * step / rate)) for step in range(frames)),
        ).tobytes()
        header = bytearray(44)
        header[0:4] = b"RIFF"
        struct.pack_into("<I", header, 4, 36 + len(tone))
        header[8:12] = b"WAVE"
        header[12:16] = b"fmt "
        struct.pack_into("<IHHIIHH", header, 16, 16, 1, 1, rate, rate * 2, 2, 16)
        header[36:40] = b"data"
        struct.pack_into("<I", header, 40, len(tone))
        path.write_bytes(bytes(header) + tone)
    return path


def scan(side: Side, directory: Path) -> None:
    """`library scan --path DIR`, the C++ CLI's only route to a directory of audio."""
    elapsed, code, output = side.cli(
        ["library", "scan", "--path", B.generic(directory), "--json"], timeout=7200
    )
    if code != 0:
        raise RuntimeError(f"scan of {directory.name} failed ({code}): {output[-400:]}")
    side.notes.append(f"scanned {directory.name} in {elapsed:.1f}s")


def copy_state(source: Path, target: Path) -> None:
    """Same rows and sidecar on both sides, without a second scan.

    `config.json` is rewritten rather than copied: it pins `dbPath` and `socketPath` to the
    seed's absolute paths, so a copied file makes the side open the seed's database and listen
    on the seed's endpoint -- a daemon that is up but answers a different pipe name than the
    client derives from its own root. Lock and pid files never travel.
    """
    target.mkdir(parents=True, exist_ok=True)
    for name in ("library.db", "library.db.state.json", "library.db.state.json.prev"):
        found = source / name
        if found.exists():
            shutil.copy2(found, target / name)
    for stale in list(target.glob("kanariv-*.lock")) + list(target.glob("kanariv-*.pid")):
        stale.unlink()
    config = json.loads((source / "config.json").read_text(encoding="utf-8"))
    db = B.generic(target / "library.db")
    config["dbPath"] = db
    config["socketPath"] = B.endpoint(target / "library.db")
    (target / "config.json").write_text(json.dumps(config, indent=2), encoding="utf-8")


def ffmpeg_binary(build_dir: Path) -> str | None:
    """The FFmpeg this tree was configured against, then whatever is on `PATH`.

    The cache is the source of truth because the harness must encode with the same
    libraries the daemon decodes with; `PATH` alone can point at a different build.
    """
    cache = build_dir / "CMakeCache.txt"
    if cache.exists():
        for line in cache.read_text(encoding="utf-8", errors="replace").splitlines():
            if line.startswith("FFmpeg_AVCODEC_LIBRARY:FILEPATH="):
                lib = Path(line.split("=", 1)[1].strip())
                for candidate in (lib.parent.parent / "bin" / "ffmpeg.exe", lib.parent / "ffmpeg"):
                    if candidate.exists():
                        return str(candidate)
    return B.which("ffmpeg")


def make_tag_corpus(music: Path, target: Path, count: int, ffmpeg: str | None) -> dict:
    """`count` clips per container, transcoded from the seeded tones with FFmpeg."""
    if ffmpeg is None:
        return {}
    sources = sorted(music.glob("tone-*.wav"))[:count]
    made = {}
    for extension, args in TAG_FORMATS.items():
        folder = target / extension
        folder.mkdir(parents=True, exist_ok=True)
        written = 0
        for index, source in enumerate(sources):
            out = folder / f"clip-{index:04d}.{extension}"
            if B.encode_with_ffmpeg(ffmpeg, source, out, args):
                written += 1
        if written:
            made[extension] = written
    return made


# --- metrics --------------------------------------------------------------------------------


def metric_size(side: Side) -> dict:
    exe = side.binary
    imports, closure = resolve_closure(exe)
    dll_bytes = 0
    found = []
    for name in sorted(closure):
        # Beside the binary first, then PATH: the C++ tree ships its component DLLs next to
        # the exe, while FFmpeg lives in the bundle the build was configured against. Counting
        # only the first would credit the Rust binary with a footprint it does not have.
        candidates = [exe.parent / name]
        for folder in os.environ.get("PATH", "").split(os.pathsep):
            if folder:
                candidates.append(Path(folder) / name)
        candidates.extend((exe.parent / name.lower(), Path(exe.parent) / "ffmpeg" / name))
        candidate = next((path for path in candidates if path.exists()), None)
        if candidate is not None:
            dll_bytes += candidate.stat().st_size
            found.append(name)
    return {
        "exe_bytes": exe.stat().st_size,
        "imports": imports,
        "import_closure": sorted(closure),
        "imports_resolved": found,
        "dll_bytes_resolved": dll_bytes,
        "unresolved": sorted(set(closure) - set(found)),
        "total_bytes": exe.stat().st_size + dll_bytes,
    }


def resolve_closure(exe: Path) -> tuple[list[str], set[str]]:
    """Every library the binary needs, walking the component DLLs beside it.

    Only the exe's own imports undercount the C++ side: it reaches FFmpeg through `media.dll`,
    which sits next to it, while the Rust binary imports FFmpeg directly. Both sets are the same
    libraries; the graph is what makes the totals comparable.
    """
    direct = resolve_imports(exe)
    seen: set[str] = set()
    queue = [name for name in direct]
    while queue:
        name = queue.pop()
        if name in seen or name.lower().startswith(("api-ms-win", "ntdll", "kernel32", "advapi32", "bcrypt")):
            continue
        seen.add(name)
        candidate = exe.parent / name
        if candidate.exists() and candidate.suffix.lower() == ".dll":
            queue.extend(resolve_imports(candidate))
    return direct, {name for name in seen if not name.lower().startswith(("api-ms-win", "ntdll"))}


def resolve_imports(exe: Path) -> list[str]:
    """The shared libraries the binary needs, from the PE import table or `ldd`."""
    if B.IS_WINDOWS:
        tool = B.which("objdump")
        if tool is None:
            return []
        done = subprocess.run([tool, "-p", str(exe)], capture_output=True, text=True)
        names = [
            line.split(":", 1)[1].strip()
            for line in done.stdout.splitlines()
            if line.strip().startswith("DLL Name:")
        ]
        return sorted(set(names))
    done = subprocess.run(["ldd", str(exe)], capture_output=True, text=True)
    names = [
        part.split("/")[-1]
        for line in done.stdout.splitlines()
        for part in line.split()
        if ".so" in part and part.split("/")[-1].startswith(("lib", "ld"))
    ]
    return sorted(set(names))


def metric_cold_start(side: Side, runs: int) -> dict:
    samples = []
    for _ in range(runs):
        elapsed, code, output = side.cli(["status", "--json"], timeout=30)
        if code != 0:
            raise RuntimeError(f"cold start command failed ({code}): {output[-200:]}")
        samples.append(elapsed)
    return summarize(samples, scale=1000.0)


def metric_readiness(binary: Path, env: dict, root: Path, db: Path, runs: int) -> dict:
    """Spawn to first successful `StatusReq`, with the daemon torn down between runs."""
    samples = []
    pipe: str | None = None
    for _ in range(runs):
        B.shutdown(db, path=pipe)
        time.sleep(0.15)
        proc = B.spawn_daemon(binary, env)
        pipe = B.discover_endpoint(root, db)
        try:
            samples.append(B.wait_ready(db, path=pipe))
        finally:
            B.shutdown(db, path=pipe)
            try:
                proc.wait(timeout=8)
            except subprocess.TimeoutExpired:
                proc.kill()
    return summarize(samples, scale=1000.0)


def prime(side: Side, fixture: str) -> bool:
    """Queue the long tone and start it, so `Info` and the transport group answer for real.

    Without a loaded track every transport command is a refusal, and a refusal is the cheapest
    reply the daemon makes -- an unprimed run compares two error paths and calls it latency.

    The row is resolved by path through `TagGet` rather than by listing the library: on the full
    corpus a whole-library reply is megabytes, and the pipe comes back broken before any sample.
    `cover` is part of that command's schema and has to be sent, or the daemon answers
    `InvalidArg: missing required 'cover'`.
    """
    with side.client() as client:
        reply = client.call({"type": "TagGet", "path": fixture, "cover": False})
        track = reply.get("result", {}).get("track") if reply.get("ok") else None
        if not track or not track.get("id"):
            side.notes.append("prime fixture is not in the library; transport replies are refusals")
            return False
        client.call({"type": "QueueClear"})
        added = client.call(
            {"type": "QueueAddBatch", "queries": [str(track["id"])], "search": False}
        )
        if not added.get("ok"):
            return False
        played = client.call({"type": "Play"})
        # Silent, but loaded: the bench host's speakers are not part of the measurement.
        client.call({"type": "VolumeSet", "level": 0.0})
        status = client.call({"type": "StatusReq"}).get("result", {})
        state = status.get("state", "")
        if state not in ("Playing", "Paused"):
            side.notes.append(f"prime ended in state={state}; transport replies are refusals")
        return bool(played.get("ok")) and state in ("Playing", "Paused")


def metric_latency(side: Side, reps: int, calls: int, primed: bool) -> dict:
    if not primed:
        side.notes.append("latency ran unprimed: transport replies are refusals")
    out = {}
    for group, commands in GROUPS.items():
        samples = []
        accepted = 0
        refused = 0
        with side.client() as client:
            for step in range(reps * calls):
                elapsed, ok = client.timed(commands[step % len(commands)])
                samples.append(elapsed)
                accepted += int(ok)
                refused += int(not ok)
        out[group] = summarize(samples, scale=1000.0) | {"accepted": accepted, "refused": refused}
    return out


def metric_batch(side: Side, limit: int) -> dict:
    """500-track queue add and playlist load, five runs each, reported as ops/s."""
    out = {}
    with side.client() as client:
        rows = client.call({"type": "LibraryList", "limit": min(limit, 500), "offset": 0})
        tracks = rows.get("result", {}).get("tracks", []) if rows.get("ok") else []
        if not tracks:
            raise RuntimeError("the seeded library is empty; the corpus did not reach the daemon")
        ids = [str(row["id"]) for row in tracks][:500]

        samples = []
        for _ in range(5):
            client.call({"type": "QueueClear"})
            start = time.perf_counter()
            reply = client.call({"type": "QueueAddBatch", "queries": ids, "search": False})
            samples.append(time.perf_counter() - start)
            if not reply.get("ok"):
                raise RuntimeError(f"batch add refused: {reply.get('error')}")
        out["queue_add_batch_size"] = len(ids)
        out["queue_add_500_ms_median"] = statistics.median(samples) * 1000.0
        out["queue_add_500_ops_per_s"] = 5.0 / sum(samples)

        m3u = side.root / "seed.m3u"
        m3u.write_text(
            "#EXTM3U\n" + "".join(row["path"].replace("\\", "/") + "\n" for row in tracks[:500]),
            encoding="utf-8",
        )
        client.call({"type": "PlaylistDelete", "pid": 9999})
        imported = client.call({"type": "PlaylistImport", "path": B.generic(m3u), "name": "bench500"})
        if not imported.get("ok"):
            raise RuntimeError(f"playlist import refused: {imported.get('error')}")
        listed = client.call({"type": "PlaylistList"}).get("result", {}).get("playlists", [])
        named = [playlist for playlist in listed if playlist.get("name") == "bench500"]
        if not named:
            raise RuntimeError("the imported playlist is not in PlaylistList")
        pid = named[0]["id"]
        samples = []
        for _ in range(5):
            start = time.perf_counter()
            reply = client.call({"type": "PlaylistLoad", "pid": pid, "play": False, "replace": True})
            samples.append(time.perf_counter() - start)
            if not reply.get("ok"):
                raise RuntimeError(f"playlist load refused: {reply.get('error')}")
        out["playlist_load_size"] = len(tracks[:500])
        out["playlist_load_500_ms_median"] = statistics.median(samples) * 1000.0
        out["playlist_load_500_ops_per_s"] = 5.0 / sum(samples)
    return out


def metric_rss(side: Side, samples: int, idle_seconds: int, marks: tuple) -> dict:
    """Idle RSS after the settle window, then RSS after 1k and 10k commands, and the peak."""
    if side.proc is None:
        raise RuntimeError("no daemon process to sample")
    pid = side.proc.pid
    before = B.process_sample(pid)
    time.sleep(idle_seconds)
    window = [B.process_sample(pid) for _ in range(max(samples - 1, 1))] + [before]
    idle = [B.process_sample(pid) for _ in range(samples)]
    out = {
        "idle_working_set": statistics.median(sample["working_set"] for sample in idle),
        "idle_private_bytes": statistics.median(sample["private_bytes"] for sample in idle),
        "idle_cpu_percent": (
            (max(s["cpu_seconds"] for s in idle) - before["cpu_seconds"]) / idle_seconds * 100.0
        ),
        "peak_working_set": max(sample["peak_working_set"] for sample in idle),
    }
    sent = 0
    marks = tuple(marks)
    for mark in marks:
        start = time.perf_counter()
        while sent < mark:
            # A fresh connection per chunk. One connection holding 10k requests is not a shape
            # any client uses, and the C++ server's instance recycling is only exercised when
            # connections actually come and go -- which is what this window has to measure.
            with side.client() as client:
                for _ in range(min(500, mark - sent)):
                    reply = client.call(
                        {"type": "StatusReq"} if sent % 2 else {"type": "QueueList", "order": "added"}
                    )
                    if not reply.get("ok") and reply.get("error"):
                        side.notes.append(f"rss window: {reply['error'].get('code')} at command {sent}")
                    sent += 1
                    if sent % 1000 == 0:
                        print(f"    [{side.name}] {sent} commands, "
                              f"{(time.perf_counter() - start):.0f}s", flush=True)
        sample = B.process_sample(pid)
        out[f"working_set_after_{mark}"] = sample["working_set"]
        out[f"commands_per_second_at_{mark}"] = mark / (time.perf_counter() - start)
        # The per-thousand wall time is the trend line: a daemon whose replies slow down as the
        # run goes on is the thing this window is here to catch, not the median alone.
        out[f"ms_per_command_at_{mark}"] = (time.perf_counter() - start) / mark * 1000.0
        out["peak_working_set"] = max(out["peak_working_set"], sample["peak_working_set"])
    return out


def metric_search(side: Side, reps: int) -> dict:
    queries = ["tone", "Track 12", "Track 1234", "zznomatch"]
    samples = []
    with side.client() as client:
        for _ in range(reps):
            for query in queries:
                elapsed, ok = client.timed({"type": "LibrarySearch", "query": query, "limit": 50})
                if not ok:
                    raise RuntimeError(f"search refused for {query!r}")
                samples.append(elapsed)
    return summarize(samples, scale=1000.0) | {"queries": len(samples)}


def restore_tag_corpus(tag_dir: Path, pristine: Path) -> None:
    """Put the clips back to the bytes the encoder produced, so each side tags a pristine file.

    Without this the second side writes into files the first side already rewrote: its size delta
    measures an already-padded file (it came out as exactly 0 B) and its write latency measures a
    re-write. The rows still point at the same paths, so no rescan is needed.
    """
    for child in tag_dir.iterdir():
        if child.is_dir():
            shutil.rmtree(child)
        else:
            child.unlink()
    for child in pristine.iterdir():
        target = tag_dir / child.name
        if child.is_dir():
            shutil.copytree(child, target)
        else:
            shutil.copy2(child, target)


def metric_tags(side: Side, ids_by_format: dict, files: dict) -> dict:
    """TagEdit and TagGet over the corpus's rows, plus the size delta the writer leaves."""
    out = {}
    for extension, ids in ids_by_format.items():
        if not ids:
            continue
        sizes = {track: files[extension][track].stat().st_size for track in ids}
        writes = []
        reads = []
        with side.client() as client:
            for position, track in enumerate(ids):
                elapsed, ok = client.timed(
                    {"type": "TagEdit", "id": track, "field": "title", "value": f"Bench Title {position}"}
                )
                if ok:
                    writes.append(elapsed)
        with side.client() as client:
            for track in ids:
                elapsed, ok = client.timed({"type": "TagGet", "id": track, "cover": False})
                if ok:
                    reads.append(elapsed)
        delta = [files[extension][track].stat().st_size - sizes[track] for track in ids]
        out[extension] = {
            "files": len(ids),
            "writes_accepted": len(writes),
            "write_ms": summarize(writes, scale=1000.0) if writes else None,
            "read_ms": summarize(reads, scale=1000.0) if reads else None,
            "bytes_delta_median": statistics.median(delta) if delta else 0,
            "bytes_delta_total": sum(delta),
        }
    return out


def summarize(samples: list[float], scale: float = 1.0) -> dict:
    if not samples:
        return {"n": 0}
    ordered = sorted(samples)

    def percentile(part: float) -> float:
        index = min(len(ordered) - 1, max(0, int(round(part * (len(ordered) - 1)))))
        return ordered[index] * scale

    return {
        "n": len(ordered),
        "median": statistics.median(ordered) * scale,
        "p95": percentile(0.95),
        "p99": percentile(0.99),
        "min": ordered[0] * scale,
        "max": ordered[-1] * scale,
    }


# --- report ---------------------------------------------------------------------------------


def ratio(left, right):
    if not left:
        return None
    if right is None:
        return None
    return right / left


def dig(tree: dict, path: str):
    node = tree
    for part in path.split("."):
        if not isinstance(node, dict) or part not in node:
            return None
        node = node[part]
    return node


def fmt(value, digits: int = 2) -> str:
    return "-" if value is None else f"{value:.{digits}f}"


def build_report(results: dict, host: dict, limits: dict) -> str:
    cpp = results["cpp"]
    rs = results["rs"]
    lines = [
        "# Phase D: release-vs-release benchmark",
        "",
        f"Host: {host['system']} {host['release']} ({host['machine']}), {host['cpus']} logical CPUs, "
        f"{host['memory_gb']} GiB, Python {host['python']}. Run {host['stamp']}.",
        "",
        f"- C++: `{host['cpp']}`",
        f"- Rust: `{host['rs']}`",
        f"- Corpus: {host['tracks']} seeded tones"
        + (f", {host['tag_files']} clips per container" if host.get("tag_files") else ", no tag corpus"),
        "",
        "Both sides read the same `library.db` bytes, measured by one scripted Python client over",
        "the wire's own framing. Every ratio is Rust/C++ on the raw value: for a duration or a byte",
        "count above 1.00 means the Rust side is worse, and for a throughput row (`ops_per_s`,",
        "`commands_per_second`) above 1.00 means it is better.",
        "",
    ]
    if host.get("quick"):
        lines += [
            "> **`--quick` run.** Every count is the smoke set, not §15.5's. The thresholds below",
            "> are computed for shape only; nothing here is a pass or a failure.",
            "",
        ]

    def row(label: str, left, right, digits: int = 2, unit: str = "ms") -> str:
        value = ratio(left, right)
        return f"| {label} | {fmt(left)} {unit if left is not None else ''} | {fmt(right)} {unit if right is not None else ''} | {fmt(value, digits)}x |"

    # A `--metrics` subset leaves whole sections unmeasured; the report says so rather than
    # crashing on a key that was never written.
    cs, zs = cpp.get("size") or {}, rs.get("size") or {}

    def size_cell(left: dict, field: str, unit: str = " B") -> str:
        value = left.get(field)
        if value is None:
            return "not measured"
        return f"{value:,}{unit}" if isinstance(value, int) else str(value)

    lines += ["## Artifact size", "", "| | C++ | Rust |", "|---|---|---|",
              f"| executable | {size_cell(cs, 'exe_bytes')} | {size_cell(zs, 'exe_bytes')} |",
              f"| imported libraries resolved | {size_cell(cs, 'dll_bytes_resolved')} "
              f"| {size_cell(zs, 'dll_bytes_resolved')} |",
              f"| total | {size_cell(cs, 'total_bytes')} | {size_cell(zs, 'total_bytes')} |",
              f"| closure | {', '.join(cs.get('import_closure', [])) or '-'} "
              f"| {', '.join(zs.get('import_closure', [])) or '-'} |",
              ""]

    cold_l = dig(cpp, "cold.median")
    cold_r = dig(rs, "cold.median")
    ready_l = dig(cpp, "ready.median")
    ready_r = dig(rs, "ready.median")
    lines += [
        "## Startup",
        "",
        "A daemon's readiness is a tail, not a point: the gate is on the median, but the number",
        "that decides whether a client waits is the worst of the 30. Both columns are printed so",
        "a lower median bought with a heavier tail is visible as such.",
        "",
        "| Case | C++ median | C++ p95 / max | Rust median | Rust p95 / max | ratio | gate |",
        "|---|---|---|---|---|---|---|",
    ]
    for label, key, left, right, gate in (
        (f"CLI cold start ({dig(cpp, 'cold.n') or 0} runs)", "cold", cold_l, cold_r, "cli_cold_start"),
        (f"Daemon readiness ({dig(cpp, 'ready.n') or 0} runs)", "ready", ready_l, ready_r, "daemon_readiness"),
    ):
        value = ratio(left, right)
        mark = "-" if value is None else ("pass" if value <= THRESHOLDS[gate] else "OVER")
        lines.append(
            f"| {label} | {fmt(left)} ms "
            f"| {fmt(dig(cpp, key + '.p95'))} / {fmt(dig(cpp, key + '.max'))} "
            f"| {fmt(right)} ms "
            f"| {fmt(dig(rs, key + '.p95'))} / {fmt(dig(rs, key + '.max'))} "
            f"| {fmt(value)}x | {mark} |"
        )
    lines.append("")

    lines += [
        "## Per-group command latency (warm cache, one connection)",
        "",
        "| Group | C++ median | C++ p95 | Rust median | Rust p95 | ratio median | ratio p95 | gate |",
        "|---|---|---|---|---|---|---|---|",
    ]
    for group in GROUPS:
        left = dig(cpp, f"latency.{group}")
        right = dig(rs, f"latency.{group}")
        if not left or not right:
            continue
        value = ratio(left.get("median"), right.get("median"))
        p95 = ratio(left.get("p95"), right.get("p95"))
        mark = "-" if p95 is None else ("pass" if p95 <= THRESHOLDS["command_p95"] else "OVER")
        lines.append(
            f"| {group} | {fmt(left.get('median'))} | {fmt(left.get('p95'))} | {fmt(right.get('median'))} "
            f"| {fmt(right.get('p95'))} | {fmt(value)}x | {fmt(p95)}x | {mark} |"
        )
    lines += [
        "",
        "Spread, not just the median: the Rust column's p99 and the worst single call are the",
        "numbers that show a lock or an allocation the C++ side does not have.",
        "",
        "| Group | C++ p99 / max | Rust p99 / max | C++ accepted / refused | Rust accepted / refused |",
        "|---|---|---|---|---|",
    ]
    for group in GROUPS:
        left = dig(cpp, f"latency.{group}") or {}
        right = dig(rs, f"latency.{group}") or {}
        lines.append(
            f"| {group} | {fmt(left.get('p99'))} / {fmt(left.get('max'))} "
            f"| {fmt(right.get('p99'))} / {fmt(right.get('max'))} "
            f"| {left.get('accepted', '-')} / {left.get('refused', '-')} "
            f"| {right.get('accepted', '-')} / {right.get('refused', '-')} |"
        )
    lines += [
        "",
        "A refusal is a reply too, so both counts are printed: a group whose ratio is measured",
        "on work one side refused and the other accepted is not a latency comparison. The",
        "transport refusals are 250 cycles minus the first one because the group pauses every",
        "cycle and a second `Pause` on a paused track is an error the engine answers the same way",
        "for both daemons -- the identical count is what the same engine behind both implies.",
        "",
    ]

    lines += ["## Batch throughput", "", "| Case | C++ | Rust | ratio |", "|---|---|---|---|"]
    for key in ("queue_add_500_ops_per_s", "playlist_load_500_ops_per_s"):
        lines.append(row(key, cpp["batch"].get(key), rs["batch"].get(key), 2, "ops/s"))
    for key in ("queue_add_500_ms_median", "playlist_load_500_ms_median"):
        lines.append(row(key, cpp["batch"].get(key), rs["batch"].get(key), 1, "ms"))
    lines.append("")

    lines += ["## Resident set and idle CPU", "", "| Case | C++ | Rust | ratio | gate |", "|---|---|---|---|---|"]
    for key in (
        "idle_working_set",
        "idle_private_bytes",
        "peak_working_set",
        "working_set_after_1000",
        "working_set_after_10000",
    ):
        left = cpp["rss"].get(key)
        right = rs["rss"].get(key)
        value = ratio(left, right)
        mark = "-" if value is None else ("pass" if value <= THRESHOLDS["daemon_rss"] else "OVER")
        if left is None or right is None:
            lines.append(f"| {key} | - | - | - | - |")
            continue
        lines.append(f"| {key} | {left // 1024:,} KiB | {right // 1024:,} KiB | {fmt(value)}x | {mark} |")
    for key in ("idle_cpu_percent", "commands_per_second_at_1000", "commands_per_second_at_10000"):
        lines.append(row(key, cpp["rss"].get(key), rs["rss"].get(key), 2, ""))
    lines.append("")

    search_l = dig(cpp, "search.median")
    search_r = dig(rs, "search.median")
    lines += [
        "## Search latency (fixed query set, warm)",
        "",
        "| Case | C++ median | Rust median | ratio | C++ p95 | Rust p95 |",
        "|---|---|---|---|---|---|",
        f"| {cpp['search'].get('queries', 0)} queries | {fmt(search_l)} | {fmt(search_r)} "
        f"| {fmt(ratio(search_l, search_r))}x | {fmt(dig(cpp, 'search.p95'))} | {fmt(dig(rs, 'search.p95'))} |",
        "",
    ]

    lines += ["## Tag write/read latency", ""]
    extensions = sorted(set(cpp["tags"]) | set(rs["tags"]))
    if extensions:
        lines += [
            "| Container | files | C++ write median | Rust write median | ratio | Rust read median | bytes delta (C++ / Rust) |",
            "|---|---|---|---|---|---|---|",
        ]
        for extension in extensions:
            left = cpp["tags"].get(extension, {})
            right = rs["tags"].get(extension, {})
            lm = (left.get("write_ms") or {}).get("median")
            rm = (right.get("write_ms") or {}).get("median")
            rr = (right.get("read_ms") or {}).get("median")
            lines.append(
                f"| .{extension} | {right.get('files', left.get('files', 0))} | {fmt(lm)} | {fmt(rm)} "
                f"| {fmt(ratio(lm, rm))}x | {fmt(rr)} | {left.get('bytes_delta_median', '-')} B "
                f"/ {right.get('bytes_delta_median', '-')} B |"
            )
    else:
        lines.append(
            host.get("tag_note")
            or (
                "Not measured: `ffmpeg` was not found, so the mp3/flac/ogg/m4a corpus could not "
                "be built. The seeded WAV rows are covered by `parity-tagw.sh` instead."
            )
        )
    lines.append("")

    lines += ["## §15.5 thresholds (eligibility inputs, not adoption gates)", ""]
    for name, limit in THRESHOLDS.items():
        value = limits.get(name)
        mark = "not run" if value is None else ("pass" if value <= limit else "OVER")
        lines.append(f"- `{name}` <= {limit:.2f}x: measured {fmt(value, 2)}x -- {mark}")
    lines += [
        "",
        "## What this does not settle",
        "",
        "- The audio path: both binaries drive the same C++ engine behind the bridge, so the",
        "  transport group measures that engine, not a Rust implementation of one.",
        "- Leaks. RSS is sampled at idle, 1k and 10k commands, which is §15.5's ask; the churn",
        "  case is `scripts/soak_daemon.py`.",
        "- `library scan`, `analyze` and `add`: the Rust daemon defers them to the media phase,",
        "  so the tag corpus is seeded by the C++ daemon and both sides tag the same rows.",
        "- Artifact size is reported, not gated, in v1.",
        "",
    ]
    for label, side in (("C++", cpp), ("Rust", rs)):
        for note in side.get("notes", []):
            lines.append(f"- {label}: {note}")
    lines.append("")
    return "\n".join(lines)


# --- driver ---------------------------------------------------------------------------------


def collect(
    side: Side, limits: dict, wanted: set, ids_by_format: dict, files: dict, fixture: str
) -> dict:
    """One side's pass. Every progress line states a metric that is actually measured:
    a banner for a skipped metric is how a run starts reporting numbers it never took."""
    out = {"root": B.generic(side.root), "notes": list(side.notes)}
    # Per side: one side's missing metric must not switch it off for the other.
    wanted = set(wanted)

    def step(label: str, key: str, call):
        if key not in wanted:
            return {}
        print(f"  [{side.name}] {label}", flush=True)
        return call()

    side.ensure()
    # A metric can be requested and still be impossible for this side, which is a note in the
    # report rather than a banner claiming a measurement.
    if "rss" in wanted and side.proc is None:
        side.notes.append("rss: no daemon process to sample")
        wanted.discard("rss")
    if "tags" in wanted and not ids_by_format:
        side.notes.append("tags: no tagged corpus (ffmpeg missing?)")
        wanted.discard("tags")

    out["size"] = step("size", "size", lambda: metric_size(side))
    out["cold"] = step(
        f"cold start x{limits['cold_runs']}",
        "cold",
        lambda: metric_cold_start(side, limits["cold_runs"]),
    )
    out["ready"] = step(
        f"readiness x{limits['ready_runs']}",
        "readiness",
        lambda: metric_readiness(side.binary, side.env, side.root, side.db, limits["ready_runs"]),
    )
    side.ensure()
    primed = step(
        "prime (queue + play, so transport commands are not measured cold)",
        "latency",
        lambda: prime(side, fixture),
    )
    out["latency"] = step(
        f"latency {limits['latency_reps']}x{limits['latency_calls']}",
        "latency",
        lambda: metric_latency(side, limits["latency_reps"], limits["latency_calls"], primed),
    )
    side.ensure()
    out["batch"] = step(
        f"batch ({limits['tracks']} tracks)",
        "batch",
        lambda: metric_batch(side, limits["tracks"]),
    )
    side.ensure()
    out["search"] = step(
        f"search x{limits['search_reps']}",
        "search",
        lambda: metric_search(side, limits["search_reps"]),
    )
    out["rss"] = step(
        f"rss + idle cpu ({limits['idle_seconds']}s window, "
        f"{limits['rss_marks'][0]}/{limits['rss_marks'][1]} commands)",
        "rss",
        lambda: metric_rss(side, limits["rss_samples"], limits["idle_seconds"], limits["rss_marks"]),
    )
    out["tags"] = step(
        f"tags ({', '.join(sorted(ids_by_format))})",
        "tags",
        lambda: metric_tags(side, ids_by_format, files),
    )
    return out


def tag_rows(side: Side, formats: dict, tag_dir: Path) -> tuple[dict, dict]:
    """The seeded rows for each container, and the files they point at.

    Resolved one path at a time through `TagGet`, not by listing the library: on the full corpus
    a `LibraryList` of every row is a reply in the megabytes, and the connection comes back
    broken (`ERROR_PIPE_NOT_CONNECTED`) before the metric starts. The harness knows the paths it
    wrote, so it can ask for exactly those.
    """
    ids = {}
    files = {}
    with side.client() as client:
        for extension, count in formats.items():
            found = []
            for index in range(count):
                path = B.generic(tag_dir / extension / f"clip-{index:04d}.{extension}")
                reply = client.call({"type": "TagGet", "path": path, "cover": False})
                track = reply.get("result", {}).get("track") if reply.get("ok") else None
                if track and track.get("id"):
                    found.append((int(track["id"]), Path(path)))
            if found:
                ids[extension] = [track for track, _path in found]
                files[extension] = {track: path for track, path in found}
            else:
                side.notes.append(f"tags: no rows resolved for .{extension}")
    return ids, files


def main() -> int:
    parser = argparse.ArgumentParser(description="Phase D release-vs-release benchmark")
    parser.add_argument("--cpp", default="build/release-clang-ninja-x64/kanariv.exe")
    parser.add_argument("--rs", default="rust/target/release/kanariv-rs.exe")
    parser.add_argument("--quick", action="store_true", help="smoke counts, about a minute")
    parser.add_argument(
        "--metrics",
        default="size,cold,readiness,latency,batch,rss,search,tags",
        help="comma list from: size,cold,readiness,latency,batch,rss,search,tags",
    )
    parser.add_argument("--ffmpeg", default=None, help="encoder for the tag corpus")
    parser.add_argument(
        "--core",
        default="simulated",
        choices=("simulated", "live", "off"),
        help="KANARIV_RUST_CORE for the Rust daemon; `off` measures the unattached replies",
    )
    parser.add_argument("--out", default=None)
    parser.add_argument("--report", default=".dev/reports/rust-bench.md")
    parser.add_argument(
        "--render",
        default=None,
        help="a results-*.json to re-render the report from, measuring nothing",
    )
    parser.add_argument("--root", default=None, help="scratch dir (default: a temp dir)")
    parser.add_argument("--keep", action="store_true", help="leave the corpus and roots behind")
    args = parser.parse_args()

    # The report is a rendering of the JSON, so a wording fix must not cost a 30-minute rerun.
    if args.render is not None:
        saved = json.loads(Path(args.render).read_text(encoding="utf-8"))
        report = (REPO / args.report).resolve()
        report.parent.mkdir(parents=True, exist_ok=True)
        report.write_text(build_report(saved["results"], saved["host"], saved["thresholds"]), encoding="utf-8")
        print(f"report: {report}", flush=True)
        return 0

    limits = QUICK if args.quick else FULL
    wanted = {name.strip() for name in args.metrics.split(",") if name.strip()}
    cpp_bin = (REPO / args.cpp).resolve() if not Path(args.cpp).is_absolute() else Path(args.cpp)
    rs_bin = (REPO / args.rs).resolve() if not Path(args.rs).is_absolute() else Path(args.rs)
    for binary in (cpp_bin, rs_bin):
        if not binary.exists():
            print(f"missing binary: {binary}", file=sys.stderr)
            return 2
    if not B.IS_WINDOWS:
        print("Windows-only in this cut: the daemon endpoints, RSS sampler and FFmpeg paths",
              file=sys.stderr)
        return 2

    root = Path(args.root or (Path(os.environ.get("TEMP", "/tmp")) / f"kv-bench-{os.getpid()}"))
    root.mkdir(parents=True, exist_ok=True)
    music = root / "music"
    print(f"corpus: {limits['tracks']} tones -> {B.generic(music)}", flush=True)
    make_music(music, limits["tracks"])

    tag_dir = root / "tags"
    ffmpeg = args.ffmpeg or ffmpeg_binary(cpp_bin.parent)
    formats = make_tag_corpus(music, tag_dir, limits["tag_files"], ffmpeg) if "tags" in wanted else {}
    if "tags" in wanted and not formats:
        print("tag corpus skipped: no ffmpeg found", file=sys.stderr)
    # Snapshot before any daemon touches a byte: each side has to tag the encoder's own files,
    # not the other side's output.
    pristine = root / "tags-pristine"
    if formats:
        shutil.rmtree(pristine, ignore_errors=True)
        shutil.copytree(tag_dir, pristine)

    make_prime_tone(music)
    seed = Side("seed", cpp_bin, root / "seed", core="off")
    try:
        seed.start()
        scan(seed, music)
        if formats:
            scan(seed, tag_dir)
    finally:
        seed.stop()

    results = {}
    for name, binary in (("cpp", cpp_bin), ("rs", rs_bin)):
        side = Side(name, binary, root / name, core="off" if name == "cpp" else args.core)
        copy_state(seed.data, side.data)
        print(f"[{name}] starting {binary.name}", flush=True)
        try:
            side.start()
            if formats:
                restore_tag_corpus(tag_dir, pristine)
            ids, files = tag_rows(side, formats, tag_dir) if formats else ({}, {})
            results[name] = collect(
                side, limits, wanted, ids, files, B.generic(music / PRIME_FILE)
            )
        finally:
            side.stop()

    measured = {
        "cli_cold_start": ratio(dig(results["cpp"], "cold.median"), dig(results["rs"], "cold.median")),
        "daemon_readiness": ratio(
            dig(results["cpp"], "ready.median"), dig(results["rs"], "ready.median")
        ),
        "command_p95": ratio(
            _worst(results["cpp"].get("latency", {}), "p95"),
            _worst(results["rs"].get("latency", {}), "p95"),
        ),
        "daemon_rss": ratio(
            results["cpp"].get("rss", {}).get("idle_working_set"),
            results["rs"].get("rss", {}).get("idle_working_set"),
        ),
    }
    host = {
        "system": platform.system(),
        "release": platform.release(),
        "machine": platform.machine(),
        "cpus": os.cpu_count(),
        "memory_gb": round(_total_memory() / 1024**3, 1),
        "python": platform.python_version(),
        "stamp": time.strftime("%Y-%m-%d %H:%M:%S"),
        "cpp": _version(cpp_bin),
        "rs": _version(rs_bin),
        "tracks": limits["tracks"],
        "tag_files": limits["tag_files"] if formats else 0,
        "tag_note": (
            "Not requested (`--metrics` without `tags`)."
            if "tags" not in wanted
            else ("Not measured: no `ffmpeg` found." if not formats else None)
        ),
        "quick": args.quick,
    }
    stamp = time.strftime("%Y%m%d-%H%M%S")
    out_path = Path(args.out) if args.out else REPO / "build" / "bench" / f"results-{stamp}.json"
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(
        json.dumps({"host": host, "counts": limits, "thresholds": measured, "results": results}, indent=2),
        encoding="utf-8",
    )
    report = REPO / args.report if not Path(args.report).is_absolute() else Path(args.report)
    report.parent.mkdir(parents=True, exist_ok=True)
    report.write_text(build_report(results, host, measured), encoding="utf-8")
    print(f"json:   {out_path}")
    print(f"report: {report}")
    for name, value in measured.items():
        limit = THRESHOLDS[name]
        mark = "n/a" if value is None else ("pass" if value <= limit else "OVER")
        print(f"{name}: {fmt(value)}x vs <= {limit:.2f}x [{mark}]")

    if args.keep:
        print(f"root kept: {root}")
    else:
        shutil.rmtree(root, ignore_errors=True)
    return 0


def _worst(latency: dict, field: str):
    values = [
        group[field] for group in latency.values() if isinstance(group, dict) and field in group
    ]
    return max(values) if values else None


def _version(binary: Path) -> str:
    try:
        done = subprocess.run([str(binary), "--version"], capture_output=True, text=True, timeout=20)
        return (done.stdout or done.stderr).strip().splitlines()[0]
    except Exception:  # noqa: BLE001 - a version string is decoration on the report
        return "unknown"


def _total_memory() -> int:
    if B.IS_WINDOWS:
        class MemoryStatusEx(ctypes.Structure):
            _fields_ = [
                ("dwLength", ctypes.c_ulong),
                ("dwMemoryLoad", ctypes.c_ulong),
                ("ullTotalPhys", ctypes.c_ulonglong),
                ("ullAvailPhys", ctypes.c_ulonglong),
                ("ullTotalPageFile", ctypes.c_ulonglong),
                ("ullAvailPageFile", ctypes.c_ulonglong),
                ("ullTotalVirtual", ctypes.c_ulonglong),
                ("ullAvailVirtual", ctypes.c_ulonglong),
                ("ullAvailExtendedVirtual", ctypes.c_ulonglong),
            ]

        status = MemoryStatusEx()
        status.dwLength = ctypes.sizeof(status)
        if not ctypes.windll.kernel32.GlobalMemoryStatusEx(ctypes.byref(status)):
            return 0
        return int(status.ullTotalPhys)
    return os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES")


if __name__ == "__main__":
    raise SystemExit(main())
