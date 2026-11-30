//! macOS `MPNowPlayingInfoCenter` and `MPRemoteCommandCenter` backend.

#![allow(unsafe_code)]

use std::sync::{Arc, Mutex};

use block2::RcBlock;
use objc2::rc::Retained;
use objc2::runtime::{AnyObject, ProtocolObject};
use objc2_foundation::{NSMutableDictionary, NSNumber, NSString};
use objc2_media_player::{
    MPChangePlaybackPositionCommandEvent, MPChangeRepeatModeCommandEvent,
    MPChangeShuffleModeCommandEvent, MPMediaItemPropertyAlbumTitle, MPMediaItemPropertyArtist,
    MPMediaItemPropertyPlaybackDuration, MPMediaItemPropertyTitle, MPNowPlayingInfoCenter,
    MPNowPlayingInfoPropertyElapsedPlaybackTime, MPNowPlayingInfoPropertyPlaybackRate,
    MPNowPlayingPlaybackState, MPRemoteCommandCenter, MPRemoteCommandEvent,
    MPRemoteCommandHandlerStatus, MPRepeatType, MPShuffleType,
};

use crate::{EventHandler, MediaEvent, Metadata, PlaybackState, RepeatMode};

struct State {
    metadata: Metadata,
    state: PlaybackState,
    position_secs: f64,
    duration_secs: f64,
}

pub(crate) struct Backend {
    state: Mutex<State>,
    tokens: Mutex<Vec<Retained<AnyObject>>>,
}

// SAFETY: `state` and `tokens` are Mutex-guarded (`tokens` are only retained
// until `shutdown`/drop), and `MPNowPlayingInfoCenter`/`MPRemoteCommandCenter`
// are thread-safe MediaPlayer singletons.
unsafe impl Send for Backend {}
unsafe impl Sync for Backend {}

impl Backend {
    #[allow(clippy::unnecessary_wraps, clippy::too_many_lines)]
    pub(crate) fn start(_app_name: &str, handler: EventHandler) -> Result<Self, String> {
        let mut tokens = Vec::new();
        unsafe {
            let center = MPRemoteCommandCenter::sharedCommandCenter();

            let h = Arc::clone(&handler);
            let b_play = RcBlock::new(move |_: std::ptr::NonNull<MPRemoteCommandEvent>| {
                (h)(MediaEvent::Play);
                MPRemoteCommandHandlerStatus::Success
            });
            center.playCommand().setEnabled(true);
            tokens.push(center.playCommand().addTargetWithHandler(&b_play));

            let h = Arc::clone(&handler);
            let b_pause = RcBlock::new(move |_: std::ptr::NonNull<MPRemoteCommandEvent>| {
                (h)(MediaEvent::Pause);
                MPRemoteCommandHandlerStatus::Success
            });
            center.pauseCommand().setEnabled(true);
            tokens.push(center.pauseCommand().addTargetWithHandler(&b_pause));

            let h = Arc::clone(&handler);
            let b_stop = RcBlock::new(move |_: std::ptr::NonNull<MPRemoteCommandEvent>| {
                (h)(MediaEvent::Stop);
                MPRemoteCommandHandlerStatus::Success
            });
            center.stopCommand().setEnabled(true);
            tokens.push(center.stopCommand().addTargetWithHandler(&b_stop));

            let h = Arc::clone(&handler);
            let b_next = RcBlock::new(move |_: std::ptr::NonNull<MPRemoteCommandEvent>| {
                (h)(MediaEvent::Next);
                MPRemoteCommandHandlerStatus::Success
            });
            center.nextTrackCommand().setEnabled(true);
            tokens.push(center.nextTrackCommand().addTargetWithHandler(&b_next));

            let h = Arc::clone(&handler);
            let b_prev = RcBlock::new(move |_: std::ptr::NonNull<MPRemoteCommandEvent>| {
                (h)(MediaEvent::Prev);
                MPRemoteCommandHandlerStatus::Success
            });
            center.previousTrackCommand().setEnabled(true);
            tokens.push(center.previousTrackCommand().addTargetWithHandler(&b_prev));

            let h = Arc::clone(&handler);
            let b_seek = RcBlock::new(move |ev: std::ptr::NonNull<MPRemoteCommandEvent>| {
                let pos_ev = &*(ev.as_ptr().cast::<MPChangePlaybackPositionCommandEvent>());
                (h)(MediaEvent::SeekTo(pos_ev.positionTime()));
                MPRemoteCommandHandlerStatus::Success
            });
            center.changePlaybackPositionCommand().setEnabled(true);
            tokens.push(
                center
                    .changePlaybackPositionCommand()
                    .addTargetWithHandler(&b_seek),
            );

            let h = Arc::clone(&handler);
            let b_rep = RcBlock::new(move |ev: std::ptr::NonNull<MPRemoteCommandEvent>| {
                let rep_ev = &*(ev.as_ptr().cast::<MPChangeRepeatModeCommandEvent>());
                let mode = match rep_ev.repeatType() {
                    MPRepeatType::One => RepeatMode::One,
                    MPRepeatType::All => RepeatMode::All,
                    _ => RepeatMode::Off,
                };
                (h)(MediaEvent::SetRepeat(mode));
                MPRemoteCommandHandlerStatus::Success
            });
            center.changeRepeatModeCommand().setEnabled(true);
            tokens.push(
                center
                    .changeRepeatModeCommand()
                    .addTargetWithHandler(&b_rep),
            );

            let h = Arc::clone(&handler);
            let b_shuf = RcBlock::new(move |ev: std::ptr::NonNull<MPRemoteCommandEvent>| {
                let shuf_ev = &*(ev.as_ptr().cast::<MPChangeShuffleModeCommandEvent>());
                let enabled = shuf_ev.shuffleType() != MPShuffleType::Off;
                (h)(MediaEvent::SetShuffle(enabled));
                MPRemoteCommandHandlerStatus::Success
            });
            center.changeShuffleModeCommand().setEnabled(true);
            tokens.push(
                center
                    .changeShuffleModeCommand()
                    .addTargetWithHandler(&b_shuf),
            );
        }

        Ok(Self {
            state: Mutex::new(State {
                metadata: Metadata::default(),
                state: PlaybackState::Stopped,
                position_secs: 0.0,
                duration_secs: 0.0,
            }),
            tokens: Mutex::new(tokens),
        })
    }

    fn publish(&self) {
        let guard = self
            .state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        unsafe {
            let center = MPNowPlayingInfoCenter::defaultCenter();
            let info: Retained<NSMutableDictionary<NSString, AnyObject>> =
                NSMutableDictionary::new();
            let title = NSString::from_str(&guard.metadata.title);
            info.setObject_forKey(&*title, ProtocolObject::from_ref(MPMediaItemPropertyTitle));
            let artist = NSString::from_str(&guard.metadata.artist);
            info.setObject_forKey(
                &*artist,
                ProtocolObject::from_ref(MPMediaItemPropertyArtist),
            );
            if let Some(album) = &guard.metadata.album {
                let ns_album = NSString::from_str(album);
                info.setObject_forKey(
                    &*ns_album,
                    ProtocolObject::from_ref(MPMediaItemPropertyAlbumTitle),
                );
            }
            if guard.duration_secs > 0.0 {
                let dur = NSNumber::new_f64(guard.duration_secs);
                info.setObject_forKey(
                    &*dur,
                    ProtocolObject::from_ref(MPMediaItemPropertyPlaybackDuration),
                );
            }
            let elapsed = NSNumber::new_f64(guard.position_secs.max(0.0));
            info.setObject_forKey(
                &*elapsed,
                ProtocolObject::from_ref(MPNowPlayingInfoPropertyElapsedPlaybackTime),
            );
            let rate = NSNumber::new_f64(if guard.state == PlaybackState::Playing {
                1.0
            } else {
                0.0
            });
            info.setObject_forKey(
                &*rate,
                ProtocolObject::from_ref(MPNowPlayingInfoPropertyPlaybackRate),
            );
            let _ = &guard.metadata.artwork_bytes as &Option<Vec<u8>>;
            center.setNowPlayingInfo(Some(&*Retained::cast_unchecked(info)));
            center.setPlaybackState(match guard.state {
                PlaybackState::Playing => MPNowPlayingPlaybackState::Playing,
                PlaybackState::Paused => MPNowPlayingPlaybackState::Paused,
                PlaybackState::Stopped => MPNowPlayingPlaybackState::Stopped,
            });
        }
    }

    pub(crate) fn set_metadata(&self, metadata: Metadata) {
        self.state
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .metadata = metadata;
        self.publish();
    }

    pub(crate) fn set_playback_state(
        &self,
        state: PlaybackState,
        position_secs: f64,
        duration_secs: f64,
    ) {
        {
            let mut guard = self
                .state
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            guard.state = state;
            guard.position_secs = position_secs;
            guard.duration_secs = duration_secs;
        }
        self.publish();
    }

    #[allow(clippy::unused_self)]
    pub(crate) fn set_playback_mode(&self, _shuffle: bool, _repeat: RepeatMode) {}

    #[allow(clippy::unused_self)]
    pub(crate) fn set_volume(&self, _volume: f32, _muted: bool) {}

    pub(crate) fn shutdown(&self) {
        let mut tokens = self
            .tokens
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if tokens.is_empty() {
            return;
        }
        tokens.clear();
        unsafe {
            let center = MPNowPlayingInfoCenter::defaultCenter();
            center.setNowPlayingInfo(None);
            center.setPlaybackState(MPNowPlayingPlaybackState::Stopped);
        }
    }
}
