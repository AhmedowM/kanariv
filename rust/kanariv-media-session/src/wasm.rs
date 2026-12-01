//! Browser `navigator.mediaSession` backend for `wasm32-unknown-emscripten`.

#![allow(unsafe_code)]

use std::ffi::{c_char, c_double, c_int, CString};
use std::sync::{Arc, Mutex};

use crate::{EventHandler, MediaEvent, Metadata, PlaybackState, RepeatMode};

static HANDLER: Mutex<Option<EventHandler>> = Mutex::new(None);

extern "C" {
    fn kanariv_rs_ms_set_active(active: c_int);
    fn kanariv_rs_ms_set_metadata(
        title: *const c_char,
        artist: *const c_char,
        album: *const c_char,
    );
    fn kanariv_rs_ms_set_state(state: c_int, pos: c_double, dur: c_double);
}

#[no_mangle]
pub extern "C" fn kanariv_rs_ms_on_action(code: c_int, arg: c_double) {
    let handler = HANDLER
        .lock()
        .ok()
        .and_then(|guard| guard.as_ref().map(Arc::clone));
    let Some(handler) = handler else {
        return;
    };
    let event = match code {
        0 => MediaEvent::Play,
        1 => MediaEvent::Pause,
        2 => MediaEvent::Stop,
        3 => MediaEvent::Next,
        4 => MediaEvent::Prev,
        5 => MediaEvent::SeekBy(-(if arg > 0.0 { arg } else { 10.0 })),
        6 => MediaEvent::SeekBy(if arg > 0.0 { arg } else { 10.0 }),
        7 => MediaEvent::SeekTo(arg),
        _ => return,
    };
    handler(event);
}

pub(crate) struct Backend;

#[allow(
    clippy::unnecessary_wraps,
    clippy::unused_self,
    clippy::needless_pass_by_value
)]
impl Backend {
    pub(crate) fn start(_app_name: &str, handler: EventHandler) -> Result<Self, String> {
        if let Ok(mut guard) = HANDLER.lock() {
            *guard = Some(handler);
        }
        unsafe {
            kanariv_rs_ms_set_active(1);
        }
        Ok(Self)
    }

    pub(crate) fn set_metadata(&self, metadata: Metadata) {
        let title = CString::new(metadata.title).unwrap_or_default();
        let artist = CString::new(metadata.artist).unwrap_or_default();
        let album = CString::new(metadata.album.unwrap_or_default()).unwrap_or_default();
        unsafe {
            kanariv_rs_ms_set_metadata(title.as_ptr(), artist.as_ptr(), album.as_ptr());
        }
    }

    pub(crate) fn set_playback_state(
        &self,
        state: PlaybackState,
        position_secs: f64,
        duration_secs: f64,
    ) {
        let state_code = match state {
            PlaybackState::Stopped => 0,
            PlaybackState::Playing => 1,
            PlaybackState::Paused => 2,
        };
        unsafe {
            kanariv_rs_ms_set_state(state_code, position_secs, duration_secs);
        }
    }

    pub(crate) fn set_playback_mode(&self, _shuffle: bool, _repeat: RepeatMode) {}

    pub(crate) fn set_volume(&self, _volume: f32, _muted: bool) {}

    pub(crate) fn shutdown(&self) {
        if let Ok(mut guard) = HANDLER.lock() {
            *guard = None;
        }
        unsafe {
            kanariv_rs_ms_set_active(0);
        }
    }
}
