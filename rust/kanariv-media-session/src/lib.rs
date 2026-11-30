//! Native OS media-session integration for Windows (SMTC), Linux (MPRIS2), and macOS
//! (`MPNowPlayingInfoCenter` / `MPRemoteCommandCenter`).

#![warn(unsafe_code)]

pub mod art_cache;

use std::sync::Arc;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "macos")]
mod macos;
#[cfg(not(any(target_os = "windows", target_os = "linux", target_os = "macos")))]
mod noop;
#[cfg(target_os = "windows")]
mod windows;

#[cfg(target_os = "linux")]
use linux::Backend;
#[cfg(target_os = "macos")]
use macos::Backend;
#[cfg(not(any(target_os = "windows", target_os = "linux", target_os = "macos")))]
use noop::Backend;
#[cfg(target_os = "windows")]
use windows::Backend;

pub use art_cache::{ArtCache, ArtCacheEntry};

/// Playback state published to the OS now-playing UI.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum PlaybackState {
    #[default]
    Stopped,
    Playing,
    Paused,
}

/// Repeat mode published to / requested by the OS now-playing UI.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum RepeatMode {
    #[default]
    Off,
    All,
    One,
}

/// Metadata payload pushed to the OS now-playing UI.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Metadata {
    pub title: String,
    pub artist: String,
    pub album: Option<String>,
    pub artwork_bytes: Option<Vec<u8>>,
    pub artwork_mime: String,
    pub artwork_path: Option<String>,
    pub track_id: i64,
}

/// Control intents raised by OS media keys or system UI controls.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum MediaEvent {
    Play,
    Pause,
    Stop,
    Next,
    Prev,
    SeekBy(f64),
    SeekTo(f64),
    SetRepeat(RepeatMode),
    SetShuffle(bool),
    SetVolume { level: f32, muted: bool },
}

/// Thread-safe callback invoked by the platform backend when the OS dispatches an event.
pub type EventHandler = Arc<dyn Fn(MediaEvent) + Send + Sync>;

/// Active OS media-session handle. Stops cleanly on [`MediaSession::shutdown`] or `Drop`.
pub struct MediaSession {
    backend: Backend,
}

impl MediaSession {
    /// Initializes the OS media-session backend and starts listening for OS media controls.
    ///
    /// # Errors
    /// Returns a descriptive error string when backend initialization fails (caller may
    /// treat this as non-fatal and run without OS integration).
    pub fn start(app_name: &str, handler: EventHandler) -> Result<Self, String> {
        Ok(Self {
            backend: Backend::start(app_name, handler)?,
        })
    }

    pub fn set_metadata(&self, metadata: Metadata) {
        self.backend.set_metadata(metadata);
    }

    pub fn set_playback_state(&self, state: PlaybackState, position_secs: f64, duration_secs: f64) {
        self.backend
            .set_playback_state(state, position_secs, duration_secs);
    }

    pub fn set_playback_mode(&self, shuffle: bool, repeat: RepeatMode) {
        self.backend.set_playback_mode(shuffle, repeat);
    }

    pub fn set_volume(&self, volume: f32, muted: bool) {
        self.backend.set_volume(volume, muted);
    }

    pub fn shutdown(&self) {
        self.backend.shutdown();
    }
}

impl Drop for MediaSession {
    fn drop(&mut self) {
        self.backend.shutdown();
    }
}
