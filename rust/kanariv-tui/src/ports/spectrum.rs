//! Native dual-backend audio spectrum source: daemon FFT + compiled-in `cavacore`.

use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU8, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use kanariv_ipc::command::Command;
use kanariv_ipc::encode_request;
use kanariv_ipc::encode_request_binary;
use kanariv_ipc::frame::encode;
use kanariv_ipc::reply::{parse_frame_with_cover, Payload, Reply};
use kanariv_ipc::transport::Connection;

use crate::app::Action;
use crate::config::VisualizerBackend;

const DEFAULT_BANDS: u16 = 32;

const BACKEND_AUTO: u8 = 0;
const BACKEND_FFT: u8 = 1;
const BACKEND_CAVA: u8 = 2;
const BACKEND_SMART: u8 = 3;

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
        BACKEND_FFT => (None, "fft"),
        BACKEND_SMART => (Some("smart"), "smart"),
        _ => (Some("cava"), "cava"),
    }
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

fn encode_audio_features_req() -> Result<Vec<u8>, String> {
    let req = encode_request(2, &Command::AudioFeaturesReq).map_err(|err| err.message)?;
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

/// Shared control flags for the background spectrum worker.
pub struct SpectrumWorker {
    stop: Arc<AtomicBool>,
    enabled: Arc<AtomicBool>,
    playing: Arc<AtomicBool>,
    backend: Arc<AtomicU8>,
    bars: Arc<AtomicU16>,
    features_enabled: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl SpectrumWorker {
    /// Spawns the spectrum polling thread.
    #[must_use]
    pub fn spawn(
        socket_path: String,
        initial_backend: VisualizerBackend,
        fps: u8,
        initial_enabled: bool,
        action_tx: mpsc::Sender<Action>,
    ) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let enabled = Arc::new(AtomicBool::new(initial_enabled));
        let playing = Arc::new(AtomicBool::new(false));
        let backend = Arc::new(AtomicU8::new(encode_backend(initial_backend)));
        let bars = Arc::new(AtomicU16::new(DEFAULT_BANDS));
        let features_enabled = Arc::new(AtomicBool::new(false));

        let w_stop = Arc::clone(&stop);
        let w_enabled = Arc::clone(&enabled);
        let w_playing = Arc::clone(&playing);
        let w_backend = Arc::clone(&backend);
        let w_bars = Arc::clone(&bars);
        let w_features = Arc::clone(&features_enabled);

        let handle = thread::spawn(move || {
            let interval = Duration::from_millis(1000 / u64::from(fps.clamp(5, 60)));
            let mut conn: Option<Connection> = None;
            let mut cached_primary: Option<(u16, Option<&'static str>, Vec<u8>)> = None;
            let features_bytes = encode_audio_features_req().ok();

            while !w_stop.load(Ordering::Acquire) {
                if !w_enabled.load(Ordering::Acquire) || !w_playing.load(Ordering::Acquire) {
                    conn = None;
                    thread::sleep(Duration::from_millis(80));
                    continue;
                }

                if w_features.load(Ordering::Acquire) {
                    if let Some(ref fbytes) = features_bytes {
                        match query_persistent(&mut conn, &socket_path, fbytes) {
                            Ok(fp) => {
                                if let Reply::AudioFeatures(features) = fp.reply {
                                    let _ = action_tx.send(Action::AudioFeaturesUpdated {
                                        active: features.active,
                                        features: Box::new(features),
                                    });
                                }
                            }
                            Err(_) => {
                                conn = None;
                                thread::sleep(Duration::from_millis(150));
                            }
                        }
                    }
                    thread::sleep(interval);
                    continue;
                }

                let (req_backend, label) = decode_backend(w_backend.load(Ordering::Acquire));
                let band_count = w_bars.load(Ordering::Acquire).clamp(1, 128);

                let needs_reencode = !matches!(
                    cached_primary,
                    Some((b, be, _)) if b == band_count && be == req_backend
                );
                if needs_reencode {
                    if let Ok(bytes) = encode_spectrum_req(band_count, req_backend) {
                        cached_primary = Some((band_count, req_backend, bytes));
                    } else {
                        thread::sleep(Duration::from_millis(150));
                        continue;
                    }
                }

                let Some((_, _, ref primary_bytes)) = cached_primary else {
                    continue;
                };

                let res = query_persistent(&mut conn, &socket_path, primary_bytes)
                    .map(|p| (p, label))
                    .or_else(|_| {
                        if req_backend.is_some() {
                            let fallback = encode_spectrum_req(band_count, None)?;
                            query_persistent(&mut conn, &socket_path, &fallback).map(|p| (p, "fft"))
                        } else {
                            Err("spectrum request failed".to_string())
                        }
                    });
                if let Ok((payload, actual_label)) = res {
                    if let Reply::Spectrum { active, bands } = payload.reply {
                        let _ = action_tx.send(Action::SpectrumUpdated {
                            active,
                            bands,
                            backend: actual_label,
                        });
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
            bars,
            features_enabled,
            handle: Some(handle),
        }
    }

    /// Updates whether the visualizer should actively sample.
    pub fn set_active(&self, is_enabled: bool, is_playing: bool) {
        self.enabled.store(is_enabled, Ordering::Release);
        self.playing.store(is_playing, Ordering::Release);
    }

    /// Live-swaps the spectrum DSP backend without restarting the TUI.
    pub fn set_backend(&self, backend: VisualizerBackend) {
        self.backend
            .store(encode_backend(backend), Ordering::Release);
    }

    /// Updates the requested bar count to match the visualizer panel width.
    pub fn set_bar_count(&self, bars: u16) {
        self.bars.store(bars.clamp(1, 128), Ordering::Release);
    }

    /// Switches between `SpectrumReq` (bars/mirror/braille) and `AudioFeaturesReq` (components).
    pub fn set_features_enabled(&self, enabled: bool) {
        self.features_enabled.store(enabled, Ordering::Release);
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
