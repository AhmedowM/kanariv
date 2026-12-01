//! Native OS media-session integration for Windows (SMTC), Linux (MPRIS2), and macOS
//! (`MPNowPlayingInfoCenter` / `MPRemoteCommandCenter`).

#![warn(unsafe_code)]

pub mod art_cache;

use std::sync::Arc;

#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "macos")]
mod macos;
#[cfg(not(any(
    target_os = "windows",
    target_os = "linux",
    target_os = "macos",
    target_os = "emscripten"
)))]
mod noop;
#[cfg(target_os = "emscripten")]
mod wasm;
#[cfg(target_os = "windows")]
mod windows;

#[cfg(target_os = "linux")]
use linux::Backend;
#[cfg(target_os = "macos")]
use macos::Backend;
#[cfg(not(any(
    target_os = "windows",
    target_os = "linux",
    target_os = "macos",
    target_os = "emscripten"
)))]
use noop::Backend;
#[cfg(target_os = "emscripten")]
use wasm::Backend;
#[cfg(target_os = "windows")]
use windows::Backend;

pub use art_cache::{ArtCache, ArtCacheEntry};

/// Playback state published to the OS now-playing UI.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum PlaybackState {
    /// No track loaded or playback is stopped.
    #[default]
    Stopped,
    /// Audio is actively playing.
    Playing,
    /// Playback is paused.
    Paused,
}

/// Repeat mode published to / requested by the OS now-playing UI.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum RepeatMode {
    /// Do not repeat after the queue ends.
    #[default]
    Off,
    /// Repeat the entire queue.
    All,
    /// Repeat the current track.
    One,
}

/// Metadata payload pushed to the OS now-playing UI.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Metadata {
    /// Track title.
    pub title: String,
    /// Track artist.
    pub artist: String,
    /// Optional album title.
    pub album: Option<String>,
    /// Optional encoded cover art bytes.
    pub artwork_bytes: Option<Vec<u8>>,
    /// MIME type of `artwork_bytes` (for example `"image/jpeg"`).
    pub artwork_mime: String,
    /// Optional filesystem path to cached artwork (used by MPRIS2).
    pub artwork_path: Option<String>,
    /// Database track identifier.
    pub track_id: i64,
}

/// Control intents raised by OS media keys or system UI controls.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum MediaEvent {
    /// Start or resume playback.
    Play,
    /// Pause playback.
    Pause,
    /// Stop playback.
    Stop,
    /// Advance to the next track.
    Next,
    /// Return to the previous track.
    Prev,
    /// Seek relative to the current position in seconds.
    SeekBy(f64),
    /// Seek to an absolute position in seconds.
    SeekTo(f64),
    /// Change repeat mode.
    SetRepeat(RepeatMode),
    /// Enable or disable shuffle.
    SetShuffle(bool),
    /// Set volume and mute state.
    SetVolume {
        /// Volume scalar (`0.0..=1.0+`).
        level: f32,
        /// Whether output is muted.
        muted: bool,
    },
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

    /// Updates the track metadata and cover art displayed by the OS media UI.
    pub fn set_metadata(&self, metadata: Metadata) {
        self.backend.set_metadata(metadata);
    }

    /// Updates playback state, current position, and track duration in seconds.
    pub fn set_playback_state(&self, state: PlaybackState, position_secs: f64, duration_secs: f64) {
        self.backend
            .set_playback_state(state, position_secs, duration_secs);
    }

    /// Updates shuffle and repeat flags exposed to OS media controls.
    pub fn set_playback_mode(&self, shuffle: bool, repeat: RepeatMode) {
        self.backend.set_playback_mode(shuffle, repeat);
    }

    /// Updates volume and mute state exposed to OS media controls.
    pub fn set_volume(&self, volume: f32, muted: bool) {
        self.backend.set_volume(volume, muted);
    }

    /// Tears down the OS media-session registration and stops event callbacks.
    pub fn shutdown(&self) {
        self.backend.shutdown();
    }
}

impl Drop for MediaSession {
    fn drop(&mut self) {
        self.backend.shutdown();
    }
}
