//! Native dual-backend audio spectrum source: daemon FFT + compiled-in `cavacore`.

use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU8, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use kanariv_ipc::command::Command;
use kanariv_ipc::reply::Reply;

use crate::app::Action;
use crate::config::VisualizerBackend;
use crate::ports::daemon::send_command;

const DEFAULT_BANDS: u16 = 32;

const BACKEND_AUTO: u8 = 0;
const BACKEND_FFT: u8 = 1;
const BACKEND_CAVA: u8 = 2;

const fn encode_backend(b: VisualizerBackend) -> u8 {
    match b {
        VisualizerBackend::Auto => BACKEND_AUTO,
        VisualizerBackend::DaemonFft => BACKEND_FFT,
        VisualizerBackend::Cava => BACKEND_CAVA,
    }
}

const fn decode_backend(raw: u8) -> (Option<&'static str>, &'static str) {
    match raw {
        BACKEND_FFT => (None, "fft"),
        _ => (Some("cava"), "cava"),
    }
}

/// Shared control flags for the background spectrum worker.
pub struct SpectrumWorker {
    stop: Arc<AtomicBool>,
    enabled: Arc<AtomicBool>,
    playing: Arc<AtomicBool>,
    backend: Arc<AtomicU8>,
    bars: Arc<AtomicU16>,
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

        let w_stop = Arc::clone(&stop);
        let w_enabled = Arc::clone(&enabled);
        let w_playing = Arc::clone(&playing);
        let w_backend = Arc::clone(&backend);
        let w_bars = Arc::clone(&bars);

        let handle = thread::spawn(move || {
            let interval = Duration::from_millis(1000 / u64::from(fps.clamp(5, 60)));

            while !w_stop.load(Ordering::Acquire) {
                if !w_enabled.load(Ordering::Acquire) || !w_playing.load(Ordering::Acquire) {
                    thread::sleep(Duration::from_millis(80));
                    continue;
                }

                let (req_backend, label) = decode_backend(w_backend.load(Ordering::Acquire));
                let band_count = w_bars.load(Ordering::Acquire).clamp(1, 128);
                let res = send_command(
                    &socket_path,
                    &Command::SpectrumReq {
                        bands: band_count,
                        backend: req_backend.map(str::to_string),
                    },
                    Duration::from_millis(150),
                )
                .or_else(|_| {
                    send_command(
                        &socket_path,
                        &Command::SpectrumReq {
                            bands: band_count,
                            backend: None,
                        },
                        Duration::from_millis(150),
                    )
                });
                match res {
                    Ok(payload) => {
                        if let Reply::Spectrum { active, bands } = payload.reply {
                            let _ = action_tx.send(Action::SpectrumUpdated {
                                active,
                                bands,
                                backend: label,
                            });
                        }
                    }
                    Err(_) => {
                        thread::sleep(Duration::from_millis(150));
                    }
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
}

impl Drop for SpectrumWorker {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(h) = self.handle.take() {
            let _ = h.join();
        }
    }
}
