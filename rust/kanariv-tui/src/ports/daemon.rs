//! Daemon IPC client, detached auto-spawn, and `StatusWait` streaming.

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command as ProcessCommand, Stdio};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use base64::Engine as _;
use image::imageops::FilterType;
use kanariv_ipc::command::Command;
use kanariv_ipc::frame::encode;
use kanariv_ipc::reply::{parse_frame_with_cover, parse_reply, Payload, Reply};
use kanariv_ipc::transport::Connection;
use kanariv_ipc::{encode_request, encode_request_binary, encode_request_subscribe};

use crate::app::{Action, CoverPayload, Effect};
use crate::config::RuntimeTarget;

const DEFAULT_TIMEOUT: Duration = Duration::from_millis(2500);
const STATUS_WAIT_MS: i32 = 15_000;
const STATUS_WAIT_TIMEOUT: Duration = Duration::from_secs(16);

/// Sends one IPC command to the daemon and returns the parsed reply payload.
///
/// # Errors
/// Returns a human-readable error if connection, framing, or daemon execution fails.
pub fn send_command(
    socket_path: &str,
    command: &Command,
    timeout: Duration,
) -> Result<Payload, String> {
    let started = Instant::now();
    let mut conn = Connection::connect_timeout(socket_path, timeout)
        .map_err(|err| format!("daemon not reachable ({err})"))?;
    let request = encode_request(1, command).map_err(|err| err.message)?;
    let bytes = serde_json::to_vec(&request).map_err(|err| err.to_string())?;
    let framed = encode(&bytes).map_err(|err| err.message)?;
    let remaining = timeout
        .saturating_sub(started.elapsed())
        .max(Duration::from_millis(250));
    let raw_reply = conn
        .transact_until(&framed, remaining)
        .map_err(|err| format!("ipc transfer failed: {err}"))?;
    parse_reply(&raw_reply).map_err(|err| err.message)
}

fn send_persistent(
    conn: &mut Option<Connection>,
    socket_path: &str,
    command: &Command,
    timeout: Duration,
) -> Result<Payload, String> {
    let request = encode_request(1, command).map_err(|err| err.message)?;
    let bytes = serde_json::to_vec(&request).map_err(|err| err.to_string())?;
    let framed = encode(&bytes).map_err(|err| err.message)?;

    if let Some(existing) = conn.as_mut() {
        if let Ok(raw_reply) = existing.transact_until(&framed, timeout) {
            return parse_reply(&raw_reply).map_err(|err| err.message);
        }
        *conn = None;
    }

    let started = Instant::now();
    let mut fresh = Connection::connect_timeout(socket_path, timeout)
        .map_err(|err| format!("daemon not reachable ({err})"))?;
    let remaining = timeout
        .saturating_sub(started.elapsed())
        .max(Duration::from_millis(250));
    let raw_reply = fresh
        .transact_until(&framed, remaining)
        .map_err(|err| format!("ipc transfer failed: {err}"))?;
    let payload = parse_reply(&raw_reply).map_err(|err| err.message)?;
    *conn = Some(fresh);
    Ok(payload)
}

/// Attaches to a running daemon or spawns a detached one and waits for readiness.
///
/// # Errors
/// Returns an error if the daemon binary cannot be located, spawned, or fails to
/// respond to `StatusReq` within the startup budget.
pub fn ensure_daemon(target: &RuntimeTarget) -> Result<String, String> {
    if let Ok(payload) = send_command(
        &target.socket_path,
        &Command::StatusReq,
        Duration::from_millis(400),
    ) {
        if payload.status().is_some() {
            return Ok(format!("attached ({})", target.socket_path));
        }
    }

    if let Some(parent) = target.db_path.parent() {
        let _ = fs::create_dir_all(parent);
    }

    let binary = resolve_daemon_binary(target)?;
    let mut cmd = ProcessCommand::new(&binary);
    cmd.args(["--daemon", "--foreground"]);
    if !target.config_path.as_os_str().is_empty() && target.config_path.exists() {
        cmd.arg("--config").arg(&target.config_path);
    }
    cmd.stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null());
    detach_process(&mut cmd);

    cmd.spawn()
        .map_err(|err| format!("failed to spawn daemon {}: {err}", binary.display()))?;

    for _ in 0..50 {
        if let Ok(payload) = send_command(
            &target.socket_path,
            &Command::StatusReq,
            Duration::from_millis(500),
        ) {
            if payload.status().is_some() {
                return Ok(format!("started ({})", target.socket_path));
            }
        }
        thread::sleep(Duration::from_millis(100));
    }

    Err(format!(
        "daemon spawned from {} but did not become ready at {}",
        binary.display(),
        target.socket_path
    ))
}

fn resolve_daemon_binary(target: &RuntimeTarget) -> Result<PathBuf, String> {
    if let Some(bin) = &target.daemon_bin {
        if bin.is_file() {
            return Ok(bin.clone());
        }
    }
    if let Ok(env_bin) = env::var("KANARIV_DAEMON_BIN") {
        let p = PathBuf::from(env_bin);
        if p.is_file() {
            return Ok(p);
        }
    }
    if let Ok(exe) = env::current_exe() {
        if let Some(dir) = exe.parent() {
            let names: &[&str] = if cfg!(windows) {
                &["kanarivd.exe", "kanariv.exe"]
            } else {
                &["kanarivd", "kanariv"]
            };
            for name in names {
                let sibling = dir.join(name);
                if sibling.is_file() {
                    return Ok(sibling);
                }
            }
        }
        // If current_exe is itself `kanarivd`, use it directly.
        if exe
            .file_stem()
            .and_then(|s| s.to_str())
            .is_some_and(|s| s.eq_ignore_ascii_case("kanarivd"))
        {
            return Ok(exe);
        }
    }
    let fallback = PathBuf::from(if cfg!(windows) {
        "kanarivd.exe"
    } else {
        "kanarivd"
    });
    if find_on_path(&fallback) {
        return Ok(fallback);
    }
    Err("could not locate kanariv daemon binary (set KANARIV_DAEMON_BIN)".to_string())
}

fn find_on_path(bin: &Path) -> bool {
    let Some(paths) = env::var_os("PATH") else {
        return false;
    };
    env::split_paths(&paths).any(|dir| dir.join(bin).is_file())
}

#[cfg(windows)]
fn detach_process(cmd: &mut ProcessCommand) {
    use std::os::windows::process::CommandExt;
    const DETACHED_PROCESS: u32 = 0x0000_0008;
    const CREATE_NEW_PROCESS_GROUP: u32 = 0x0000_0200;
    cmd.creation_flags(DETACHED_PROCESS | CREATE_NEW_PROCESS_GROUP);
}

#[cfg(not(windows))]
fn detach_process(_cmd: &mut ProcessCommand) {
    // Stdio::null() detaches streams; setsid is avoided to keep unsafe_code = "forbid".
}

/// Manages background `StatusWait` streaming and async IPC command execution.
pub struct DaemonBridge {
    ctrl_tx: Option<mpsc::Sender<Effect>>,
    bg_tx: Option<mpsc::Sender<Effect>>,
    cover_tx: Option<mpsc::Sender<(u64, i64)>>,
    latest_cover_req: Arc<AtomicU64>,
    stop: Arc<AtomicBool>,
    status_thread: Option<JoinHandle<()>>,
    ctrl_thread: Option<JoinHandle<()>>,
    bg_thread: Option<JoinHandle<()>>,
    cover_thread: Option<JoinHandle<()>>,
}

impl DaemonBridge {
    /// Spawns the `StatusWait` watcher, fast control worker, background data worker, and cover worker threads.
    ///
    /// # Panics
    /// Panics if the OS fails to spawn any of the background worker threads.
    #[must_use]
    #[allow(clippy::too_many_lines)]
    pub fn spawn(target: &RuntimeTarget, action_tx: mpsc::Sender<Action>) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let latest_cover_req = Arc::new(AtomicU64::new(0));
        let (ctrl_tx, ctrl_rx) = mpsc::channel::<Effect>();
        let (bg_tx, bg_rx) = mpsc::channel::<Effect>();
        let (cover_tx, cover_rx) = mpsc::channel::<(u64, i64)>();

        let status_stop = Arc::clone(&stop);
        let status_tx = action_tx.clone();
        let status_socket = target.socket_path.clone();
        let status_thread = thread::spawn(move || {
            let mut conn: Option<Connection> = None;
            while !status_stop.load(Ordering::Acquire) {
                if conn.is_none() {
                    let sub_cmd = Command::StatusWait {
                        timeout_ms: STATUS_WAIT_MS,
                    };
                    let framed = encode_request_subscribe(1, &sub_cmd)
                        .ok()
                        .and_then(|req| serde_json::to_vec(&req).ok())
                        .and_then(|bytes| encode(&bytes).ok());
                    let Some(framed) = framed else {
                        thread::sleep(Duration::from_millis(800));
                        continue;
                    };
                    match Connection::connect_timeout(&status_socket, DEFAULT_TIMEOUT).and_then(
                        |mut c| {
                            let raw = c.transact_until(&framed, STATUS_WAIT_TIMEOUT)?;
                            Ok((c, raw))
                        },
                    ) {
                        Ok((c, raw)) => {
                            if let Ok(payload) = parse_reply(&raw) {
                                if let Some(status) = payload.status().cloned() {
                                    let _ = status_tx.send(Action::StatusUpdated {
                                        status,
                                        now: Instant::now(),
                                    });
                                }
                            }
                            conn = Some(c);
                        }
                        Err(err) => {
                            if status_stop.load(Ordering::Acquire) {
                                break;
                            }
                            let _ = status_tx.send(Action::DaemonDisconnected(err.to_string()));
                            thread::sleep(Duration::from_millis(800));
                        }
                    }
                    continue;
                }
                if let Some(c) = conn.as_mut() {
                    match c.recv_bytes_until(STATUS_WAIT_TIMEOUT) {
                        Ok(raw) => {
                            if let Ok(payload) = parse_reply(&raw) {
                                if let Some(status) = payload.status().cloned() {
                                    let _ = status_tx.send(Action::StatusUpdated {
                                        status,
                                        now: Instant::now(),
                                    });
                                }
                            }
                        }
                        Err(err) => {
                            conn = None;
                            if status_stop.load(Ordering::Acquire) {
                                break;
                            }
                            let _ = status_tx.send(Action::DaemonDisconnected(err.to_string()));
                            thread::sleep(Duration::from_millis(800));
                        }
                    }
                }
            }
        });

        let spawn_effect_worker = |name: &str, rx: mpsc::Receiver<Effect>| {
            let w_stop = Arc::clone(&stop);
            let w_socket = target.socket_path.clone();
            let w_config = target.config_path.clone();
            let w_tx = action_tx.clone();
            thread::Builder::new()
                .name(name.to_string())
                .spawn(move || {
                    let mut conn: Option<Connection> = None;
                    while !w_stop.load(Ordering::Acquire) {
                        let Ok(effect) = rx.recv() else {
                            break;
                        };
                        if w_stop.load(Ordering::Acquire) {
                            break;
                        }
                        execute_effect(&mut conn, &w_socket, &w_config, effect, &w_tx);
                    }
                })
                .expect("spawn daemon effect worker")
        };

        let ctrl_thread = spawn_effect_worker("kanariv-tui-ctrl", ctrl_rx);
        let bg_thread = spawn_effect_worker("kanariv-tui-bg", bg_rx);

        let cover_stop = Arc::clone(&stop);
        let cover_latest = Arc::clone(&latest_cover_req);
        let cover_socket = target.socket_path.clone();
        let cover_action_tx = action_tx;
        let cover_thread = thread::Builder::new()
            .name("kanariv-tui-cover-fetch".to_string())
            .spawn(move || {
                let mut conn: Option<Connection> = None;
                while !cover_stop.load(Ordering::Acquire) {
                    let Ok(mut job) = cover_rx.recv() else {
                        break;
                    };
                    while let Ok(newer) = cover_rx.try_recv() {
                        job = newer;
                    }
                    if cover_stop.load(Ordering::Acquire) {
                        break;
                    }
                    let (req_id, track_id) = job;
                    if cover_latest.load(Ordering::Acquire) != req_id {
                        continue;
                    }
                    fetch_cover(
                        &mut conn,
                        &cover_socket,
                        req_id,
                        track_id,
                        &cover_latest,
                        &cover_action_tx,
                    );
                }
            })
            .expect("spawn daemon cover worker");

        Self {
            ctrl_tx: Some(ctrl_tx),
            bg_tx: Some(bg_tx),
            cover_tx: Some(cover_tx),
            latest_cover_req,
            stop,
            status_thread: Some(status_thread),
            ctrl_thread: Some(ctrl_thread),
            bg_thread: Some(bg_thread),
            cover_thread: Some(cover_thread),
        }
    }

    /// Enqueues an effect for background execution on the appropriate worker lane.
    pub fn dispatch(&self, effect: Effect) {
        match effect {
            Effect::FetchCover { req_id, track_id } => {
                self.latest_cover_req.store(req_id, Ordering::Release);
                if let Some(tx) = &self.cover_tx {
                    let _ = tx.send((req_id, track_id));
                }
            }
            Effect::FetchLibrary { .. }
            | Effect::FetchPlaylists
            | Effect::FetchPlaylistTracks { .. }
            | Effect::FetchStatsAndHistory
            | Effect::FetchSettings
            | Effect::FetchDsp
            | Effect::FetchEqPresets
            | Effect::SendEqPresetSave { .. }
            | Effect::SendEqPresetLoad(_)
            | Effect::SendEqPresetDelete(_)
            | Effect::FetchWaveform { .. }
            | Effect::SendRemoveLibraryTrack { .. }
            | Effect::SendScanLibrary { .. }
            | Effect::SendSetDevice(_)
            | Effect::SendSetConfig { .. } => {
                if let Some(tx) = &self.bg_tx {
                    let _ = tx.send(effect);
                }
            }
            _ => {
                if let Some(tx) = &self.ctrl_tx {
                    let _ = tx.send(effect);
                }
            }
        }
    }
}

impl Drop for DaemonBridge {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        // Drop senders before joining so worker threads wake from recv() immediately.
        drop(self.ctrl_tx.take());
        drop(self.bg_tx.take());
        drop(self.cover_tx.take());
        if let Some(h) = self.ctrl_thread.take() {
            let _ = h.join();
        }
        if let Some(h) = self.bg_thread.take() {
            let _ = h.join();
        }
        if let Some(h) = self.cover_thread.take() {
            let _ = h.join();
        }
        let _ = self.status_thread.take();
    }
}

fn send_persistent_binary_cover(
    conn: &mut Option<Connection>,
    socket_path: &str,
    cmd: &Command,
    timeout: Duration,
) -> Result<(Payload, Option<Vec<u8>>), String> {
    let req = encode_request_binary(1, cmd).map_err(|err| err.message)?;
    let bytes = serde_json::to_vec(&req).map_err(|err| err.to_string())?;
    let framed = encode(&bytes).map_err(|err| err.message)?;

    if let Some(c) = conn.as_mut() {
        if let Ok(frame) = c.transact_frame_until(&framed, timeout) {
            return parse_frame_with_cover(frame).map_err(|err| err.message);
        }
        *conn = None;
    }

    let mut fresh = Connection::connect_timeout(socket_path, timeout)
        .map_err(|err| format!("daemon not reachable ({err})"))?;
    let frame = fresh
        .transact_frame_until(&framed, timeout)
        .map_err(|err| format!("ipc transfer failed: {err}"))?;
    let res = parse_frame_with_cover(frame).map_err(|err| err.message)?;
    *conn = Some(fresh);
    Ok(res)
}

fn fetch_cover(
    conn: &mut Option<Connection>,
    socket_path: &str,
    req_id: u64,
    track_id: i64,
    latest_cover_req: &AtomicU64,
    action_tx: &mpsc::Sender<Action>,
) {
    let cmd = Command::TagGet {
        id: Some(track_id),
        path: None,
        cover: true,
    };
    match send_persistent_binary_cover(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
        Ok((payload, raw_cover)) => {
            if latest_cover_req.load(Ordering::Acquire) != req_id {
                return;
            }
            let bytes = raw_cover.or_else(|| match payload.reply {
                Reply::SingleTrack { cover_data, .. } => cover_data.and_then(|b64| {
                    base64::engine::general_purpose::STANDARD
                        .decode(b64.trim())
                        .ok()
                }),
                _ => None,
            });
            let cover = bytes.and_then(|raw| {
                if latest_cover_req.load(Ordering::Acquire) != req_id {
                    return None;
                }
                let img = image::load_from_memory(&raw).ok()?;
                let img = if img.width() > 512 || img.height() > 512 {
                    img.resize(512, 512, FilterType::Triangle)
                } else {
                    img
                };
                Some(CoverPayload {
                    track_id,
                    image: Arc::new(img),
                })
            });
            let _ = action_tx.send(Action::CoverLoaded {
                req_id,
                payload: cover,
            });
        }
        Err(_) => {
            let _ = action_tx.send(Action::CoverLoaded {
                req_id,
                payload: None,
            });
        }
    }
}

#[allow(clippy::too_many_lines)]
fn execute_effect(
    conn: &mut Option<Connection>,
    socket_path: &str,
    config_path: &Path,
    effect: Effect,
    action_tx: &mpsc::Sender<Action>,
) {
    let report_err = |msg: String| {
        let _ = action_tx.send(Action::ErrorOccurred {
            message: msg,
            now: Instant::now(),
        });
    };

    match effect {
        Effect::SendTogglePlayPause => {
            if let Ok(payload) =
                send_persistent(conn, socket_path, &Command::StatusReq, DEFAULT_TIMEOUT)
            {
                let cmd = match payload.status() {
                    Some(st) if st.is_playing() => Command::Pause,
                    Some(st) if st.is_paused() => Command::Resume,
                    _ => Command::Play,
                };
                if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                    report_err(err);
                }
            }
        }
        Effect::SendNext => {
            if let Err(err) = send_persistent(conn, socket_path, &Command::Next, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendPrev => {
            if let Err(err) = send_persistent(conn, socket_path, &Command::Prev, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendSeekBy(delta) => {
            if let Err(err) = send_persistent(
                conn,
                socket_path,
                &Command::SeekBy { delta },
                DEFAULT_TIMEOUT,
            ) {
                report_err(err);
            }
        }
        Effect::SendVolumeDelta(delta_pct) => {
            let cmd = Command::VolumeSet {
                level: None,
                mute: None,
                delta_pct: Some(delta_pct),
            };
            if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendToggleMute => {
            if let Ok(payload) =
                send_persistent(conn, socket_path, &Command::StatusReq, DEFAULT_TIMEOUT)
            {
                let muted = payload.status().is_some_and(|s| s.muted);
                let cmd = Command::VolumeSet {
                    level: None,
                    mute: Some(!muted),
                    delta_pct: None,
                };
                if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                    report_err(err);
                }
            }
        }
        Effect::SendToggleShuffle => {
            let cmd = Command::QueueShuffle { on: None };
            if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendSetRepeat(mode) => {
            let cmd = Command::QueueRepeat { mode: Some(mode) };
            if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendJumpQueueTrack(track_id) => {
            let cmd = Command::QueueJump { track_id };
            if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendSwitchQueue(qid) => {
            let cmd = Command::QueueSwitch { qid };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendRemoveQueueTrack(track_id) => {
            let cmd = Command::QueueRemove {
                id_or_index: format!("#id:{track_id}"),
            };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendRemoveLibraryTrack {
            track_id,
            req_id,
            query,
        } => {
            let cmd = Command::LibraryRemove {
                query: track_id.to_string(),
            };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchLibrary { req_id, query },
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendScanLibrary {
            path,
            req_id,
            query,
        } => {
            let cmd = Command::LibraryScan {
                path: (!path.is_empty()).then_some(path),
                full_hash: false,
            };
            match send_persistent(conn, socket_path, &cmd, Duration::from_secs(30)) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchLibrary { req_id, query },
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendClearQueue => {
            match send_persistent(conn, socket_path, &Command::QueueClear, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendPlayTrackId(track_id) => {
            if send_persistent(
                conn,
                socket_path,
                &Command::QueueJump { track_id },
                DEFAULT_TIMEOUT,
            )
            .is_ok()
            {
                execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                );
                return;
            }
            let cmd = Command::QueueAdd {
                query: track_id.to_string(),
                search: false,
            };
            if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
                return;
            }
            match send_persistent(
                conn,
                socket_path,
                &Command::QueueJump { track_id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendEnqueueTrackId(track_id) => {
            let cmd = Command::QueueAdd {
                query: track_id.to_string(),
                search: false,
            };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendLoadPlaylist(playlist_id) => {
            let cmd = Command::PlaylistLoad {
                pid: playlist_id,
                play: true,
                replace: true,
            };
            if let Err(err) = send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendShutdownDaemon => {
            let _ = send_persistent(conn, socket_path, &Command::Shutdown, DEFAULT_TIMEOUT);
        }
        Effect::SendMoveQueueEntry { from, to } => {
            match send_persistent(
                conn,
                socket_path,
                &Command::QueueMove { from, to },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchQueue,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendDeletePlaylist(pid) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::PlaylistDelete { pid },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchPlaylists,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendRemovePlaylistTrack {
            pid,
            track_id,
            req_id,
        } => {
            match send_persistent(
                conn,
                socket_path,
                &Command::PlaylistRemove { pid, track_id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchPlaylistTracks {
                        req_id,
                        playlist_id: pid,
                    },
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendReorderPlaylistTrack {
            pid,
            from,
            to,
            req_id,
        } => {
            match send_persistent(
                conn,
                socket_path,
                &Command::PlaylistReorder { pid, from, to },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchPlaylistTracks {
                        req_id,
                        playlist_id: pid,
                    },
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendRateTrack { track_id, rating } => {
            match send_persistent(
                conn,
                socket_path,
                &Command::TrackRate { track_id, rating },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => {
                    let _ = action_tx.send(Action::InfoMessage {
                        message: format!("Rated track {track_id}: {rating}/5"),
                        now: Instant::now(),
                    });
                }
                Err(err) => report_err(err),
            }
        }
        Effect::SendAnalyzeLibrary => {
            match send_persistent(
                conn,
                socket_path,
                &Command::LibraryAnalyze {
                    reanalyze: false,
                    library_id: None,
                },
                Duration::from_secs(60),
            ) {
                Ok(_) => {
                    let _ = action_tx.send(Action::InfoMessage {
                        message: "ReplayGain analysis complete".to_string(),
                        now: Instant::now(),
                    });
                }
                Err(err) => report_err(err),
            }
        }
        Effect::SendTestDevice(id) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::DeviceTest { id, tone: true },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => {
                    let _ = action_tx.send(Action::InfoMessage {
                        message: "Device test tone played".to_string(),
                        now: Instant::now(),
                    });
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchLyrics(track_id) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::LyricsGet { track_id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(payload) => {
                    let lyrics = match payload.reply {
                        Reply::Lyrics(l) => Some(l),
                        _ => None,
                    };
                    let _ = action_tx.send(Action::LyricsLoaded(lyrics));
                }
                Err(err) => {
                    let _ = action_tx.send(Action::LyricsLoaded(None));
                    report_err(err);
                }
            }
        }
        Effect::FetchBookmarks(track_id) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::BookmarkList { track_id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(payload) => {
                    if let Reply::Bookmarks(bms) = payload.reply {
                        let _ = action_tx.send(Action::BookmarksLoaded(bms));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::SendAddBookmark {
            position_ms,
            note,
            track_id,
        } => {
            match send_persistent(
                conn,
                socket_path,
                &Command::BookmarkAdd {
                    position_ms,
                    note,
                    track_id,
                },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchBookmarks(track_id),
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendGotoBookmark(id) => {
            if let Err(err) = send_persistent(
                conn,
                socket_path,
                &Command::BookmarkGoto { id },
                DEFAULT_TIMEOUT,
            ) {
                report_err(err);
            }
        }
        Effect::SendRemoveBookmark(id) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::BookmarkRemove { id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchBookmarks(None),
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::FetchQueue => {
            let cmd = Command::QueueList {
                order: "playback".to_string(),
                qid: None,
            };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    if let Reply::QueueTracks(tracks) = payload.reply {
                        let _ = action_tx.send(Action::QueueLoaded {
                            tracks,
                            cursor: None,
                        });
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchQueues => {
            match send_persistent(conn, socket_path, &Command::QueueQueues, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    if let Reply::Queues(queues) = payload.reply {
                        let _ = action_tx.send(Action::QueuesLoaded(queues));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchLibrary { req_id, query } => {
            let cmd = if query.trim().is_empty() {
                Command::LibraryList {
                    query: None,
                    limit: 500,
                    offset: 0,
                    sort: "artist".to_string(),
                    order: "asc".to_string(),
                    genre: None,
                    artist: None,
                    album: None,
                    rating: None,
                }
            } else {
                Command::LibrarySearch { query, limit: 250 }
            };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    let tracks = match payload.reply {
                        Reply::Tracks(t) | Reply::SearchResults { tracks: t, .. } => t,
                        _ => Vec::new(),
                    };
                    let _ = action_tx.send(Action::LibraryLoaded { req_id, tracks });
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchPlaylists => {
            match send_persistent(conn, socket_path, &Command::PlaylistList, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    if let Reply::Playlists(pls) = payload.reply {
                        let _ = action_tx.send(Action::PlaylistsLoaded(pls));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchPlaylistTracks {
            req_id,
            playlist_id,
        } => {
            let cmd = Command::PlaylistTracks { pid: playlist_id };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    if let Reply::PlaylistData { tracks, .. } = payload.reply {
                        let _ = action_tx.send(Action::PlaylistTracksLoaded { req_id, tracks });
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchStatsAndHistory => {
            let stats_res = send_persistent(
                conn,
                socket_path,
                &Command::LibraryStats {
                    top_tracks: Some(10),
                    top_albums: Some(10),
                    top_genres: Some(10),
                    top_artists: Some(10),
                    since_ms: None,
                },
                DEFAULT_TIMEOUT,
            );
            let hist_res = send_persistent(
                conn,
                socket_path,
                &Command::HistoryList { limit: Some(100) },
                DEFAULT_TIMEOUT,
            );
            match (stats_res, hist_res) {
                (Ok(sp), Ok(hp)) => {
                    let Reply::LibraryStats(stats) = sp.reply else {
                        return;
                    };
                    let history = match hp.reply {
                        Reply::History(h) => h,
                        _ => Vec::new(),
                    };
                    let _ = action_tx.send(Action::StatsLoaded { stats, history });
                }
                (Err(e), _) | (_, Err(e)) => report_err(e),
            }
        }
        Effect::FetchDsp => {
            if let Ok(p) = send_persistent(conn, socket_path, &Command::DspGet, DEFAULT_TIMEOUT) {
                if let Reply::DspSettings(settings) = p.reply {
                    let _ = action_tx.send(Action::DspLoaded(settings));
                }
            }
        }
        Effect::ApplyDsp(settings) => {
            let cmd = Command::DspSet {
                eq_enabled: settings.eq_enabled,
                limiter_enabled: settings.limiter_enabled,
                preamp_db: settings.preamp_db,
                gains_db: settings.gains_db,
                balance: settings.balance,
                mono: settings.mono,
                crossfeed_preset: settings.crossfeed_preset,
                speed: settings.speed,
                pitch_semitones: settings.pitch_semitones,
                parametric_enabled: settings.parametric_enabled,
                parametric_bands: settings.parametric_bands,
            };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(p) => {
                    if let Reply::DspSettings(applied) = p.reply {
                        let _ = action_tx.send(Action::DspLoaded(applied));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchWaveform { track_id, buckets } => {
            if let Ok(p) = send_persistent(
                conn,
                socket_path,
                &Command::WaveformGet {
                    path: None,
                    buckets,
                },
                DEFAULT_TIMEOUT,
            ) {
                if let Reply::WaveformData(wf) = p.reply {
                    let _ = action_tx.send(Action::WaveformLoaded {
                        track_id,
                        peaks: wf.peaks,
                    });
                }
            }
        }
        Effect::FetchEqPresets => {
            match send_persistent(conn, socket_path, &Command::EqPresetList, DEFAULT_TIMEOUT) {
                Ok(p) => {
                    if let Reply::EqPresets(list) = p.reply {
                        let _ = action_tx.send(Action::EqPresetsLoaded(list));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::SendEqPresetSave { name, settings } => {
            let bands_json =
                serde_json::to_string(&settings.gains_db).unwrap_or_else(|_| "[]".to_string());
            let cmd = Command::EqPresetSave { name, bands_json };
            match send_persistent(conn, socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(p) => {
                    if let Reply::EqPresets(list) = p.reply {
                        let _ = action_tx.send(Action::EqPresetsLoaded(list));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::SendEqPresetLoad(name) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::EqPresetLoad { name },
                DEFAULT_TIMEOUT,
            ) {
                Ok(p) => {
                    if let Reply::DspSettings(applied) = p.reply {
                        let _ = action_tx.send(Action::DspLoaded(applied));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::SendEqPresetDelete(name) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::EqPresetDelete { name },
                DEFAULT_TIMEOUT,
            ) {
                Ok(p) => {
                    if let Reply::EqPresets(list) = p.reply {
                        let _ = action_tx.send(Action::EqPresetsLoaded(list));
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchSettings => {
            let dev_res = send_persistent(conn, socket_path, &Command::DeviceList, DEFAULT_TIMEOUT);
            let cfg_res = send_persistent(conn, socket_path, &Command::ConfigList, DEFAULT_TIMEOUT);
            let devices = match dev_res {
                Ok(p) => match p.reply {
                    Reply::Devices(d) => d,
                    _ => Vec::new(),
                },
                Err(err) => {
                    report_err(err);
                    Vec::new()
                }
            };
            let config = match cfg_res {
                Ok(p) => match p.reply {
                    Reply::ConfigValues(v) => v,
                    _ => Vec::new(),
                },
                Err(err) => {
                    report_err(err);
                    Vec::new()
                }
            };
            let daemon_build_info =
                send_persistent(conn, socket_path, &Command::BuildInfoReq, DEFAULT_TIMEOUT)
                    .ok()
                    .and_then(|p| match p.reply {
                        Reply::BuildInfo(j) if !j.is_empty() => Some(j),
                        _ => None,
                    });
            let _ = action_tx.send(Action::SettingsLoaded {
                devices,
                config,
                daemon_build_info,
            });
        }
        Effect::SendSetDevice(id) => {
            match send_persistent(
                conn,
                socket_path,
                &Command::DeviceSet { id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchSettings,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendSetConfig { key, value } => {
            match send_persistent(
                conn,
                socket_path,
                &Command::ConfigSet { key, value },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(
                    conn,
                    socket_path,
                    config_path,
                    Effect::FetchSettings,
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SaveTuiConfig(cfg) => cfg.save_near(config_path),
        Effect::FetchCover { .. }
        | Effect::DecodeCover(_)
        | Effect::ClearCover
        | Effect::SetMouseCapture(_)
        | Effect::RebuildCoverProtocol => {}
    }
}
