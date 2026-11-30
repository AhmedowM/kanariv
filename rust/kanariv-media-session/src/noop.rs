//! Unsupported/no-op OS media-session backend.

use std::sync::Arc;

use crate::{EventHandler, MediaEvent, Metadata, PlaybackState, RepeatMode};

pub(crate) struct Backend;

#[allow(
    clippy::unnecessary_wraps,
    clippy::unused_self,
    clippy::needless_pass_by_value
)]
impl Backend {
    pub(crate) fn start(_app_name: &str, handler: EventHandler) -> Result<Self, String> {
        let _: Arc<dyn Fn(MediaEvent) + Send + Sync> = handler;
        Ok(Self)
    }

    pub(crate) fn set_metadata(&self, _metadata: Metadata) {}

    pub(crate) fn set_playback_state(
        &self,
        _state: PlaybackState,
        _position_secs: f64,
        _duration_secs: f64,
    ) {
    }

    pub(crate) fn set_playback_mode(&self, _shuffle: bool, _repeat: RepeatMode) {}

    pub(crate) fn set_volume(&self, _volume: f32, _muted: bool) {}

    pub(crate) fn shutdown(&self) {}
}
