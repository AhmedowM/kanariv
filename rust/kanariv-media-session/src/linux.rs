//! Linux MPRIS2 (`org.mpris.MediaPlayer2`) D-Bus backend using blocking `zbus`.

use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use zbus::blocking::object_server::InterfaceRef;
use zbus::blocking::Connection;
use zbus::interface;
use zbus::zvariant::{OwnedObjectPath, OwnedValue, Value};

use crate::{EventHandler, MediaEvent, Metadata, PlaybackState, RepeatMode};

#[derive(Default)]
struct SharedState {
    app_name: String,
    metadata: Metadata,
    state: PlaybackState,
    position_secs: f64,
    duration_secs: f64,
    position_stamp: Option<Instant>,
    shuffle: bool,
    repeat: RepeatMode,
    volume: f32,
    muted: bool,
    dirty_seq: u64,
}

impl SharedState {
    fn effective_position_us(&self) -> i64 {
        let mut secs = self.position_secs;
        if self.state == PlaybackState::Playing {
            if let Some(since) = self.position_stamp {
                secs += since.elapsed().as_secs_f64();
                if self.duration_secs > 0.0 && secs > self.duration_secs {
                    secs = self.duration_secs;
                }
            }
        }
        let clamped = if secs.is_finite() && secs > 0.0 {
            secs
        } else {
            0.0
        };
        (clamped * 1_000_000.0) as i64
    }

    fn playback_status_str(&self) -> &'static str {
        match self.state {
            PlaybackState::Playing => "Playing",
            PlaybackState::Paused => "Paused",
            PlaybackState::Stopped => "Stopped",
        }
    }

    fn loop_status_str(&self) -> &'static str {
        match self.repeat {
            RepeatMode::Off => "None",
            RepeatMode::All => "Playlist",
            RepeatMode::One => "Track",
        }
    }

    fn metadata_map(&self) -> HashMap<String, OwnedValue> {
        fn insert_val(map: &mut HashMap<String, OwnedValue>, key: &str, value: Value<'_>) {
            if let Ok(owned) = OwnedValue::try_from(value) {
                map.insert(key.to_string(), owned);
            }
        }

        let mut map = HashMap::new();
        let track_path = if self.metadata.track_id > 0 {
            format!("/org/kanariv/track/{}", self.metadata.track_id)
        } else {
            "/org/mpris/MediaPlayer2/TrackList/NoTrack".to_string()
        };
        if let Ok(path) = OwnedObjectPath::try_from(track_path) {
            insert_val(&mut map, "mpris:trackid", Value::from(path));
        }
        if self.duration_secs > 0.0 {
            let len_us = (self.duration_secs * 1_000_000.0) as i64;
            map.insert("mpris:length".to_string(), OwnedValue::from(len_us));
        }
        if !self.metadata.title.is_empty() {
            insert_val(
                &mut map,
                "xesam:title",
                Value::from(self.metadata.title.as_str()),
            );
        }
        if !self.metadata.artist.is_empty() {
            insert_val(
                &mut map,
                "xesam:artist",
                Value::from(vec![self.metadata.artist.as_str()]),
            );
        }
        if let Some(album) = &self.metadata.album {
            insert_val(&mut map, "xesam:album", Value::from(album.as_str()));
        }
        if let Some(art_path) = &self.metadata.artwork_path {
            if !art_path.is_empty() {
                let uri = if art_path.starts_with("file://") {
                    art_path.clone()
                } else {
                    format!("file://{art_path}")
                };
                insert_val(&mut map, "mpris:artUrl", Value::from(uri));
            }
        }
        map
    }
}

struct RootIface {
    identity: String,
}

#[interface(name = "org.mpris.MediaPlayer2")]
#[allow(clippy::unused_self)]
impl RootIface {
    fn raise(&self) {}

    fn quit(&self) {}

    #[zbus(property)]
    fn can_quit(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn can_raise(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn has_track_list(&self) -> bool {
        false
    }

    #[zbus(property)]
    fn identity(&self) -> String {
        self.identity.clone()
    }

    #[zbus(property)]
    fn supported_uri_schemes(&self) -> Vec<String> {
        vec!["file".to_string()]
    }

    #[zbus(property)]
    fn supported_mime_types(&self) -> Vec<String> {
        vec![
            "audio/mpeg".to_string(),
            "audio/flac".to_string(),
            "audio/ogg".to_string(),
            "audio/mp4".to_string(),
            "audio/wav".to_string(),
        ]
    }
}

struct PlayerIface {
    shared: Arc<Mutex<SharedState>>,
    handler: EventHandler,
}

#[interface(name = "org.mpris.MediaPlayer2.Player")]
#[allow(
    clippy::unused_self,
    clippy::needless_pass_by_value,
    clippy::used_underscore_binding
)]
impl PlayerIface {
    fn next(&self) {
        (self.handler)(MediaEvent::Next);
    }

    fn previous(&self) {
        (self.handler)(MediaEvent::Prev);
    }

    fn pause(&self) {
        (self.handler)(MediaEvent::Pause);
    }

    fn play_pause(&self) {
        let playing = self
            .shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .state
            == PlaybackState::Playing;
        (self.handler)(if playing {
            MediaEvent::Pause
        } else {
            MediaEvent::Play
        });
    }

    fn stop(&self) {
        (self.handler)(MediaEvent::Stop);
    }

    fn play(&self) {
        (self.handler)(MediaEvent::Play);
    }

    fn seek(&self, offset_us: i64) {
        (self.handler)(MediaEvent::SeekBy(offset_us as f64 / 1_000_000.0));
    }

    fn set_position(&self, track_id: OwnedObjectPath, position_us: i64) {
        let _ = track_id;
        if position_us >= 0 {
            (self.handler)(MediaEvent::SeekTo(position_us as f64 / 1_000_000.0));
        }
    }

    #[zbus(property)]
    fn playback_status(&self) -> String {
        self.shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .playback_status_str()
            .to_string()
    }

    #[zbus(property)]
    fn loop_status(&self) -> String {
        self.shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .loop_status_str()
            .to_string()
    }

    #[zbus(property)]
    fn set_loop_status(&self, value: &str) {
        let mode = match value {
            "Track" => RepeatMode::One,
            "Playlist" => RepeatMode::All,
            _ => RepeatMode::Off,
        };
        (self.handler)(MediaEvent::SetRepeat(mode));
    }

    #[zbus(property)]
    fn shuffle(&self) -> bool {
        self.shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .shuffle
    }

    #[zbus(property)]
    fn set_shuffle(&self, value: bool) {
        (self.handler)(MediaEvent::SetShuffle(value));
    }

    #[zbus(property)]
    fn metadata(&self) -> HashMap<String, OwnedValue> {
        self.shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .metadata_map()
    }

    #[zbus(property)]
    fn volume(&self) -> f64 {
        let guard = self
            .shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        if guard.muted {
            0.0
        } else {
            f64::from(guard.volume)
        }
    }

    #[zbus(property)]
    fn set_volume(&self, value: f64) {
        let level = value.clamp(0.0, 1.0) as f32;
        (self.handler)(MediaEvent::SetVolume {
            level,
            muted: level == 0.0,
        });
    }

    #[zbus(property)]
    fn position(&self) -> i64 {
        self.shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .effective_position_us()
    }

    #[zbus(property)]
    fn minimum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn maximum_rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn rate(&self) -> f64 {
        1.0
    }

    #[zbus(property)]
    fn set_rate(&self, value: f64) {
        let _ = value;
    }

    #[zbus(property)]
    fn can_go_next(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_go_previous(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_play(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_pause(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_seek(&self) -> bool {
        true
    }

    #[zbus(property)]
    fn can_control(&self) -> bool {
        true
    }
}

pub(crate) struct Backend {
    shared: Arc<Mutex<SharedState>>,
    cv: Arc<Condvar>,
    stop: Arc<AtomicBool>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl Backend {
    pub(crate) fn start(app_name: &str, handler: EventHandler) -> Result<Self, String> {
        let shared = Arc::new(Mutex::new(SharedState {
            app_name: app_name.to_string(),
            ..SharedState::default()
        }));
        let cv = Arc::new(Condvar::new());
        let stop = Arc::new(AtomicBool::new(false));
        let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel::<Result<(), String>>(1);

        let t_shared = Arc::clone(&shared);
        let t_cv = Arc::clone(&cv);
        let t_stop = Arc::clone(&stop);
        let handle = thread::Builder::new()
            .name("kanariv-mpris".to_string())
            .spawn(move || run_mpris(&t_shared, &t_cv, &t_stop, handler, &ready_tx))
            .map_err(|err| format!("spawn MPRIS thread: {err}"))?;

        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                shared,
                cv,
                stop,
                thread: Mutex::new(Some(handle)),
            }),
            Ok(Err(err)) => {
                let _ = handle.join();
                Err(err)
            }
            Err(_) => {
                let _ = handle.join();
                Err("MPRIS initialization aborted".to_string())
            }
        }
    }

    fn bump(&self, update: impl FnOnce(&mut SharedState)) {
        let mut guard = self
            .shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        update(&mut guard);
        guard.dirty_seq += 1;
        self.cv.notify_all();
    }

    pub(crate) fn set_metadata(&self, metadata: Metadata) {
        self.bump(|s| s.metadata = metadata);
    }

    pub(crate) fn set_playback_state(
        &self,
        state: PlaybackState,
        position_secs: f64,
        duration_secs: f64,
    ) {
        self.bump(|s| {
            s.state = state;
            s.position_secs = position_secs;
            s.duration_secs = duration_secs;
            s.position_stamp = Some(Instant::now());
        });
    }

    pub(crate) fn set_playback_mode(&self, shuffle: bool, repeat: RepeatMode) {
        self.bump(|s| {
            s.shuffle = shuffle;
            s.repeat = repeat;
        });
    }

    pub(crate) fn set_volume(&self, volume: f32, muted: bool) {
        self.bump(|s| {
            s.volume = volume;
            s.muted = muted;
        });
    }

    pub(crate) fn shutdown(&self) {
        self.stop.store(true, Ordering::Release);
        self.cv.notify_all();
        if let Some(handle) = self
            .thread
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .take()
        {
            let _ = handle.join();
        }
    }
}

fn run_mpris(
    shared: &Arc<Mutex<SharedState>>,
    cv: &Arc<Condvar>,
    stop: &Arc<AtomicBool>,
    handler: EventHandler,
    ready: &std::sync::mpsc::SyncSender<Result<(), String>>,
) {
    let conn = match Connection::session() {
        Ok(c) => c,
        Err(err) => {
            let _ = ready.send(Err(format!("D-Bus session connect failed: {err}")));
            return;
        }
    };
    let identity = shared
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .app_name
        .clone();
    let root = RootIface {
        identity: if identity.is_empty() {
            "kanariv".to_string()
        } else {
            identity
        },
    };
    let player = PlayerIface {
        shared: Arc::clone(shared),
        handler,
    };
    if let Err(err) = conn
        .object_server()
        .at("/org/mpris/MediaPlayer2", root)
        .and_then(|_| conn.object_server().at("/org/mpris/MediaPlayer2", player))
    {
        let _ = ready.send(Err(format!("D-Bus object export failed: {err}")));
        return;
    }

    let base_name = "org.mpris.MediaPlayer2.kanariv";
    if conn.request_name(base_name).is_err() {
        let fallback = format!("{base_name}.instance{}", std::process::id());
        if let Err(err) = conn.request_name(fallback.as_str()) {
            let _ = ready.send(Err(format!("D-Bus request_name failed: {err}")));
            return;
        }
    }
    let _ = ready.send(Ok(()));

    let iface_ref: Option<InterfaceRef<PlayerIface>> = conn
        .object_server()
        .interface("/org/mpris/MediaPlayer2")
        .ok();
    let mut seen_seq = 0_u64;

    loop {
        let mut guard = shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner);
        while !stop.load(Ordering::Acquire) && guard.dirty_seq == seen_seq {
            let (next, _) = cv
                .wait_timeout(guard, Duration::from_millis(250))
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            guard = next;
        }
        if stop.load(Ordering::Acquire) {
            break;
        }
        seen_seq = guard.dirty_seq;
        drop(guard);

        if let Some(iref) = &iface_ref {
            let ctxt = iref.signal_emitter();
            let iface = iref.get();
            zbus::block_on(async {
                let _ = iface.playback_status_changed(ctxt).await;
                let _ = iface.loop_status_changed(ctxt).await;
                let _ = iface.shuffle_changed(ctxt).await;
                let _ = iface.metadata_changed(ctxt).await;
                let _ = iface.volume_changed(ctxt).await;
            });
        }
    }
}
