//! Native audio spectrum & reactivity frame source backed by the daemon IPC.

use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU8, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use kanariv_ipc::command::Command;
use kanariv_ipc::encode_request_binary;
use kanariv_ipc::frame::encode;
use kanariv_ipc::reply::{parse_frame_with_cover, Payload, Reply};
use kanariv_ipc::transport::Connection;

use crate::app::Action;
use crate::config::{VisualizerBackend, VisualizerReactivity};

const DEFAULT_BANDS: u16 = 32;

const BACKEND_AUTO: u8 = 0;
const BACKEND_FFT: u8 = 1;
const BACKEND_CAVA: u8 = 2;
const BACKEND_SMART: u8 = 3;

const REACT_CALM: u8 = 0;
const REACT_BALANCED: u8 = 1;
const REACT_PUNCHY: u8 = 2;

const fn encode_backend(b: VisualizerBackend) -> u8 {
    match b {
        VisualizerBackend::Auto => BACKEND_AUTO,
        VisualizerBackend::DaemonFft => BACKEND_FFT,
        VisualizerBackend::Cava => BACKEND_CAVA,
        VisualizerBackend::Smart => BACKEND_SMART,
    }
}

const fn decode_backend(raw: u8) -> (Option<&'static str>, &'static str) {
    match raw {
        BACKEND_FFT => (Some("fft"), "fft"),
        BACKEND_SMART => (Some("smart"), "smart"),
        _ => (Some("cava"), "cava"),
    }
}

const fn encode_reactivity(r: VisualizerReactivity) -> u8 {
    match r {
        VisualizerReactivity::Calm => REACT_CALM,
        VisualizerReactivity::Balanced => REACT_BALANCED,
        VisualizerReactivity::Punchy => REACT_PUNCHY,
    }
}

const fn decode_reactivity(raw: u8) -> &'static str {
    match raw {
        REACT_CALM => "calm",
        REACT_PUNCHY => "punchy",
        _ => "balanced",
    }
}

fn static_backend_label(name: &str) -> &'static str {
    match name {
        "fft" => "fft",
        "smart" => "smart",
        _ => "cava",
    }
}

fn static_reactivity_label(name: &str) -> &'static str {
    match name {
        "calm" => "calm",
        "punchy" => "punchy",
        _ => "balanced",
    }
}

fn encode_visualizer_req(
    bands: u16,
    backend: Option<&str>,
    reactivity: &str,
) -> Result<Vec<u8>, String> {
    let cmd = Command::VisualizerFrameReq {
        bands,
        backend: backend.map(str::to_string),
        reactivity: Some(reactivity.to_string()),
    };
    let req = kanariv_ipc::encode_request(1, &cmd).map_err(|err| err.message)?;
    let bytes = serde_json::to_vec(&req).map_err(|err| err.to_string())?;
    encode(&bytes).map_err(|err| err.message)
}

fn encode_spectrum_req(bands: u16, backend: Option<&str>) -> Result<Vec<u8>, String> {
    let cmd = Command::SpectrumReq {
        bands,
        backend: backend.map(str::to_string),
    };
    let req = encode_request_binary(1, &cmd).map_err(|err| err.message)?;
    let bytes = serde_json::to_vec(&req).map_err(|err| err.to_string())?;
    encode(&bytes).map_err(|err| err.message)
}

fn query_persistent(
    conn: &mut Option<Connection>,
    socket_path: &str,
    framed: &[u8],
) -> Result<Payload, String> {
    let timeout = Duration::from_millis(150);
    if let Some(c) = conn.as_mut() {
        if let Ok(frame) = c.transact_frame_until(framed, timeout) {
            return parse_frame_with_cover(frame)
                .map(|(p, _)| p)
                .map_err(|err| err.message);
        }
        *conn = None;
    }

    let mut fresh = Connection::connect_timeout(socket_path, timeout)
        .map_err(|err| format!("daemon not reachable ({err})"))?;
    let frame = fresh
        .transact_frame_until(framed, timeout)
        .map_err(|err| format!("ipc transfer failed: {err}"))?;
    let (payload, _) = parse_frame_with_cover(frame).map_err(|err| err.message)?;
    *conn = Some(fresh);
    Ok(payload)
}

/// Shared control flags for the background spectrum/reactivity worker.
pub struct SpectrumWorker {
    stop: Arc<AtomicBool>,
    enabled: Arc<AtomicBool>,
    playing: Arc<AtomicBool>,
    backend: Arc<AtomicU8>,
    reactivity: Arc<AtomicU8>,
    bars: Arc<AtomicU16>,
    handle: Option<JoinHandle<()>>,
}

impl SpectrumWorker {
    /// Spawns the visualizer polling thread.
    #[must_use]
    pub fn spawn(
        socket_path: String,
        initial_backend: VisualizerBackend,
        initial_reactivity: VisualizerReactivity,
        fps: u8,
        initial_enabled: bool,
        action_tx: mpsc::Sender<Action>,
    ) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let enabled = Arc::new(AtomicBool::new(initial_enabled));
        let playing = Arc::new(AtomicBool::new(false));
        let backend = Arc::new(AtomicU8::new(encode_backend(initial_backend)));
        let reactivity = Arc::new(AtomicU8::new(encode_reactivity(initial_reactivity)));
        let bars = Arc::new(AtomicU16::new(DEFAULT_BANDS));

        let w_stop = Arc::clone(&stop);
        let w_enabled = Arc::clone(&enabled);
        let w_playing = Arc::clone(&playing);
        let w_backend = Arc::clone(&backend);
        let w_reactivity = Arc::clone(&reactivity);
        let w_bars = Arc::clone(&bars);

        let handle = thread::spawn(move || {
            let interval = Duration::from_millis(1000 / u64::from(fps.clamp(5, 60)));
            let mut conn: Option<Connection> = None;
            let mut cached_primary: Option<(u16, Option<&'static str>, &'static str, Vec<u8>)> =
                None;

            while !w_stop.load(Ordering::Acquire) {
                if !w_enabled.load(Ordering::Acquire) || !w_playing.load(Ordering::Acquire) {
                    conn = None;
                    thread::sleep(Duration::from_millis(80));
                    continue;
                }

                let (req_backend, label) = decode_backend(w_backend.load(Ordering::Acquire));
                let react_label = decode_reactivity(w_reactivity.load(Ordering::Acquire));
                let band_count = w_bars.load(Ordering::Acquire).clamp(1, 128);

                let needs_reencode = !matches!(
                    cached_primary,
                    Some((b, be, re, _)) if b == band_count && be == req_backend && re == react_label
                );
                if needs_reencode {
                    if let Ok(bytes) = encode_visualizer_req(band_count, req_backend, react_label) {
                        cached_primary = Some((band_count, req_backend, react_label, bytes));
                    } else {
                        thread::sleep(Duration::from_millis(150));
                        continue;
                    }
                }

                let Some((_, _, _, ref primary_bytes)) = cached_primary else {
                    continue;
                };

                let res = query_persistent(&mut conn, &socket_path, primary_bytes)
                    .map(|p| (p, label))
                    .or_else(|_| {
                        // Graceful fallback for older daemons without VisualizerFrameReq.
                        let fallback_backend = if req_backend == Some("fft") {
                            None
                        } else {
                            req_backend
                        };
                        let fallback = encode_spectrum_req(band_count, fallback_backend)?;
                        query_persistent(&mut conn, &socket_path, &fallback).map(|p| (p, label))
                    });
                if let Ok((payload, actual_label)) = res {
                    match payload.reply {
                        Reply::VisualizerFrame {
                            active,
                            bands,
                            bass_energy,
                            bass_punch,
                            mid_punch,
                            high_energy,
                            overall_energy,
                            backend,
                            reactivity,
                        } => {
                            let _ = action_tx.send(Action::VisualizerFrameUpdated {
                                active,
                                bands,
                                backend: static_backend_label(&backend),
                                bass_energy,
                                bass_punch,
                                mid_punch,
                                high_energy,
                                overall_energy,
                                reactivity: static_reactivity_label(&reactivity),
                            });
                        }
                        Reply::Spectrum { active, bands } => {
                            let _ = action_tx.send(Action::SpectrumUpdated {
                                active,
                                bands,
                                backend: actual_label,
                            });
                        }
                        _ => {}
                    }
                } else {
                    conn = None;
                    thread::sleep(Duration::from_millis(150));
                }
                thread::sleep(interval);
            }
        });

        Self {
            stop,
            enabled,
            playing,
            backend,
            reactivity,
            bars,
            handle: Some(handle),
        }
    }

    /// Updates whether the visualizer should actively sample.
    pub fn set_active(&self, is_enabled: bool, is_playing: bool) {
        self.enabled.store(is_enabled, Ordering::Release);
        self.playing.store(is_playing, Ordering::Release);
    }

    /// Live-swaps the bar spectrum DSP backend without restarting the TUI.
    pub fn set_backend(&self, backend: VisualizerBackend) {
        self.backend
            .store(encode_backend(backend), Ordering::Release);
    }

    /// Live-swaps the reactivity preset (`calm`, `balanced`, `punchy`).
    pub fn set_reactivity(&self, reactivity: VisualizerReactivity) {
        self.reactivity
            .store(encode_reactivity(reactivity), Ordering::Release);
    }

    /// Updates the requested bar count to match the visualizer panel width.
    pub fn set_bar_count(&self, bars: u16) {
        self.bars.store(bars.clamp(1, 128), Ordering::Release);
    }
}

impl Drop for SpectrumWorker {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}
