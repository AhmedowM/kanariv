//! Windows SMTC (`SystemMediaTransportControls`) + media-key backend.
//!
//! Spawns a dedicated STA thread owning a hidden top-level `WS_OVERLAPPED` window so
//! `ISystemMediaTransportControlsInterop::GetForWindow` succeeds and hardware media keys /
//! timeline timers are pumped cleanly off the service dispatch path.

#![allow(unsafe_code)]

use std::ffi::c_void;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Instant;

use windows::core::{factory, w, HSTRING};
use windows::Foundation::{TimeSpan, TypedEventHandler};
use windows::Media::{
    AutoRepeatModeChangeRequestedEventArgs, MediaPlaybackAutoRepeatMode, MediaPlaybackStatus,
    MediaPlaybackType, PlaybackPositionChangeRequestedEventArgs,
    ShuffleEnabledChangeRequestedEventArgs, SystemMediaTransportControls,
    SystemMediaTransportControlsButton, SystemMediaTransportControlsButtonPressedEventArgs,
    SystemMediaTransportControlsTimelineProperties,
};
use windows::Storage::Streams::{
    DataWriter, InMemoryRandomAccessStream, RandomAccessStreamReference,
};
use windows::Win32::Foundation::{HWND, LPARAM, LRESULT, WPARAM};
use windows::Win32::System::Com::{CoInitializeEx, CoUninitialize, COINIT_APARTMENTTHREADED};
use windows::Win32::System::LibraryLoader::GetModuleHandleW;
use windows::Win32::System::WinRT::ISystemMediaTransportControlsInterop;
use windows::Win32::UI::Input::KeyboardAndMouse::{
    RegisterHotKey, UnregisterHotKey, HOT_KEY_MODIFIERS, VK_MEDIA_NEXT_TRACK, VK_MEDIA_PLAY_PAUSE,
    VK_MEDIA_PREV_TRACK, VK_MEDIA_STOP,
};
use windows::Win32::UI::WindowsAndMessaging::{
    CreateWindowExW, DefWindowProcW, DestroyWindow, DispatchMessageW, GetMessageW,
    GetWindowLongPtrW, KillTimer, PostMessageW, RegisterClassW, SetTimer, SetWindowLongPtrW,
    TranslateMessage, UnregisterClassW, CREATESTRUCTW, CW_USEDEFAULT, GWLP_USERDATA, HWND_DESKTOP,
    MSG, WINDOW_EX_STYLE, WM_APP, WM_HOTKEY, WM_NCCREATE, WM_QUIT, WM_TIMER, WNDCLASSW,
    WS_OVERLAPPED,
};

use crate::{EventHandler, MediaEvent, Metadata, PlaybackState, RepeatMode};

const WM_UPDATE_SMTC: u32 = WM_APP + 1;
const TIMELINE_TIMER_ID: usize = 1;
const TIMELINE_INTERVAL_MS: u32 = 1000;

const HOTKEY_PLAY_PAUSE: i32 = 1;
const HOTKEY_STOP: i32 = 2;
const HOTKEY_NEXT: i32 = 3;
const HOTKEY_PREV: i32 = 4;

#[derive(Default)]
struct SharedState {
    metadata: Metadata,
    metadata_dirty: bool,
    artwork_dirty: bool,
    state: PlaybackState,
    position_secs: f64,
    duration_secs: f64,
    position_stamp: Option<Instant>,
    shuffle: bool,
    repeat: RepeatMode,
    hwnd: isize,
}

pub(crate) struct Backend {
    shared: Arc<Mutex<SharedState>>,
    stop: Arc<AtomicBool>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl Backend {
    pub(crate) fn start(_app_name: &str, handler: EventHandler) -> Result<Self, String> {
        let shared = Arc::new(Mutex::new(SharedState::default()));
        let stop = Arc::new(AtomicBool::new(false));
        let (ready_tx, ready_rx) = std::sync::mpsc::sync_channel::<Result<(), String>>(1);

        let thread_shared = Arc::clone(&shared);
        let thread_stop = Arc::clone(&stop);
        let handle = thread::Builder::new()
            .name("kanariv-smtc".to_string())
            .spawn(move || {
                let mut ready = Some(ready_tx);
                run_thread(&thread_shared, &thread_stop, &handler, &mut ready);
                if let Some(tx) = ready.take() {
                    let _ = tx.send(Err("SMTC thread exited unexpectedly".to_string()));
                }
            })
            .map_err(|err| format!("spawn SMTC thread: {err}"))?;

        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Self {
                shared,
                stop,
                thread: Mutex::new(Some(handle)),
            }),
            Ok(Err(err)) => {
                let _ = handle.join();
                Err(err)
            }
            Err(_) => {
                let _ = handle.join();
                Err("SMTC initialization aborted".to_string())
            }
        }
    }

    pub(crate) fn set_metadata(&self, metadata: Metadata) {
        let hwnd = {
            let mut guard = self
                .shared
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            let artwork_changed = guard.metadata.track_id != metadata.track_id
                || guard.metadata.artwork_bytes != metadata.artwork_bytes
                || guard.metadata.artwork_mime != metadata.artwork_mime;
            guard.metadata = metadata;
            guard.metadata_dirty = true;
            if artwork_changed {
                guard.artwork_dirty = true;
            }
            guard.hwnd
        };
        post_update(hwnd);
    }

    pub(crate) fn set_playback_state(
        &self,
        state: PlaybackState,
        position_secs: f64,
        duration_secs: f64,
    ) {
        let hwnd = {
            let mut guard = self
                .shared
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            guard.state = state;
            guard.position_secs = position_secs;
            guard.duration_secs = duration_secs;
            guard.position_stamp = Some(Instant::now());
            guard.hwnd
        };
        post_update(hwnd);
    }

    pub(crate) fn set_playback_mode(&self, shuffle: bool, repeat: RepeatMode) {
        let hwnd = {
            let mut guard = self
                .shared
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            guard.shuffle = shuffle;
            guard.repeat = repeat;
            guard.hwnd
        };
        post_update(hwnd);
    }

    #[allow(clippy::unused_self)]
    pub(crate) fn set_volume(&self, _volume: f32, _muted: bool) {
        // Windows SMTC does not own an app-level volume slider.
    }

    pub(crate) fn shutdown(&self) {
        if self.stop.swap(true, Ordering::AcqRel) {
            if let Some(handle) = self
                .thread
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner)
                .take()
            {
                let _ = handle.join();
            }
            return;
        }
        let hwnd = self
            .shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .hwnd;
        if hwnd != 0 {
            unsafe {
                let _ = PostMessageW(
                    Some(HWND(hwnd as *mut c_void)),
                    WM_QUIT,
                    WPARAM(0),
                    LPARAM(0),
                );
            }
        }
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

fn post_update(hwnd: isize) {
    if hwnd != 0 {
        unsafe {
            let _ = PostMessageW(
                Some(HWND(hwnd as *mut c_void)),
                WM_UPDATE_SMTC,
                WPARAM(0),
                LPARAM(0),
            );
        }
    }
}

struct SmtcTokens {
    btn: i64,
    rep: i64,
    shuf: i64,
    pos: i64,
}

struct WindowContext {
    shared: Arc<Mutex<SharedState>>,
    handler: EventHandler,
    smtc: Option<SystemMediaTransportControls>,
    tokens: Option<SmtcTokens>,
    cached_thumbnail: Option<RandomAccessStreamReference>,
    artwork_cache_key: Option<(i64, usize)>,
}

impl WindowContext {
    fn release_smtc(&mut self) {
        if let (Some(smtc), Some(t)) = (self.smtc.take(), self.tokens.take()) {
            let _ = smtc.RemoveButtonPressed(t.btn);
            let _ = smtc.RemoveAutoRepeatModeChangeRequested(t.rep);
            let _ = smtc.RemoveShuffleEnabledChangeRequested(t.shuf);
            let _ = smtc.RemovePlaybackPositionChangeRequested(t.pos);
            let _ = smtc.SetIsEnabled(false);
        }
        self.cached_thumbnail = None;
        self.artwork_cache_key = None;
    }

    fn handle_hotkey(&self, id: i32) {
        let playing = self
            .shared
            .lock()
            .unwrap_or_else(std::sync::PoisonError::into_inner)
            .state
            == PlaybackState::Playing;
        let event = match id {
            HOTKEY_PLAY_PAUSE => {
                if playing {
                    MediaEvent::Pause
                } else {
                    MediaEvent::Play
                }
            }
            HOTKEY_STOP => MediaEvent::Stop,
            HOTKEY_NEXT => MediaEvent::Next,
            HOTKEY_PREV => MediaEvent::Prev,
            _ => return,
        };
        (self.handler)(event);
    }

    fn update_timeline(&self) {
        let Some(smtc) = &self.smtc else {
            return;
        };
        let (state, position, duration, stamp) = {
            let guard = self
                .shared
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            (
                guard.state,
                guard.position_secs,
                guard.duration_secs,
                guard.position_stamp,
            )
        };
        publish_timeline(smtc, state, position, duration, stamp);
    }

    fn publish(&mut self) {
        let Some(smtc) = &self.smtc else {
            return;
        };
        let (
            metadata,
            metadata_dirty,
            artwork_dirty,
            state,
            position,
            duration,
            stamp,
            shuffle,
            repeat,
        ) = {
            let mut guard = self
                .shared
                .lock()
                .unwrap_or_else(std::sync::PoisonError::into_inner);
            let md = guard.metadata.clone();
            let md_dirty = guard.metadata_dirty;
            let art_dirty = guard.artwork_dirty;
            guard.metadata_dirty = false;
            guard.artwork_dirty = false;
            (
                md,
                md_dirty,
                art_dirty,
                guard.state,
                guard.position_secs,
                guard.duration_secs,
                guard.position_stamp,
                guard.shuffle,
                guard.repeat,
            )
        };

        let status = match state {
            PlaybackState::Playing => MediaPlaybackStatus::Playing,
            PlaybackState::Paused => MediaPlaybackStatus::Paused,
            PlaybackState::Stopped => MediaPlaybackStatus::Stopped,
        };
        let _ = smtc.SetPlaybackStatus(status);

        let repeat_mode = match repeat {
            RepeatMode::One => MediaPlaybackAutoRepeatMode::Track,
            RepeatMode::All => MediaPlaybackAutoRepeatMode::List,
            RepeatMode::Off => MediaPlaybackAutoRepeatMode::None,
        };
        let _ = smtc.SetAutoRepeatMode(repeat_mode);
        let _ = smtc.SetShuffleEnabled(shuffle);

        publish_timeline(smtc, state, position, duration, stamp);

        if !metadata_dirty && !artwork_dirty {
            return;
        }

        let Ok(updater) = smtc.DisplayUpdater() else {
            return;
        };
        let _ = updater.ClearAll();
        let _ = updater.SetType(MediaPlaybackType::Music);
        if let Ok(props) = updater.MusicProperties() {
            let _ = props.SetTitle(&HSTRING::from(metadata.title.as_str()));
            let _ = props.SetArtist(&HSTRING::from(metadata.artist.as_str()));
            if let Some(album) = &metadata.album {
                let _ = props.SetAlbumTitle(&HSTRING::from(album.as_str()));
            }
            if metadata.track_id > 0 {
                let _ = props.SetTrackNumber(metadata.track_id as u32);
            }
        }

        if artwork_dirty {
            self.artwork_cache_key = None;
            self.cached_thumbnail = metadata
                .artwork_bytes
                .as_deref()
                .filter(|bytes| !bytes.is_empty())
                .and_then(|bytes| {
                    let thumb = create_thumbnail_ref(bytes)?;
                    self.artwork_cache_key = Some((metadata.track_id, bytes.len()));
                    Some(thumb)
                });
        }
        if let Some(thumb) = &self.cached_thumbnail {
            let _ = updater.SetThumbnail(thumb);
        }

        let _ = updater.Update();
    }
}

fn effective_position(
    state: PlaybackState,
    mut position: f64,
    duration: f64,
    stamp: Option<Instant>,
) -> f64 {
    if state == PlaybackState::Playing {
        if let Some(since) = stamp {
            position += since.elapsed().as_secs_f64();
            if duration > 0.0 && position > duration {
                position = duration;
            }
        }
    }
    if position > 0.0 {
        position
    } else {
        0.0
    }
}

fn to_timespan(seconds: f64) -> TimeSpan {
    let clamped = if seconds.is_finite() && seconds > 0.0 {
        seconds
    } else {
        0.0
    };
    TimeSpan {
        Duration: (clamped * 10_000_000.0) as i64,
    }
}

fn publish_timeline(
    smtc: &SystemMediaTransportControls,
    state: PlaybackState,
    position: f64,
    duration: f64,
    stamp: Option<Instant>,
) {
    let current = effective_position(state, position, duration, stamp);
    let Ok(timeline) = SystemMediaTransportControlsTimelineProperties::new() else {
        return;
    };
    let _ = timeline.SetStartTime(TimeSpan { Duration: 0 });
    let _ = timeline.SetMinSeekTime(TimeSpan { Duration: 0 });
    let _ = timeline.SetPosition(to_timespan(current));
    let _ = timeline.SetEndTime(to_timespan(duration));
    let _ = timeline.SetMaxSeekTime(to_timespan(duration));
    let _ = smtc.UpdateTimelineProperties(&timeline);
}

fn create_thumbnail_ref(bytes: &[u8]) -> Option<RandomAccessStreamReference> {
    let stream = InMemoryRandomAccessStream::new().ok()?;
    let writer = DataWriter::CreateDataWriter(&stream).ok()?;
    writer.WriteBytes(bytes).ok()?;
    let store_op = writer.StoreAsync().ok()?;
    let _ = store_op.get().ok()?;
    let flush_op = writer.FlushAsync().ok()?;
    let _ = flush_op.get().ok()?;
    let _ = writer.DetachStream();
    let _ = stream.Seek(0);
    RandomAccessStreamReference::CreateFromStream(&stream).ok()
}

fn init_smtc(
    hwnd: HWND,
    handler: &EventHandler,
) -> Result<(SystemMediaTransportControls, SmtcTokens), String> {
    let interop = factory::<SystemMediaTransportControls, ISystemMediaTransportControlsInterop>()
        .map_err(|err| format!("SMTC activation factory failed: {err}"))?;
    let smtc: SystemMediaTransportControls = unsafe { interop.GetForWindow(hwnd) }
        .map_err(|err| format!("SMTC GetForWindow failed: {err}"))?;

    smtc.SetIsEnabled(true)
        .map_err(|err| format!("SMTC SetIsEnabled failed: {err}"))?;
    let _ = smtc.SetIsPlayEnabled(true);
    let _ = smtc.SetIsPauseEnabled(true);
    let _ = smtc.SetIsStopEnabled(true);
    let _ = smtc.SetIsNextEnabled(true);
    let _ = smtc.SetIsPreviousEnabled(true);

    let h_btn = Arc::clone(handler);
    let btn_token = smtc
        .ButtonPressed(&TypedEventHandler::<
            SystemMediaTransportControls,
            SystemMediaTransportControlsButtonPressedEventArgs,
        >::new(move |_, args| {
            let Some(args) = args.as_ref() else {
                return Ok(());
            };
            let button = args.Button()?;
            let event = match button {
                SystemMediaTransportControlsButton::Play => Some(MediaEvent::Play),
                SystemMediaTransportControlsButton::Pause => Some(MediaEvent::Pause),
                SystemMediaTransportControlsButton::Stop => Some(MediaEvent::Stop),
                SystemMediaTransportControlsButton::Next => Some(MediaEvent::Next),
                SystemMediaTransportControlsButton::Previous => Some(MediaEvent::Prev),
                _ => None,
            };
            if let Some(ev) = event {
                (h_btn)(ev);
            }
            Ok(())
        }))
        .map_err(|err| format!("SMTC ButtonPressed failed: {err}"))?;

    let h_rep = Arc::clone(handler);
    let rep_token = smtc
        .AutoRepeatModeChangeRequested(&TypedEventHandler::<
            SystemMediaTransportControls,
            AutoRepeatModeChangeRequestedEventArgs,
        >::new(move |_, args| {
            let Some(args) = args.as_ref() else {
                return Ok(());
            };
            let mode = match args.RequestedAutoRepeatMode()? {
                MediaPlaybackAutoRepeatMode::Track => RepeatMode::One,
                MediaPlaybackAutoRepeatMode::List => RepeatMode::All,
                _ => RepeatMode::Off,
            };
            (h_rep)(MediaEvent::SetRepeat(mode));
            Ok(())
        }))
        .map_err(|err| format!("SMTC AutoRepeatModeChangeRequested failed: {err}"))?;

    let h_shuf = Arc::clone(handler);
    let shuf_token = smtc
        .ShuffleEnabledChangeRequested(&TypedEventHandler::<
            SystemMediaTransportControls,
            ShuffleEnabledChangeRequestedEventArgs,
        >::new(move |_, args| {
            let Some(args) = args.as_ref() else {
                return Ok(());
            };
            let enabled = args.RequestedShuffleEnabled()?;
            (h_shuf)(MediaEvent::SetShuffle(enabled));
            Ok(())
        }))
        .map_err(|err| format!("SMTC ShuffleEnabledChangeRequested failed: {err}"))?;

    let h_pos = Arc::clone(handler);
    let pos_token = smtc
        .PlaybackPositionChangeRequested(&TypedEventHandler::<
            SystemMediaTransportControls,
            PlaybackPositionChangeRequestedEventArgs,
        >::new(move |_, args| {
            let Some(args) = args.as_ref() else {
                return Ok(());
            };
            let span = args.RequestedPlaybackPosition()?;
            let secs = span.Duration as f64 / 10_000_000.0;
            (h_pos)(MediaEvent::SeekTo(secs));
            Ok(())
        }))
        .map_err(|err| format!("SMTC PlaybackPositionChangeRequested failed: {err}"))?;

    Ok((
        smtc,
        SmtcTokens {
            btn: btn_token,
            rep: rep_token,
            shuf: shuf_token,
            pos: pos_token,
        },
    ))
}

unsafe fn register_hotkeys(hwnd: HWND) {
    let _ = RegisterHotKey(
        Some(hwnd),
        HOTKEY_PLAY_PAUSE,
        HOT_KEY_MODIFIERS(0),
        u32::from(VK_MEDIA_PLAY_PAUSE.0),
    );
    let _ = RegisterHotKey(
        Some(hwnd),
        HOTKEY_STOP,
        HOT_KEY_MODIFIERS(0),
        u32::from(VK_MEDIA_STOP.0),
    );
    let _ = RegisterHotKey(
        Some(hwnd),
        HOTKEY_NEXT,
        HOT_KEY_MODIFIERS(0),
        u32::from(VK_MEDIA_NEXT_TRACK.0),
    );
    let _ = RegisterHotKey(
        Some(hwnd),
        HOTKEY_PREV,
        HOT_KEY_MODIFIERS(0),
        u32::from(VK_MEDIA_PREV_TRACK.0),
    );
}

unsafe fn unregister_hotkeys(hwnd: HWND) {
    let _ = UnregisterHotKey(Some(hwnd), HOTKEY_PLAY_PAUSE);
    let _ = UnregisterHotKey(Some(hwnd), HOTKEY_STOP);
    let _ = UnregisterHotKey(Some(hwnd), HOTKEY_NEXT);
    let _ = UnregisterHotKey(Some(hwnd), HOTKEY_PREV);
}

fn send_ready(
    ready: &mut Option<std::sync::mpsc::SyncSender<Result<(), String>>>,
    value: Result<(), String>,
) {
    if let Some(tx) = ready.take() {
        let _ = tx.send(value);
    }
}

const WINDOW_CLASS: windows::core::PCWSTR = w!("KanarivMediaSessionWindow");

unsafe fn create_hidden_window(
    hinstance: windows::Win32::Foundation::HINSTANCE,
    ctx_ptr: *mut WindowContext,
) -> Result<HWND, String> {
    let wc = WNDCLASSW {
        lpfnWndProc: Some(window_proc),
        hInstance: hinstance,
        lpszClassName: WINDOW_CLASS,
        ..Default::default()
    };
    if RegisterClassW(&raw const wc) == 0 {
        return Err("RegisterClassW failed".to_string());
    }
    // SMTC requires a hidden top-level WS_OVERLAPPED window (not HWND_MESSAGE).
    CreateWindowExW(
        WINDOW_EX_STYLE(0),
        WINDOW_CLASS,
        w!("kanariv"),
        WS_OVERLAPPED,
        CW_USEDEFAULT,
        CW_USEDEFAULT,
        0,
        0,
        Some(HWND_DESKTOP),
        None,
        Some(hinstance),
        Some(ctx_ptr.cast()),
    )
    .map_err(|err| {
        let _ = UnregisterClassW(WINDOW_CLASS, Some(hinstance));
        format!("CreateWindowExW failed: {err}")
    })
}

fn run_thread(
    shared: &Arc<Mutex<SharedState>>,
    stop: &Arc<AtomicBool>,
    handler: &EventHandler,
    ready: &mut Option<std::sync::mpsc::SyncSender<Result<(), String>>>,
) {
    let coinit = unsafe { CoInitializeEx(None, COINIT_APARTMENTTHREADED) };
    if coinit.is_err() {
        send_ready(ready, Err(format!("CoInitializeEx failed: {coinit:?}")));
        return;
    }

    let hinstance = match unsafe { GetModuleHandleW(None) } {
        Ok(module) => module.into(),
        Err(err) => {
            send_ready(ready, Err(format!("GetModuleHandleW failed: {err}")));
            unsafe { CoUninitialize() };
            return;
        }
    };

    let mut ctx = Box::new(WindowContext {
        shared: Arc::clone(shared),
        handler: Arc::clone(handler),
        smtc: None,
        tokens: None,
        cached_thumbnail: None,
        artwork_cache_key: None,
    });
    let ctx_ptr: *mut WindowContext = &raw mut *ctx;

    let hwnd = match unsafe { create_hidden_window(hinstance, ctx_ptr) } {
        Ok(h) => h,
        Err(err) => {
            send_ready(ready, Err(err));
            unsafe { CoUninitialize() };
            return;
        }
    };

    shared
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .hwnd = hwnd.0 as isize;
    unsafe { register_hotkeys(hwnd) };

    match init_smtc(hwnd, handler) {
        Ok((smtc, tokens)) => {
            ctx.smtc = Some(smtc);
            ctx.tokens = Some(tokens);
            ctx.publish();
            unsafe {
                SetTimer(Some(hwnd), TIMELINE_TIMER_ID, TIMELINE_INTERVAL_MS, None);
            }
            send_ready(ready, Ok(()));
            pump_messages(stop);
            unsafe {
                let _ = KillTimer(Some(hwnd), TIMELINE_TIMER_ID);
            }
        }
        Err(err) => send_ready(ready, Err(err)),
    }

    ctx.release_smtc();
    unsafe {
        unregister_hotkeys(hwnd);
        let _ = SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
        let _ = DestroyWindow(hwnd);
        let _ = UnregisterClassW(WINDOW_CLASS, Some(hinstance));
        CoUninitialize();
    }
    shared
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
        .hwnd = 0;
}

fn pump_messages(stop: &Arc<AtomicBool>) {
    let mut msg = MSG::default();
    while !stop.load(Ordering::Acquire) {
        let ret = unsafe { GetMessageW(&raw mut msg, None, 0, 0) };
        if ret.0 <= 0 {
            break;
        }
        unsafe {
            let _ = TranslateMessage(&raw const msg);
            DispatchMessageW(&raw const msg);
        }
    }
}

unsafe extern "system" fn window_proc(
    hwnd: HWND,
    msg: u32,
    wparam: WPARAM,
    lparam: LPARAM,
) -> LRESULT {
    if msg == WM_NCCREATE {
        let cs = &*(lparam.0 as *const CREATESTRUCTW);
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, cs.lpCreateParams as isize);
        return DefWindowProcW(hwnd, msg, wparam, lparam);
    }

    let ctx_ptr = GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *mut WindowContext;
    if ctx_ptr.is_null() {
        return DefWindowProcW(hwnd, msg, wparam, lparam);
    }
    let ctx = &mut *ctx_ptr;

    match msg {
        WM_UPDATE_SMTC => {
            ctx.publish();
            LRESULT(0)
        }
        WM_TIMER => {
            if wparam.0 == TIMELINE_TIMER_ID {
                ctx.update_timeline();
                return LRESULT(0);
            }
            DefWindowProcW(hwnd, msg, wparam, lparam)
        }
        WM_HOTKEY => {
            ctx.handle_hotkey(wparam.0 as i32);
            LRESULT(0)
        }
        _ => DefWindowProcW(hwnd, msg, wparam, lparam),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn to_timespan_clamps_negative_and_non_finite() {
        assert_eq!(to_timespan(-5.0).Duration, 0);
        assert_eq!(to_timespan(f64::NAN).Duration, 0);
        assert_eq!(to_timespan(2.5).Duration, 25_000_000);
    }

    #[test]
    fn smtc_session_starts_publishes_and_shuts_down() {
        let handler: EventHandler = Arc::new(|_| {});
        if let Ok(session) = Backend::start("kanariv-unit-test", handler) {
            session.set_metadata(Metadata {
                title: "Track Title".to_string(),
                artist: "Artist".to_string(),
                album: Some("Album".to_string()),
                artwork_bytes: None,
                artwork_mime: String::new(),
                artwork_path: None,
                track_id: 1,
            });
            session.set_playback_state(PlaybackState::Paused, 12.0, 120.0);
            session.set_playback_mode(true, RepeatMode::All);
            session.shutdown();
        }
    }
}
