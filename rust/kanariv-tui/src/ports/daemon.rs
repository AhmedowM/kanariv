//! Daemon IPC client, detached auto-spawn, and `StatusWait` streaming.

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{Command as ProcessCommand, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use base64::Engine as _;
use image::imageops::FilterType;
use kanariv_ipc::command::Command;
use kanariv_ipc::encode_request;
use kanariv_ipc::frame::encode;
use kanariv_ipc::reply::{parse_reply, Payload, Reply};
use kanariv_ipc::transport::Connection;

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
    effect_tx: Option<mpsc::Sender<Effect>>,
    stop: Arc<AtomicBool>,
    status_thread: Option<JoinHandle<()>>,
    worker_thread: Option<JoinHandle<()>>,
}

impl DaemonBridge {
    /// Spawns the `StatusWait` watcher and command worker threads.
    #[must_use]
    pub fn spawn(target: &RuntimeTarget, action_tx: mpsc::Sender<Action>) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let (effect_tx, effect_rx) = mpsc::channel::<Effect>();

        let status_stop = Arc::clone(&stop);
        let status_tx = action_tx.clone();
        let status_socket = target.socket_path.clone();
        let status_thread = thread::spawn(move || {
            let mut first = true;
            while !status_stop.load(Ordering::Acquire) {
                let cmd = if first {
                    Command::StatusReq
                } else {
                    Command::StatusWait {
                        timeout_ms: STATUS_WAIT_MS,
                    }
                };
                match send_command(&status_socket, &cmd, STATUS_WAIT_TIMEOUT) {
                    Ok(payload) => {
                        if let Some(status) = payload.status().cloned() {
                            first = false;
                            let _ = status_tx.send(Action::StatusUpdated {
                                status,
                                now: Instant::now(),
                            });
                        }
                    }
                    Err(err) => {
                        if status_stop.load(Ordering::Acquire) {
                            break;
                        }
                        first = true;
                        let _ = status_tx.send(Action::DaemonDisconnected(err));
                        thread::sleep(Duration::from_millis(800));
                    }
                }
            }
        });

        let worker_stop = Arc::clone(&stop);
        let worker_socket = target.socket_path.clone();
        let config_path = target.config_path.clone();
        let worker_thread = thread::spawn(move || {
            while !worker_stop.load(Ordering::Acquire) {
                let Ok(effect) = effect_rx.recv() else {
                    break;
                };
                if worker_stop.load(Ordering::Acquire) {
                    break;
                }
                execute_effect(&worker_socket, &config_path, effect, &action_tx);
            }
        });

        Self {
            effect_tx: Some(effect_tx),
            stop,
            status_thread: Some(status_thread),
            worker_thread: Some(worker_thread),
        }
    }

    /// Enqueues an effect for background execution.
    pub fn dispatch(&self, effect: Effect) {
        if let Some(tx) = &self.effect_tx {
            let _ = tx.send(effect);
        }
    }
}

impl Drop for DaemonBridge {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        // Drop the sender before joining so worker_thread wakes from recv() immediately.
        drop(self.effect_tx.take());
        if let Some(h) = self.worker_thread.take() {
            let _ = h.join();
        }
        let _ = self.status_thread.take();
    }
}

#[allow(clippy::too_many_lines)]
fn execute_effect(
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
            if let Ok(payload) = send_command(socket_path, &Command::StatusReq, DEFAULT_TIMEOUT) {
                let cmd = match payload.status() {
                    Some(st) if st.is_playing() => Command::Pause,
                    Some(st) if st.is_paused() => Command::Resume,
                    _ => Command::Play,
                };
                if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                    report_err(err);
                }
            }
        }
        Effect::SendNext => {
            if let Err(err) = send_command(socket_path, &Command::Next, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendPrev => {
            if let Err(err) = send_command(socket_path, &Command::Prev, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendSeekBy(delta) => {
            if let Err(err) = send_command(socket_path, &Command::SeekBy { delta }, DEFAULT_TIMEOUT)
            {
                report_err(err);
            }
        }
        Effect::SendVolumeDelta(delta_pct) => {
            let cmd = Command::VolumeSet {
                level: None,
                mute: None,
                delta_pct: Some(delta_pct),
            };
            if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendToggleMute => {
            if let Ok(payload) = send_command(socket_path, &Command::StatusReq, DEFAULT_TIMEOUT) {
                let muted = payload.status().is_some_and(|s| s.muted);
                let cmd = Command::VolumeSet {
                    level: None,
                    mute: Some(!muted),
                    delta_pct: None,
                };
                if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                    report_err(err);
                }
            }
        }
        Effect::SendToggleShuffle => {
            let cmd = Command::QueueShuffle { on: None };
            if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendSetRepeat(mode) => {
            let cmd = Command::QueueRepeat { mode: Some(mode) };
            if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendJumpQueueTrack(track_id) => {
            let cmd = Command::QueueJump { track_id };
            if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendSwitchQueue(qid) => {
            let cmd = Command::QueueSwitch { qid };
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchQueue, action_tx),
                Err(err) => report_err(err),
            }
        }
        Effect::SendRemoveQueueTrack(track_id) => {
            let cmd = Command::QueueRemove {
                id_or_index: format!("#id:{track_id}"),
            };
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchQueue, action_tx),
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
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(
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
            match send_command(socket_path, &cmd, Duration::from_secs(30)) {
                Ok(_) => execute_effect(
                    socket_path,
                    config_path,
                    Effect::FetchLibrary { req_id, query },
                    action_tx,
                ),
                Err(err) => report_err(err),
            }
        }
        Effect::SendClearQueue => {
            match send_command(socket_path, &Command::QueueClear, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchQueue, action_tx),
                Err(err) => report_err(err),
            }
        }
        Effect::SendPlayTrackId(track_id) => {
            if send_command(
                socket_path,
                &Command::QueueJump { track_id },
                DEFAULT_TIMEOUT,
            )
            .is_ok()
            {
                execute_effect(socket_path, config_path, Effect::FetchQueue, action_tx);
                return;
            }
            let cmd = Command::QueueAdd {
                query: track_id.to_string(),
                search: false,
            };
            if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
                return;
            }
            match send_command(
                socket_path,
                &Command::QueueJump { track_id },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchQueue, action_tx),
                Err(err) => report_err(err),
            }
        }
        Effect::SendEnqueueTrackId(track_id) => {
            let cmd = Command::QueueAdd {
                query: track_id.to_string(),
                search: false,
            };
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchQueue, action_tx),
                Err(err) => report_err(err),
            }
        }
        Effect::SendLoadPlaylist(playlist_id) => {
            let cmd = Command::PlaylistLoad {
                pid: playlist_id,
                play: true,
                replace: true,
            };
            if let Err(err) = send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                report_err(err);
            }
        }
        Effect::SendShutdownDaemon => {
            let _ = send_command(socket_path, &Command::Shutdown, DEFAULT_TIMEOUT);
        }
        Effect::FetchQueue => {
            let cmd = Command::QueueList {
                order: "playback".to_string(),
            };
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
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
            match send_command(socket_path, &Command::QueueQueues, DEFAULT_TIMEOUT) {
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
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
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
            match send_command(socket_path, &Command::PlaylistList, DEFAULT_TIMEOUT) {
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
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    if let Reply::PlaylistData { tracks, .. } = payload.reply {
                        let _ = action_tx.send(Action::PlaylistTracksLoaded { req_id, tracks });
                    }
                }
                Err(err) => report_err(err),
            }
        }
        Effect::FetchStatsAndHistory => {
            let stats_res = send_command(
                socket_path,
                &Command::LibraryStats {
                    top_tracks: Some(10),
                    top_albums: Some(10),
                    top_genres: Some(10),
                    top_artists: Some(10),
                },
                DEFAULT_TIMEOUT,
            );
            let hist_res = send_command(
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
        Effect::FetchSettings => {
            let dev_res = send_command(socket_path, &Command::DeviceList, DEFAULT_TIMEOUT);
            let cfg_res = send_command(socket_path, &Command::ConfigList, DEFAULT_TIMEOUT);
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
            let _ = action_tx.send(Action::SettingsLoaded { devices, config });
        }
        Effect::SendSetDevice(id) => {
            match send_command(socket_path, &Command::DeviceSet { id }, DEFAULT_TIMEOUT) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchSettings, action_tx),
                Err(err) => report_err(err),
            }
        }
        Effect::SendSetConfig { key, value } => {
            match send_command(
                socket_path,
                &Command::ConfigSet { key, value },
                DEFAULT_TIMEOUT,
            ) {
                Ok(_) => execute_effect(socket_path, config_path, Effect::FetchSettings, action_tx),
                Err(err) => report_err(err),
            }
        }
        Effect::FetchCover { req_id, track_id } => {
            let cmd = Command::TagGet {
                id: Some(track_id),
                path: None,
                cover: true,
            };
            match send_command(socket_path, &cmd, DEFAULT_TIMEOUT) {
                Ok(payload) => {
                    let cover = match payload.reply {
                        Reply::SingleTrack { cover_data, .. } => cover_data.and_then(|b64| {
                            let bytes = base64::engine::general_purpose::STANDARD
                                .decode(b64.trim())
                                .ok()?;
                            let img = image::load_from_memory(&bytes).ok()?;
                            let img = if img.width() > 1024 || img.height() > 1024 {
                                img.resize(1024, 1024, FilterType::Triangle)
                            } else {
                                img
                            };
                            Some(CoverPayload {
                                track_id,
                                image: Arc::new(img),
                            })
                        }),
                        _ => None,
                    };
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
        Effect::SaveTuiConfig(cfg) => cfg.save_near(config_path),
        Effect::DecodeCover(_)
        | Effect::ClearCover
        | Effect::SetMouseCapture(_)
        | Effect::RebuildCoverProtocol => {}
    }
}
