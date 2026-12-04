//! Dual-backend audio spectrum source: built-in daemon FFT + optional `cava`.

use std::env;
use std::fs;
use std::io::Read;
use std::path::PathBuf;
use std::process::{Child, Command as ProcessCommand, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use kanariv_ipc::command::Command;
use kanariv_ipc::reply::Reply;

use crate::app::Action;
use crate::config::VisualizerBackend;
use crate::ports::daemon::send_command;

const BAND_COUNT: u16 = 32;

/// Shared control flags for the background spectrum worker.
pub struct SpectrumWorker {
    stop: Arc<AtomicBool>,
    enabled: Arc<AtomicBool>,
    playing: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl SpectrumWorker {
    /// Spawns the spectrum polling/streaming thread.
    #[must_use]
    pub fn spawn(
        socket_path: String,
        backend: VisualizerBackend,
        fps: u8,
        initial_enabled: bool,
        action_tx: mpsc::Sender<Action>,
    ) -> Self {
        let stop = Arc::new(AtomicBool::new(false));
        let enabled = Arc::new(AtomicBool::new(initial_enabled));
        let playing = Arc::new(AtomicBool::new(false));

        let w_stop = Arc::clone(&stop);
        let w_enabled = Arc::clone(&enabled);
        let w_playing = Arc::clone(&playing);

        let handle = thread::spawn(move || {
            let interval = Duration::from_millis(1000 / u64::from(fps.clamp(5, 60)));
            let mut cava = if matches!(backend, VisualizerBackend::Cava)
                || (matches!(backend, VisualizerBackend::Auto) && cava_available())
            {
                if matches!(backend, VisualizerBackend::Cava) {
                    CavaProcess::spawn(BAND_COUNT as usize).ok()
                } else {
                    None
                }
            } else {
                None
            };

            while !w_stop.load(Ordering::Acquire) {
                if !w_enabled.load(Ordering::Acquire) || !w_playing.load(Ordering::Acquire) {
                    thread::sleep(Duration::from_millis(80));
                    continue;
                }

                if let Some(proc_cava) = cava.as_mut() {
                    if let Some(bands) = proc_cava.read_frame() {
                        let _ = action_tx.send(Action::SpectrumUpdated {
                            active: true,
                            bands,
                            backend: "cava",
                        });
                        continue;
                    }
                    // Fall back to daemon FFT if cava exited or stalled.
                    cava = None;
                }

                match send_command(
                    &socket_path,
                    &Command::SpectrumReq { bands: BAND_COUNT },
                    Duration::from_millis(150),
                ) {
                    Ok(payload) => {
                        if let Reply::Spectrum { active, bands } = payload.reply {
                            let _ = action_tx.send(Action::SpectrumUpdated {
                                active,
                                bands,
                                backend: "fft",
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
            handle: Some(handle),
        }
    }

    /// Updates whether the visualizer should actively sample.
    pub fn set_active(&self, is_enabled: bool, is_playing: bool) {
        self.enabled.store(is_enabled, Ordering::Release);
        self.playing.store(is_playing, Ordering::Release);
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

fn cava_available() -> bool {
    let bin = if cfg!(windows) { "cava.exe" } else { "cava" };
    env::var_os("PATH").is_some_and(|paths| env::split_paths(&paths).any(|d| d.join(bin).is_file()))
}

struct CavaProcess {
    child: Child,
    config_path: PathBuf,
    bands: usize,
}

impl CavaProcess {
    fn spawn(bands: usize) -> Result<Self, String> {
        let config_path = env::temp_dir().join(format!("kanariv-cava-{}.ini", std::process::id()));
        let cfg = format!(
            "[general]\nbars = {bands}\nframerate = 30\n[output]\nmethod = raw\nraw_target = /dev/stdout\ndata_format = binary\nbit_format = 8bit\n"
        );
        fs::write(&config_path, cfg).map_err(|e| e.to_string())?;
        let child = ProcessCommand::new("cava")
            .arg("-p")
            .arg(&config_path)
            .stdin(Stdio::null())
            .stdout(Stdio::piped())
            .stderr(Stdio::null())
            .spawn()
            .map_err(|e| e.to_string())?;
        Ok(Self {
            child,
            config_path,
            bands,
        })
    }

    fn read_frame(&mut self) -> Option<Vec<u8>> {
        let stdout = self.child.stdout.as_mut()?;
        let mut buf = vec![0_u8; self.bands];
        stdout.read_exact(&mut buf).ok()?;
        Some(buf)
    }
}

impl Drop for CavaProcess {
    fn drop(&mut self) {
        let _ = self.child.kill();
        let _ = self.child.wait();
        let _ = fs::remove_file(&self.config_path);
    }
}
