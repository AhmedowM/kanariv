#!/usr/bin/env python3
"""Shared plumbing for the Phase D harness (§15.5): corpus, wire client, process probes.

Nothing here decides what is measured; `run_bench.py` does. Kept separate because the
three pieces are the parts that can silently make a Release-vs-Release comparison wrong:
the endpoint derivation (a client that cannot reach the daemon measures a connect failure),
the corpus (both sides must read the *same* database, and the plan forbids seeding one side
twice through a slower path), and the sampler (RSS and CPU have to come from the OS on both
Windows and Linux, not from a crate).

The wire is `[u32 BE length][JSON]` with a 16 MiB cap, a request of `{"type": ...}` and a
reply of `{"ok": true, "result": ...}` or `{"ok": false, "error": {...}}` -- the same frames
`src/ipc/protocol.cpp` and `rust/kanariv-ipc/src/frame.rs` produce, which is the whole point:
one scripted client, two daemons.
"""

from __future__ import annotations

import ctypes
import json
import math
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import time
from pathlib import Path

FNV_OFFSET = 0xCBF29CE484222325
FNV_PRIME = 0x100000001B3
MASK64 = 0xFFFFFFFFFFFFFFFF
MAX_FRAME = 16 * 1024 * 1024

IS_WINDOWS = os.name == "nt"

if IS_WINDOWS:
    GENERIC_READ = 0x80000000
    GENERIC_WRITE = 0x40000000
    OPEN_EXISTING = 3
    INVALID_HANDLE = ctypes.c_void_p(-1)

    import msvcrt

    # The descriptor `os.open` returns is not a HANDLE; this is the pipe's real one.
    _osfhandle = msvcrt.get_osfhandle
    _peek = ctypes.windll.kernel32.PeekNamedPipe
    # BOOL PeekNamedPipe(HANDLE, LPVOID, DWORD, LPDWORD, LPDWORD, LPDWORD) -- six arguments,
    # and the default int marshalling turns a HANDLE into a truncated 32-bit value.
    _peek.argtypes = [
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.c_ulong,
        ctypes.c_void_p,
        ctypes.POINTER(ctypes.c_ulong),
        ctypes.c_void_p,
    ]
    _peek.restype = ctypes.c_bool


def fnv1a64(data: bytes) -> int:
    """`config::detail::endpointIdForDb`'s hash, byte-for-byte as specified."""
    digest = FNV_OFFSET
    for byte in data:
        digest ^= byte
        digest = (digest * FNV_PRIME) & MASK64
    return digest


def generic(path: Path | str) -> str:
    """The spelling both binaries hash: forward slashes, no trailing separator."""
    text = str(path).replace("\\", "/")
    return text.rstrip("/")


def endpoint(db_path: Path) -> str:
    """`\\\\.\\pipe\\kanariv-<id>` on Windows, `<runtime>/kanariv-<id>.sock` elsewhere."""
    digest = format(fnv1a64(generic(db_path).encode()), "016x")
    if IS_WINDOWS:
        return rf"\\.\pipe\kanariv-{digest}"
    runtime = os.environ.get("XDG_RUNTIME_DIR") or f"/tmp/kanariv-{os.getuid()}"
    return os.path.join(runtime, f"kanariv-{digest}.sock")


def data_dir(root: Path) -> dict:
    """The env that puts a side's `kanariv/` directory under `root`, on both platforms.

    Windows sets only `LOCALAPPDATA`, which is exactly what the parity gates do; a daemon
    that reads `APPDATA` for something else is the same daemon the gates already agree on.
    """
    env = dict(os.environ)
    if IS_WINDOWS:
        env["LOCALAPPDATA"] = generic(root)
    else:
        env["XDG_DATA_HOME"] = str(root)
    return env


class Client:
    """One persistent connection: a scripted client must not pay a spawn per request."""

    def __init__(self, path: str, timeout: float = 10.0, retry: float = 0.02):
        self.path = path
        self.timeout = timeout
        # The C++ client's bounded wait. `0` means "one attempt": a caller that is polling for a
        # daemon to appear must not have its resolution set by this sleep, or a readiness figure
        # lands on multiples of it and says nothing about the process being measured.
        self.retry = retry
        self.handle = None
        self.deadline = time.time() + timeout

    def __enter__(self) -> "Client":
        self.open()
        return self

    def __exit__(self, *_exc: object) -> None:
        self.close()

    def open(self) -> None:
        deadline = time.time() + self.timeout
        while True:
            try:
                if IS_WINDOWS:
                    self.handle = os.open(self.path, os.O_RDWR)
                else:
                    self.handle = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
                    self.handle.settimeout(self.timeout)
                    self.handle.connect(self.path)
                return
            except OSError:
                if self.retry <= 0.0 or time.time() >= deadline:
                    raise
                time.sleep(self.retry)

    def close(self) -> None:
        if self.handle is None:
            return
        if IS_WINDOWS:
            os.close(self.handle)
        else:
            self.handle.close()
        self.handle = None

    def _await_bytes(self) -> None:
        """Block until the pipe holds something, or the deadline says the daemon is silent.

        `os.read` on a pipe has no timeout, so a daemon that accepts a request and never
        answers would hang the harness forever. `PeekNamedPipe` is what the C++ client polls
        for the same reason, and it works on a synchronous handle.
        """
        if not IS_WINDOWS:
            return
        available = ctypes.c_ulong(0)
        # `os.open` yields a CRT descriptor; kernel32 wants the OS handle behind it.
        native = _osfhandle(self.handle)
        while True:
            if not _peek(native, None, 0, None, ctypes.byref(available), None):
                raise ConnectionError(f"pipe unavailable: {ctypes.GetLastError()}")
            if available.value:
                return
            if time.time() >= self.deadline:
                raise TimeoutError(f"daemon silent for {self.timeout}s on {self.path}")
            time.sleep(0.001)

    def _read(self, count: int) -> bytes:
        got = bytearray()
        while len(got) < count:
            if IS_WINDOWS:
                self._await_bytes()
                chunk = os.read(self.handle, count - len(got))
            else:
                chunk = self.handle.recv(count - len(got))
            if not chunk:
                raise ConnectionError("daemon closed the pipe mid-frame")
            got += chunk
        return bytes(got)

    def _write(self, payload: bytes) -> None:
        if IS_WINDOWS:
            os.write(self.handle, payload)
        else:
            self.handle.sendall(payload)

    def call(self, command: dict) -> dict:
        self.deadline = time.time() + self.timeout
        """One `{"id": n, "cmd": {...}}` envelope, as `serializeRequest` writes it."""
        self.serial = (getattr(self, "serial", 0) + 1) & 0xFFFFFFFF
        body = json.dumps(
            {"id": self.serial, "cmd": command}, separators=(",", ":")
        ).encode()
        if len(body) > MAX_FRAME:
            raise ValueError("frame exceeds the 16 MiB cap")
        self._write(struct.pack(">I", len(body)) + body)
        (length,) = struct.unpack(">I", self._read(4))
        if length > MAX_FRAME:
            raise ValueError("reply frame exceeds the 16 MiB cap")
        return json.loads(self._read(length))

    def timed(self, command: dict) -> tuple[float, bool]:
        """Seconds for one round trip, plus whether the daemon answered `ok`."""
        start = time.perf_counter()
        reply = self.call(command)
        elapsed = time.perf_counter() - start
        return elapsed, bool(reply.get("ok"))


def run(binary: Path, args: list[str], env: dict, timeout: float = 60.0) -> tuple[float, int, str]:
    """Spawn -> completion, timed. Returns (seconds, exit code, combined output)."""
    start = time.perf_counter()
    try:
        done = subprocess.run(
            [str(binary), *args],
            env=env,
            capture_output=True,
            text=True,
            timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        return time.perf_counter() - start, 124, "timeout"
    return time.perf_counter() - start, done.returncode, (done.stdout or "") + (done.stderr or "")


def spawn_daemon(binary: Path, env: dict) -> subprocess.Popen:
    """`--daemon --foreground`, the way `shell.cpp` and `daemon.rs` host it themselves."""
    return subprocess.Popen(
        [str(binary), "--daemon", "--foreground"],
        env=env,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def discover_endpoint(root: Path, db_path: Path, timeout: float = 10.0) -> str:
    """The pipe the daemon says it listens on, from its own `kanariv.log` line.

    `endpoint()` reproduces `endpointIdForDb` over the generic (forward-slash) path, which is
    what a `config.json` with a generic `dbPath` yields. A daemon with no config file builds its
    default path with native separators and hashes *that*, so the derived name misses. Both
    binaries log `daemon started ... socket=...` -- the same line `parity-daemon.sh` compares --
    so the log is the authority and the derivation is the fallback.
    """
    log = root / "kanariv" / "kanariv.log"
    deadline = time.time() + timeout
    while time.time() < deadline:
        if log.exists():
            found = re.findall(r"socket=(\S+)", log.read_text(errors="replace"))
            if found:
                return found[-1]
        time.sleep(0.02)
    return endpoint(db_path)


def wait_ready(db_path: Path, timeout: float = 15.0, path: str | None = None) -> float:
    """Seconds until the first successful `StatusReq` round trip, or raises.

    One attempt per millisecond, and no wait inside the client: the resolution of this number is
    the point of measuring it, and a 20 ms retry made every reading a multiple of the poll.
    """
    path = path or endpoint(db_path)
    deadline = time.time() + timeout
    start = time.perf_counter()
    last = None
    while time.time() < deadline:
        try:
            with Client(path, timeout=2.0, retry=0.0) as client:
                reply = client.call({"type": "StatusReq"})
                if reply.get("ok"):
                    return time.perf_counter() - start
                last = reply
        except OSError as err:
            last = err
        time.sleep(0.001)
    raise RuntimeError(f"daemon never became ready at {path}: {last}")


def shutdown(db_path: Path, timeout: float = 8.0, path: str | None = None) -> None:
    """Ask, then stop waiting; a daemon that ignores `Shutdown` is a bench bug, not a hang."""
    try:
        with Client(path or endpoint(db_path), timeout=1.0) as client:
            client.call({"type": "Shutdown"})
    except OSError:
        return
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with Client(path or endpoint(db_path), timeout=0.2) as client:
                client.call({"type": "StatusReq"})
        except OSError:
            return
        time.sleep(0.05)


# --- process probes -------------------------------------------------------------------------


def process_sample(pid: int) -> dict:
    """Working set and private bytes (Windows) or VmRSS (Linux), plus CPU seconds."""
    if IS_WINDOWS:
        return _sample_windows(pid)
    return _sample_linux(pid)


def _sample_windows(pid: int) -> dict:
    class Counters(ctypes.Structure):
        _fields_ = [
            ("cb", ctypes.c_ulong),
            ("PageFaultCount", ctypes.c_ulong),
            ("PeakWorkingSetSize", ctypes.c_size_t),
            ("WorkingSetSize", ctypes.c_size_t),
            ("QuotaPeakPagedPoolUsage", ctypes.c_size_t),
            ("QuotaPagedPoolUsage", ctypes.c_size_t),
            ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t),
            ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
            ("PagefileUsage", ctypes.c_size_t),
            ("PeakPagefileUsage", ctypes.c_size_t),
            ("PrivateUsage", ctypes.c_size_t),
        ]

    class Times(ctypes.Structure):
        _fields_ = [
            ("dwLowDateTime", ctypes.c_ulong),
            ("dwHighDateTime", ctypes.c_ulong),
        ]

    kernel32 = ctypes.windll.kernel32
    psapi = ctypes.windll.psapi
    handle = kernel32.OpenProcess(0x1000 | 0x0400, False, pid)  # QUERY_INFO | QUERY_LIMITED
    if not handle:
        raise RuntimeError(f"OpenProcess failed for pid {pid}")
    try:
        counters = Counters()
        counters.cb = ctypes.sizeof(counters)
        if not psapi.GetProcessMemoryInfo(handle, ctypes.byref(counters), counters.cb):
            raise RuntimeError(f"GetProcessMemoryInfo failed for pid {pid}")
        creation = Times()
        exit_time = Times()
        kernel = Times()
        user = Times()
        cpu = 0.0
        if kernel32.GetProcessTimes(
            handle,
            ctypes.byref(creation),
            ctypes.byref(exit_time),
            ctypes.byref(kernel),
            ctypes.byref(user),
        ):
            def to_seconds(value: Times) -> float:
                raw = value.dwLowDateTime | (value.dwHighDateTime << 32)
                return raw / 1e7

            cpu = to_seconds(kernel) + to_seconds(user)
        return {
            "working_set": int(counters.WorkingSetSize),
            "private_bytes": int(counters.PrivateUsage),
            "peak_working_set": int(counters.PeakWorkingSetSize),
            "cpu_seconds": cpu,
        }
    finally:
        kernel32.CloseHandle(handle)


def _sample_linux(pid: int) -> dict:
    status = Path(f"/proc/{pid}/status").read_text()
    rss = 0
    for line in status.splitlines():
        if line.startswith("VmRSS:"):
            rss = int(line.split()[1]) * 1024
    stat = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
    # Fields after the comm: utime is index 11, stime index 12 of that tail, in clock ticks.
    ticks = (int(stat[11]) + int(stat[12])) / os.sysconf("SC_CLK_TCK")
    return {
        "working_set": rss,
        "private_bytes": rss,
        "peak_working_set": rss,
        "cpu_seconds": ticks,
    }


# --- corpus ---------------------------------------------------------------------------------


def write_wav(path: Path, hz: int, seconds: float, rate: int = 8000) -> None:
    """A deterministic sine WAV, distinct per `hz`, one channel, 16-bit."""
    frames = int(rate * seconds)
    body = bytearray()
    for index in range(frames):
        value = int(12000 * _sin(2.0 * 3.141592653589793 * hz * index / rate))
        body += struct.pack("<h", value)
    header = bytearray(44)
    header[0:4] = b"RIFF"
    struct.pack_into("<I", header, 4, 36 + len(body))
    header[8:12] = b"WAVE"
    header[12:16] = b"fmt "
    struct.pack_into("<IHHIIHH", header, 16, 16, 1, 1, rate, rate * 2, 2, 16)
    header[36:40] = b"data"
    struct.pack_into("<I", header, 40, len(body))
    path.write_bytes(bytes(header) + bytes(body))


def _sin(x: float) -> float:
    """Range-reduced sine: the corpus is built from angles in the thousands, where a
    truncation around zero does not converge."""
    two_pi = 2.0 * math.pi
    return math.sin(x - two_pi * round(x / two_pi))


def encode_with_ffmpeg(ffmpeg: str, source: Path, target: Path, codec_args: list[str]) -> bool:
    """Transcode one fixture into the container the tag metric needs."""
    done = subprocess.run(
        [ffmpeg, "-y", "-loglevel", "error", "-i", str(source), *codec_args, str(target)],
        capture_output=True,
        text=True,
    )
    return done.returncode == 0 and target.exists()


def which(tool: str) -> str | None:
    return shutil.which(tool)
