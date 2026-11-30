//! Background worker bridging [`Daemon`] state changes and OS [`MediaSession`].

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Weak};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use kanariv_db::TrackRow;
use kanariv_ipc::model::{PlaybackState as IpcState, RepeatMode as IpcRepeat};
use kanariv_ipc::{Command, Service};
use kanariv_media_session::{
    ArtCache, ArtCacheEntry, MediaEvent, MediaSession, Metadata, PlaybackState, RepeatMode,
};

use crate::reads::mime_type_from_path;
use crate::Daemon;

const POLL_PLAYING: Duration = Duration::from_millis(250);
const POLL_IDLE: Duration = Duration::from_millis(500);

pub(crate) struct MediaSessionWorker {
    daemon: Arc<Daemon>,
    session: Arc<MediaSession>,
    stop: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl MediaSessionWorker {
    pub(crate) fn start(daemon: Arc<Daemon>) -> Option<Self> {
        let weak: Weak<Daemon> = Arc::downgrade(&daemon);
        let handler = Arc::new(move |event: MediaEvent| {
            let Some(daemon) = weak.upgrade() else {
                return;
            };
            dispatch_media_event(&daemon, event);
        });

        let session = match MediaSession::start("kanariv", handler) {
            Ok(session) => Arc::new(session),
            Err(err) => {
                daemon
                    .log()
                    .info(&format!("media session unavailable: {err}"));
                return None;
            }
        };

        let stop = Arc::new(AtomicBool::new(false));
        let worker_daemon = Arc::clone(&daemon);
        let worker_session = Arc::clone(&session);
        let worker_stop = Arc::clone(&stop);
        let handle = match thread::Builder::new()
            .name("kanariv-media-session".to_string())
            .spawn(move || worker_loop(&worker_daemon, &worker_session, &worker_stop))
        {
            Ok(handle) => handle,
            Err(err) => {
                daemon
                    .log()
                    .warn(&format!("media session worker spawn failed: {err}"));
                session.shutdown();
                return None;
            }
        };

        Some(Self {
            daemon,
            session,
            stop,
            handle: Some(handle),
        })
    }

    pub(crate) fn stop(mut self) {
        self.stop.store(true, Ordering::Release);
        self.daemon.state().changed.notify_all();
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
        self.session.shutdown();
    }
}

fn dispatch_media_event(daemon: &Daemon, event: MediaEvent) {
    let command = match event {
        MediaEvent::Play => Command::Play,
        MediaEvent::Pause => Command::Pause,
        MediaEvent::Stop => Command::Stop,
        MediaEvent::Next => Command::Next,
        MediaEvent::Prev => Command::Prev,
        MediaEvent::SeekBy(delta) => Command::SeekBy { delta },
        MediaEvent::SeekTo(seconds) => Command::Seek { seconds },
        MediaEvent::SetRepeat(mode) => Command::QueueRepeat {
            mode: Some(match mode {
                RepeatMode::Off => IpcRepeat::Off,
                RepeatMode::All => IpcRepeat::All,
                RepeatMode::One => IpcRepeat::One,
            }),
        },
        MediaEvent::SetShuffle(on) => Command::QueueShuffle { on: Some(on) },
        MediaEvent::SetVolume { level, muted } => Command::VolumeSet {
            level: Some(level.clamp(0.0, 1.0) * 100.0),
            mute: Some(muted),
            delta_pct: None,
        },
    };
    let _ = daemon.dispatch(&command);
}

#[derive(Default)]
struct PublishedSnapshot {
    initialized: bool,
    track_id: i64,
    title: String,
    artist: String,
    album: String,
    cover_art_path: String,
    state: PlaybackState,
    duration_secs: f64,
    position_secs: f64,
    position_stamp: Option<Instant>,
    shuffle: bool,
    repeat: RepeatMode,
    volume: f32,
    muted: bool,
}

impl PublishedSnapshot {
    fn expected_position(&self) -> f64 {
        if self.state != PlaybackState::Playing {
            return self.position_secs;
        }
        let elapsed = self
            .position_stamp
            .map_or(0.0, |since| since.elapsed().as_secs_f64());
        let raw = self.position_secs + elapsed;
        if self.duration_secs > 0.0 {
            raw.min(self.duration_secs)
        } else {
            raw
        }
    }
}

fn worker_loop(daemon: &Daemon, session: &MediaSession, stop: &AtomicBool) {
    let mut cache = ArtCache::default();
    let mut published = PublishedSnapshot::default();
    let mut last_seq = u64::MAX;

    loop {
        if stop.load(Ordering::Acquire) || daemon.state().shutting_down.load(Ordering::Acquire) {
            break;
        }

        let is_playing = publish_once(daemon, session, &mut cache, &mut published);
        let budget = if is_playing { POLL_PLAYING } else { POLL_IDLE };
        let current_seq = daemon.state().sequence.load(Ordering::Acquire);
        if current_seq == last_seq {
            let guard = daemon
                .state()
                .playback
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            if !stop.load(Ordering::Acquire)
                && daemon.state().sequence.load(Ordering::Acquire) == current_seq
            {
                let _ = daemon
                    .state()
                    .changed
                    .wait_timeout(guard, budget)
                    .unwrap_or_else(std::sync::PoisonError::into_inner);
            }
        } else {
            last_seq = current_seq;
        }
    }
}

fn publish_once(
    daemon: &Daemon,
    session: &MediaSession,
    cache: &mut ArtCache,
    published: &mut PublishedSnapshot,
) -> bool {
    daemon.sync_playback();
    let playback = daemon.state().snapshot();
    let state = map_state(playback.state);
    let repeat = map_repeat(playback.repeat);
    let pos = playback.position();
    let muted = playback.muted();

    let track_row = if playback.track_id == 0 {
        None
    } else {
        daemon
            .store()
            .ok()
            .and_then(|store| store.get_track(playback.track_id).ok())
    };
    let duration = track_row
        .as_ref()
        .map_or(playback.duration, |row| row.duration.max(playback.duration));

    if let Some(row) = track_row.as_ref() {
        let md_changed = !published.initialized
            || published.track_id != row.id
            || published.title != row.title
            || published.artist != row.artist
            || published.album != row.album
            || published.cover_art_path != row.cover_art_path;
        if md_changed {
            let art = artwork_for(row, cache);
            let artwork_path = (!row.cover_art_path.is_empty()).then(|| row.cover_art_path.clone());
            session.set_metadata(Metadata {
                title: row.title.clone(),
                artist: row.artist.clone(),
                album: (!row.album.is_empty()).then(|| row.album.clone()),
                artwork_bytes: art.as_ref().and_then(|entry| entry.bytes.clone()),
                artwork_mime: art.map_or_else(String::new, |entry| entry.mime),
                artwork_path,
                track_id: row.id,
            });
            published.track_id = row.id;
            published.title.clone_from(&row.title);
            published.artist.clone_from(&row.artist);
            published.album.clone_from(&row.album);
            published.cover_art_path.clone_from(&row.cover_art_path);
        }
    }

    let timeline_jump = (pos - published.expected_position()).abs() > 0.75;
    let state_changed = !published.initialized
        || published.state != state
        || (published.duration_secs - duration).abs() > 0.05
        || timeline_jump
        || (state != PlaybackState::Playing && (published.position_secs - pos).abs() > 0.1);
    if state_changed {
        session.set_playback_state(state, pos, duration);
        published.state = state;
        published.duration_secs = duration;
        published.position_secs = pos;
        published.position_stamp = Some(Instant::now());
    }

    if !published.initialized || published.shuffle != playback.shuffle || published.repeat != repeat
    {
        session.set_playback_mode(playback.shuffle, repeat);
        published.shuffle = playback.shuffle;
        published.repeat = repeat;
    }

    if !published.initialized
        || (published.volume - playback.volume).abs() > f32::EPSILON
        || published.muted != muted
    {
        session.set_volume(playback.volume, muted);
        published.volume = playback.volume;
        published.muted = muted;
    }

    published.initialized = true;
    state == PlaybackState::Playing
}

fn artwork_for(track: &TrackRow, cache: &mut ArtCache) -> Option<ArtCacheEntry> {
    let (source, embedded) = if !track.cover_art_path.is_empty() {
        (PathBuf::from(&track.cover_art_path), false)
    } else if !track.path.is_empty() {
        (PathBuf::from(&track.path), true)
    } else {
        return None;
    };

    let meta = fs::metadata(&source).ok()?;
    let mtime = meta.modified().ok()?;
    let size = meta.len();

    if let Some(hit) = cache.get(track.id, &source, mtime, size) {
        return hit.bytes.is_some().then_some(hit);
    }

    let entry = if embedded {
        kanariv_tag::read_cover(Path::new(&track.path)).map_or(
            ArtCacheEntry {
                bytes: None,
                mime: String::new(),
            },
            |art| ArtCacheEntry {
                bytes: (!art.data.is_empty()).then_some(art.data),
                mime: art.mime,
            },
        )
    } else {
        let bytes = fs::read(&source).ok().filter(|buf| !buf.is_empty());
        let content_type = if bytes.is_some() {
            mime_type_from_path(&source.to_string_lossy()).to_string()
        } else {
            String::new()
        };
        ArtCacheEntry {
            bytes,
            mime: content_type,
        }
    };

    let has_bytes = entry.bytes.is_some();
    cache.put(track.id, source, mtime, size, entry.clone());
    has_bytes.then_some(entry)
}

const fn map_state(state: IpcState) -> PlaybackState {
    match state {
        IpcState::Playing => PlaybackState::Playing,
        IpcState::Paused => PlaybackState::Paused,
        IpcState::Stopped | IpcState::Ready | IpcState::Error | IpcState::Unknown => {
            PlaybackState::Stopped
        }
    }
}

const fn map_repeat(mode: IpcRepeat) -> RepeatMode {
    match mode {
        IpcRepeat::All => RepeatMode::All,
        IpcRepeat::One => RepeatMode::One,
        IpcRepeat::Off | IpcRepeat::Unknown => RepeatMode::Off,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{CoreMode, Options};

    #[test]
    fn dispatch_media_event_routes_commands_through_daemon() {
        let dir = std::env::temp_dir().join(format!("kanariv-ms-route-{}", std::process::id()));
        let options = Options {
            db_path: dir.join("lib.db"),
            socket_path: String::new(),
            pid_path: dir.join("p.pid"),
            lock_path: dir.join("p.lock"),
            config_path: dir.join("config.json"),
            version: "test".to_string(),
            repeat_default: IpcRepeat::Off,
            core: CoreMode::Off,
            log_level: 0,
        };
        let daemon = Daemon::new(options, None);
        dispatch_media_event(&daemon, MediaEvent::Play);
        dispatch_media_event(&daemon, MediaEvent::SetRepeat(RepeatMode::All));
        dispatch_media_event(
            &daemon,
            MediaEvent::SetVolume {
                level: 0.5,
                muted: false,
            },
        );
    }
}
