//! Pure TUI state machine, actions, and side-effect descriptions.
//!
//! No terminal or network I/O lives in this module; [`update`] mutates
//! [`AppState`] deterministically and returns [`Effect`] values for the
//! runtime shell to execute.

use std::sync::Arc;
use std::time::{Duration, Instant};

use image::DynamicImage;

use kanariv_ipc::model::{
    Bookmark, ConfigValue, DeviceInfo, HistoryEntry, LibraryStats, Lyrics, PlaybackState, Playlist,
    QueueEntry, RepeatMode, Track,
};
use kanariv_ipc::reply::Status;

use crate::config::{CoverMode, TuiConfig, VisualizerBackend};

/// Top-level navigation tabs.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Tab {
    #[default]
    NowPlaying,
    Library,
    Playlists,
    Stats,
    Settings,
}

impl Tab {
    pub const ALL: [Self; 5] = [
        Self::NowPlaying,
        Self::Library,
        Self::Playlists,
        Self::Stats,
        Self::Settings,
    ];

    #[must_use]
    pub const fn title(self) -> &'static str {
        match self {
            Self::NowPlaying => "Now Playing",
            Self::Library => "Library",
            Self::Playlists => "Playlists",
            Self::Stats => "Stats",
            Self::Settings => "Settings",
        }
    }

    #[must_use]
    pub const fn index(self) -> usize {
        match self {
            Self::NowPlaying => 0,
            Self::Library => 1,
            Self::Playlists => 2,
            Self::Stats => 3,
            Self::Settings => 4,
        }
    }

    #[must_use]
    pub const fn next(self) -> Self {
        match self {
            Self::NowPlaying => Self::Library,
            Self::Library => Self::Playlists,
            Self::Playlists => Self::Stats,
            Self::Stats => Self::Settings,
            Self::Settings => Self::NowPlaying,
        }
    }

    #[must_use]
    pub const fn prev(self) -> Self {
        match self {
            Self::NowPlaying => Self::Settings,
            Self::Library => Self::NowPlaying,
            Self::Playlists => Self::Library,
            Self::Stats => Self::Playlists,
            Self::Settings => Self::Stats,
        }
    }
}

/// Logical focus target inside the active tab.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum FocusPane {
    #[default]
    Primary,
    Secondary,
}

/// Specific scrollable/focusable panel identifier for mouse hover & focus cycling.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum PaneId {
    #[default]
    Queue,
    LibraryList,
    Playlists,
    PlaylistTracks,
    StatsTopTracks,
    StatsTopArtists,
    StatsTopAlbums,
    StatsTopGenres,
    StatsHistory,
    SettingsCategories,
    SettingsItems,
}

/// Categories on the Settings tab.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SettingsCategory {
    Interface,
    AudioDevices,
    EngineConfig,
    Shortcuts,
    About,
}

impl SettingsCategory {
    pub const ALL: [Self; 5] = [
        Self::Interface,
        Self::AudioDevices,
        Self::EngineConfig,
        Self::Shortcuts,
        Self::About,
    ];

    #[must_use]
    pub const fn title(self) -> &'static str {
        match self {
            Self::Interface => "Interface",
            Self::AudioDevices => "Audio Devices",
            Self::EngineConfig => "Engine Config",
            Self::Shortcuts => "Shortcuts",
            Self::About => "About / Build",
        }
    }
}

/// Build and version metadata (populated from `kanariv_build_info_json()`).
#[derive(Clone, Debug)]
pub struct BuildInfo {
    pub version: String,
    pub short: String,
    pub commit: String,
    pub compiler: String,
    pub std: String,
    pub runtime: String,
    pub backend: String,
    pub linkage: String,
    pub build: String,
    pub os: String,
    pub arch: String,
}

impl Default for BuildInfo {
    fn default() -> Self {
        Self {
            version: env!("CARGO_PKG_VERSION").to_string(),
            short: env!("CARGO_PKG_VERSION").to_string(),
            commit: "unknown".to_string(),
            compiler: "rustc".to_string(),
            std: "—".to_string(),
            runtime: "—".to_string(),
            backend: "rust".to_string(),
            linkage: "static".to_string(),
            build: if cfg!(debug_assertions) {
                "debug".to_string()
            } else {
                "release".to_string()
            },
            os: std::env::consts::OS.to_string(),
            arch: std::env::consts::ARCH.to_string(),
        }
    }
}

impl BuildInfo {
    /// Parses `kanariv_build_info_json()`, falling back to defaults for missing fields.
    #[must_use]
    pub fn from_json(raw: Option<&str>) -> Self {
        let mut info = Self::default();
        let Some(raw) = raw else {
            return info;
        };
        let Ok(serde_json::Value::Object(map)) = serde_json::from_str::<serde_json::Value>(raw)
        else {
            return info;
        };
        let pick = |k: &str, target: &mut String| {
            if let Some(s) = map.get(k).and_then(|v| v.as_str()) {
                if !s.is_empty() {
                    *target = s.to_string();
                }
            }
        };
        pick("version", &mut info.version);
        pick("short", &mut info.short);
        pick("commit", &mut info.commit);
        pick("compiler", &mut info.compiler);
        pick("std", &mut info.std);
        pick("runtime", &mut info.runtime);
        pick("backend", &mut info.backend);
        pick("linkage", &mut info.linkage);
        pick("build", &mut info.build);
        pick("os", &mut info.os);
        pick("arch", &mut info.arch);
        info
    }
}

impl PaneId {
    #[must_use]
    pub const fn cycle_for_tab(tab: Tab) -> &'static [Self] {
        match tab {
            Tab::NowPlaying => &[Self::Queue],
            Tab::Library => &[Self::LibraryList],
            Tab::Playlists => &[Self::Playlists, Self::PlaylistTracks],
            Tab::Stats => &[
                Self::StatsTopTracks,
                Self::StatsTopArtists,
                Self::StatsTopAlbums,
                Self::StatsTopGenres,
                Self::StatsHistory,
            ],
            Tab::Settings => &[Self::SettingsCategories, Self::SettingsItems],
        }
    }
}

/// Active modal dialog overlay.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Modal {
    #[default]
    None,
    Help,
    ConfirmQuitDaemon,
    ErrorLog,
    SwitchQueue,
    ScanLibrary,
    Lyrics,
    Bookmarks,
}

/// Pre-decoded cover art payload ready for terminal protocol encoding.
#[derive(Clone, Debug, PartialEq)]
pub struct CoverPayload {
    pub track_id: i64,
    pub image: Arc<DynamicImage>,
}

/// Snapshot of the entire TUI application state.
#[derive(Clone, Debug)]
#[allow(clippy::struct_excessive_bools)]
pub struct AppState {
    pub tui_config: TuiConfig,
    pub tab: Tab,
    pub focus: FocusPane,
    pub focused_pane: PaneId,
    pub modal: Modal,
    pub prior_focus: FocusPane,
    pub should_quit: bool,
    pub stop_daemon_on_quit: bool,

    pub daemon_connected: bool,
    pub daemon_status_text: String,

    // Playback & Queue
    pub status: Status,
    pub last_status_at: Instant,
    pub queue: Vec<Track>,
    pub queue_cursor: Option<usize>,
    pub queue_selected: usize,
    pub queue_selected_id: Option<i64>,
    pub queues: Vec<QueueEntry>,
    pub queue_modal_selected: usize,
    pub bookmarks: Vec<Bookmark>,
    pub bookmark_selected: usize,
    pub lyrics: Option<Lyrics>,
    pub lyrics_scroll: usize,

    // Cover art
    pub cover_track_id: i64,
    pub cover_req_id: u64,

    // Visualizer
    pub spectrum_bands: Vec<f32>,
    pub spectrum_peaks: Vec<f32>,
    pub spectrum_active: bool,
    pub active_vis_backend: &'static str,
    pub visualizer_maximized: bool,

    // Library & Search
    pub library_tracks: Vec<Track>,
    pub library_selected: usize,
    pub library_selected_id: Option<i64>,
    pub search_query: String,
    pub search_focused: bool,
    pub search_req_id: u64,
    pub scan_path_input: String,

    // Playlists
    pub playlists: Vec<Playlist>,
    pub playlist_selected: usize,
    pub playlist_selected_id: Option<i64>,
    pub playlist_tracks: Vec<Track>,
    pub playlist_track_selected: usize,
    pub playlist_tracks_req_id: u64,

    // Stats & History
    pub stats: Option<LibraryStats>,
    pub stats_top_tracks_selected: usize,
    pub stats_top_artists_selected: usize,
    pub stats_top_albums_selected: usize,
    pub stats_top_genres_selected: usize,
    pub history: Vec<HistoryEntry>,
    pub history_selected: usize,

    // Settings & Build Info
    pub settings_category: usize,
    pub settings_item_selected: usize,
    pub devices: Vec<DeviceInfo>,
    pub daemon_config: Vec<ConfigValue>,
    pub build_info: BuildInfo,

    // Errors & notifications
    pub errors: Vec<String>,
    pub error_scroll: usize,
    pub status_banner: Option<(String, Instant)>,

    // Layout rects recorded during render for mouse hit-testing
    pub pane_hitboxes: Vec<(PaneId, ratatui::layout::Rect)>,
    pub viewport_width: u16,
    pub viewport_height: u16,
    pub resize_settling: bool,
}

impl AppState {
    /// Creates initial state for the TUI.
    #[must_use]
    pub fn new(tui_config: TuiConfig, now: Instant) -> Self {
        Self {
            tui_config,
            tab: Tab::NowPlaying,
            focus: FocusPane::Primary,
            focused_pane: PaneId::Queue,
            modal: Modal::None,
            prior_focus: FocusPane::Primary,
            should_quit: false,
            stop_daemon_on_quit: false,
            daemon_connected: false,
            daemon_status_text: "connecting to daemon...".to_string(),
            status: Status::default(),
            last_status_at: now,
            queue: Vec::new(),
            queue_cursor: None,
            queue_selected: 0,
            queue_selected_id: None,
            queues: Vec::new(),
            queue_modal_selected: 0,
            bookmarks: Vec::new(),
            bookmark_selected: 0,
            lyrics: None,
            lyrics_scroll: 0,
            cover_track_id: 0,
            cover_req_id: 0,
            spectrum_bands: vec![0.0; 32],
            spectrum_peaks: vec![0.0; 32],
            spectrum_active: false,
            active_vis_backend: "fft",
            visualizer_maximized: false,
            library_tracks: Vec::new(),
            library_selected: 0,
            library_selected_id: None,
            search_query: String::new(),
            search_focused: false,
            search_req_id: 0,
            scan_path_input: String::new(),
            playlists: Vec::new(),
            playlist_selected: 0,
            playlist_selected_id: None,
            playlist_tracks: Vec::new(),
            playlist_track_selected: 0,
            playlist_tracks_req_id: 0,
            stats: None,
            stats_top_tracks_selected: 0,
            stats_top_artists_selected: 0,
            stats_top_albums_selected: 0,
            stats_top_genres_selected: 0,
            history: Vec::new(),
            history_selected: 0,
            settings_category: 0,
            settings_item_selected: 0,
            devices: Vec::new(),
            daemon_config: Vec::new(),
            build_info: BuildInfo::default(),
            errors: Vec::new(),
            error_scroll: 0,
            status_banner: None,
            pane_hitboxes: Vec::new(),
            viewport_width: 80,
            viewport_height: 24,
            resize_settling: false,
        }
    }

    /// Interpolated playback position in seconds, clamped to duration.
    #[must_use]
    pub fn interpolated_position(&self, now: Instant) -> f64 {
        let base = self.status.pos.max(0.0);
        let pos = if self.status.state == PlaybackState::Playing {
            base + now
                .saturating_duration_since(self.last_status_at)
                .as_secs_f64()
        } else {
            base
        };
        if self.status.dur > 0.0 {
            pos.min(self.status.dur)
        } else {
            pos
        }
    }

    /// Records a durable error message (capped to 100 entries).
    pub fn push_error(&mut self, msg: impl Into<String>, now: Instant) {
        let msg = msg.into();
        if self.errors.len() >= 100 {
            self.errors.remove(0);
        }
        self.errors.push(msg.clone());
        self.status_banner = Some((msg, now + Duration::from_secs(4)));
    }
}

/// Input or async event delivered to [`update`].
#[derive(Clone, Debug)]
pub enum Action {
    Tick(Instant),
    Resize(u16, u16),

    // Navigation & UI
    SelectTab(Tab),
    NextTab,
    PrevTab,
    ToggleFocus,
    FocusPane(PaneId),
    ScrollPane {
        pane: PaneId,
        delta: isize,
    },
    MoveUp,
    MoveDown,
    PageUp,
    PageDown,
    MoveTop,
    MoveBottom,
    ActivateSelected,
    AdjustSetting(isize),
    DeleteSelected,
    EnqueueSelected,
    MoveSelectedEntry(isize),
    ClearQueue,
    RateSelectedTrack(i32),
    AnalyzeLibrary,
    TestSelectedDevice,

    // Search input
    EnterSearch,
    ExitSearch,
    SearchInput(char),
    SearchBackspace,
    SearchClear,

    // Modals
    ToggleHelp,
    ToggleErrorLog,
    OpenQueueSwitcher,
    OpenScanModal,
    OpenLyricsModal,
    OpenBookmarksModal,
    AddBookmark,
    DeleteBookmark,
    ScanInput(char),
    ScanBackspace,
    ScanClear,
    CloseModal,
    RequestQuit,
    RequestQuitWithDaemon,
    ConfirmModal,

    // Playback & TUI toggles
    TogglePlayPause,
    NextTrack,
    PrevTrack,
    SeekRelative(f64),
    VolumeStep(f32),
    ToggleMute,
    ToggleShuffle,
    CycleRepeat,
    ToggleVisualizer,
    ToggleVisualizerMaximize,
    CycleVisualizerStyle,
    CycleCoverMode,
    ToggleMouse,
    RefreshCurrentTab,

    // Async responses from ports
    DaemonConnected(String),
    DaemonDisconnected(String),
    StatusUpdated {
        status: Status,
        now: Instant,
    },
    QueueLoaded {
        tracks: Vec<Track>,
        cursor: Option<usize>,
    },
    QueuesLoaded(Vec<QueueEntry>),
    LibraryLoaded {
        req_id: u64,
        tracks: Vec<Track>,
    },
    PlaylistsLoaded(Vec<Playlist>),
    PlaylistTracksLoaded {
        req_id: u64,
        tracks: Vec<Track>,
    },
    StatsLoaded {
        stats: LibraryStats,
        history: Vec<HistoryEntry>,
    },
    SettingsLoaded {
        devices: Vec<DeviceInfo>,
        config: Vec<ConfigValue>,
    },
    CoverLoaded {
        req_id: u64,
        payload: Option<CoverPayload>,
    },
    LyricsLoaded(Option<Lyrics>),
    BookmarksLoaded(Vec<Bookmark>),
    InfoMessage {
        message: String,
        now: Instant,
    },
    SpectrumUpdated {
        active: bool,
        bands: Vec<u8>,
        backend: &'static str,
    },
    ErrorOccurred {
        message: String,
        now: Instant,
    },
}

/// Side effects requested by [`update`] and executed by the runtime shell.
#[derive(Clone, Debug, PartialEq)]
pub enum Effect {
    SendTogglePlayPause,
    SendNext,
    SendPrev,
    SendSeekBy(f64),
    SendVolumeDelta(i32),
    SendToggleMute,
    SendToggleShuffle,
    SendSetRepeat(RepeatMode),
    SendJumpQueueTrack(i64),
    SendSwitchQueue(i64),
    SendMoveQueueEntry {
        from: usize,
        to: usize,
    },
    SendRemoveQueueTrack(i64),
    SendDeletePlaylist(i64),
    SendRemovePlaylistTrack {
        pid: i64,
        track_id: i64,
        req_id: u64,
    },
    SendReorderPlaylistTrack {
        pid: i64,
        from: i64,
        to: i64,
        req_id: u64,
    },
    SendRateTrack {
        track_id: i64,
        rating: i32,
    },
    SendAnalyzeLibrary,
    SendTestDevice(Option<String>),
    FetchLyrics(Option<i64>),
    FetchBookmarks(Option<i64>),
    SendAddBookmark {
        position_ms: i64,
        note: String,
        track_id: Option<i64>,
    },
    SendGotoBookmark(i64),
    SendRemoveBookmark(i64),
    SendRemoveLibraryTrack {
        track_id: i64,
        req_id: u64,
        query: String,
    },
    SendScanLibrary {
        path: String,
        req_id: u64,
        query: String,
    },
    SendClearQueue,
    SendPlayTrackId(i64),
    SendEnqueueTrackId(i64),
    SendLoadPlaylist(i64),
    SendShutdownDaemon,
    FetchQueue,
    FetchQueues,
    FetchLibrary {
        req_id: u64,
        query: String,
    },
    FetchPlaylists,
    FetchPlaylistTracks {
        req_id: u64,
        playlist_id: i64,
    },
    FetchStatsAndHistory,
    FetchSettings,
    SendSetDevice(String),
    SendSetConfig {
        key: String,
        value: String,
    },
    RebuildCoverProtocol,
    FetchCover {
        req_id: u64,
        track_id: i64,
    },
    DecodeCover(CoverPayload),
    ClearCover,
    SetMouseCapture(bool),
    SaveTuiConfig(TuiConfig),
}

/// Pure state transition function.
#[allow(clippy::too_many_lines)]
pub fn update(state: &mut AppState, action: Action) -> Vec<Effect> {
    let mut effects = Vec::new();

    match action {
        Action::Tick(now) => {
            if state
                .status_banner
                .as_ref()
                .is_some_and(|(_, until)| now >= *until)
            {
                state.status_banner = None;
            }
            if !state.spectrum_active || state.status.state != PlaybackState::Playing {
                if state.tui_config.reduced_motion {
                    state.spectrum_bands.fill(0.0);
                    state.spectrum_peaks.fill(0.0);
                } else {
                    for band in &mut state.spectrum_bands {
                        *band *= 0.86;
                        if *band < 0.004 {
                            *band = 0.0;
                        }
                    }
                    for peak in &mut state.spectrum_peaks {
                        *peak *= 0.90;
                        if *peak < 0.004 {
                            *peak = 0.0;
                        }
                    }
                }
            }
        }
        Action::Resize(w, h) => {
            state.viewport_width = w;
            state.viewport_height = h;
            clamp_selections(state);
        }
        Action::SelectTab(tab) => {
            state.tab = tab;
            state.search_focused = false;
            set_focused_pane(state, PaneId::cycle_for_tab(tab)[0]);
            effects.extend(refresh_for_tab(state));
        }
        Action::NextTab => {
            state.tab = state.tab.next();
            state.search_focused = false;
            set_focused_pane(state, PaneId::cycle_for_tab(state.tab)[0]);
            effects.extend(refresh_for_tab(state));
        }
        Action::PrevTab => {
            state.tab = state.tab.prev();
            state.search_focused = false;
            set_focused_pane(state, PaneId::cycle_for_tab(state.tab)[0]);
            effects.extend(refresh_for_tab(state));
        }
        Action::ToggleFocus => {
            let cycle = PaneId::cycle_for_tab(state.tab);
            if cycle.len() > 1 {
                let idx = cycle
                    .iter()
                    .position(|p| *p == state.focused_pane)
                    .unwrap_or(0);
                set_focused_pane(state, cycle[(idx + 1) % cycle.len()]);
            }
        }
        Action::FocusPane(pane) => {
            if PaneId::cycle_for_tab(state.tab).contains(&pane) {
                set_focused_pane(state, pane);
            }
        }
        Action::ScrollPane { pane, delta } => {
            if PaneId::cycle_for_tab(state.tab).contains(&pane) {
                set_focused_pane(state, pane);
                move_selection(state, delta, &mut effects);
            }
        }
        Action::MoveUp => {
            if state.modal == Modal::SwitchQueue {
                state.queue_modal_selected =
                    step_index(state.queue_modal_selected, state.queues.len(), -1);
            } else if state.modal == Modal::Bookmarks {
                state.bookmark_selected =
                    step_index(state.bookmark_selected, state.bookmarks.len(), -1);
            } else if state.modal == Modal::Lyrics {
                state.lyrics_scroll = state.lyrics_scroll.saturating_sub(1);
            } else {
                move_selection(state, -1, &mut effects);
            }
        }
        Action::MoveDown => {
            if state.modal == Modal::SwitchQueue {
                state.queue_modal_selected =
                    step_index(state.queue_modal_selected, state.queues.len(), 1);
            } else if state.modal == Modal::Bookmarks {
                state.bookmark_selected =
                    step_index(state.bookmark_selected, state.bookmarks.len(), 1);
            } else if state.modal == Modal::Lyrics {
                state.lyrics_scroll = state.lyrics_scroll.saturating_add(1);
            } else {
                move_selection(state, 1, &mut effects);
            }
        }
        Action::PageUp => move_selection(state, -10, &mut effects),
        Action::PageDown => move_selection(state, 10, &mut effects),
        Action::MoveTop => jump_selection(state, true, &mut effects),
        Action::MoveBottom => jump_selection(state, false, &mut effects),
        Action::ActivateSelected => match state.tab {
            Tab::NowPlaying => {
                if let Some(track) = state.queue.get(state.queue_selected) {
                    effects.push(Effect::SendJumpQueueTrack(track.id));
                }
            }
            Tab::Library => {
                if let Some(track) = state.library_tracks.get(state.library_selected) {
                    effects.push(Effect::SendPlayTrackId(track.id));
                }
            }
            Tab::Playlists => match state.focus {
                FocusPane::Primary => {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        effects.push(Effect::SendLoadPlaylist(pl.id));
                    }
                }
                FocusPane::Secondary => {
                    if let Some(track) = state.playlist_tracks.get(state.playlist_track_selected) {
                        effects.push(Effect::SendPlayTrackId(track.id));
                    }
                }
            },
            Tab::Stats => match state.focused_pane {
                PaneId::StatsTopTracks => {
                    if let Some(track) = state
                        .stats
                        .as_ref()
                        .and_then(|s| s.top_tracks.as_ref())
                        .and_then(|v| v.get(state.stats_top_tracks_selected))
                    {
                        effects.push(Effect::SendPlayTrackId(track.id));
                    }
                }
                PaneId::StatsHistory => {
                    if let Some(entry) = state.history.get(state.history_selected) {
                        if entry.track_id > 0 {
                            effects.push(Effect::SendPlayTrackId(entry.track_id));
                        }
                    }
                }
                _ => {}
            },
            Tab::Settings => {
                if state.focused_pane == PaneId::SettingsCategories {
                    set_focused_pane(state, PaneId::SettingsItems);
                } else {
                    activate_setting(state, 1, &mut effects);
                }
            }
        },
        Action::AdjustSetting(delta) => {
            if state.tab == Tab::Settings && state.focused_pane == PaneId::SettingsItems {
                activate_setting(state, delta, &mut effects);
            }
        }
        Action::DeleteSelected => match state.tab {
            Tab::NowPlaying => {
                if let Some(track) = state.queue.get(state.queue_selected) {
                    effects.push(Effect::SendRemoveQueueTrack(track.id));
                }
            }
            Tab::Library => {
                if let Some(track) = state.library_tracks.get(state.library_selected) {
                    state.search_req_id = state.search_req_id.wrapping_add(1);
                    effects.push(Effect::SendRemoveLibraryTrack {
                        track_id: track.id,
                        req_id: state.search_req_id,
                        query: state.search_query.clone(),
                    });
                }
            }
            Tab::Playlists => {
                if state.focus == FocusPane::Primary {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        effects.push(Effect::SendDeletePlaylist(pl.id));
                    }
                } else if let (Some(pl), Some(track)) = (
                    state.playlists.get(state.playlist_selected),
                    state.playlist_tracks.get(state.playlist_track_selected),
                ) {
                    state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                    effects.push(Effect::SendRemovePlaylistTrack {
                        pid: pl.id,
                        track_id: track.id,
                        req_id: state.playlist_tracks_req_id,
                    });
                }
            }
            _ => {}
        },
        Action::MoveSelectedEntry(delta) => match state.tab {
            Tab::NowPlaying if !state.queue.is_empty() => {
                let from = state.queue_selected;
                let to = step_index(from, state.queue.len(), delta);
                if from != to {
                    state.queue_selected = to;
                    effects.push(Effect::SendMoveQueueEntry { from, to });
                }
            }
            Tab::Playlists
                if state.focus == FocusPane::Secondary && !state.playlist_tracks.is_empty() =>
            {
                let from = state.playlist_track_selected;
                let to = step_index(from, state.playlist_tracks.len(), delta);
                if from != to {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        state.playlist_track_selected = to;
                        state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                        effects.push(Effect::SendReorderPlaylistTrack {
                            pid: pl.id,
                            from: from as i64,
                            to: to as i64,
                            req_id: state.playlist_tracks_req_id,
                        });
                    }
                }
            }
            _ => {}
        },
        Action::ClearQueue => {
            if state.tab == Tab::NowPlaying {
                effects.push(Effect::SendClearQueue);
            }
        }
        Action::RateSelectedTrack(rating) => {
            let track_id = match state.tab {
                Tab::NowPlaying => state
                    .queue
                    .get(state.queue_selected)
                    .map(|t| t.id)
                    .or_else(|| (state.status.track_id != 0).then_some(state.status.track_id)),
                Tab::Library => state
                    .library_tracks
                    .get(state.library_selected)
                    .map(|t| t.id),
                Tab::Playlists => state
                    .playlist_tracks
                    .get(state.playlist_track_selected)
                    .map(|t| t.id),
                _ => (state.status.track_id != 0).then_some(state.status.track_id),
            };
            if let Some(track_id) = track_id {
                effects.push(Effect::SendRateTrack { track_id, rating });
            }
        }
        Action::AnalyzeLibrary => {
            if state.tab == Tab::Library {
                effects.push(Effect::SendAnalyzeLibrary);
            }
        }
        Action::TestSelectedDevice => {
            if state.tab == Tab::Settings
                && current_settings_category(state) == SettingsCategory::AudioDevices
            {
                let id = state
                    .devices
                    .get(state.settings_item_selected)
                    .map(|d| d.id.clone());
                effects.push(Effect::SendTestDevice(id));
            }
        }
        Action::EnqueueSelected => match state.tab {
            Tab::Library => {
                if let Some(track) = state.library_tracks.get(state.library_selected) {
                    effects.push(Effect::SendEnqueueTrackId(track.id));
                }
            }
            Tab::Playlists if state.focus == FocusPane::Secondary => {
                if let Some(track) = state.playlist_tracks.get(state.playlist_track_selected) {
                    effects.push(Effect::SendEnqueueTrackId(track.id));
                }
            }
            _ => {}
        },
        Action::EnterSearch => {
            state.tab = Tab::Library;
            state.search_focused = true;
            if state.library_tracks.is_empty() {
                effects.extend(refresh_for_tab(state));
            }
        }
        Action::ExitSearch => {
            state.search_focused = false;
        }
        Action::SearchInput(ch) => {
            state.search_query.push(ch);
            state.search_req_id = state.search_req_id.wrapping_add(1);
            effects.push(Effect::FetchLibrary {
                req_id: state.search_req_id,
                query: state.search_query.clone(),
            });
        }
        Action::SearchBackspace => {
            if state.search_query.pop().is_some() {
                state.search_req_id = state.search_req_id.wrapping_add(1);
                effects.push(Effect::FetchLibrary {
                    req_id: state.search_req_id,
                    query: state.search_query.clone(),
                });
            }
        }
        Action::SearchClear => {
            if !state.search_query.is_empty() {
                state.search_query.clear();
                state.search_req_id = state.search_req_id.wrapping_add(1);
                effects.push(Effect::FetchLibrary {
                    req_id: state.search_req_id,
                    query: String::new(),
                });
            }
            state.search_focused = false;
        }
        Action::ToggleHelp => toggle_modal(state, Modal::Help),
        Action::ToggleErrorLog => toggle_modal(state, Modal::ErrorLog),
        Action::OpenQueueSwitcher => {
            toggle_modal(state, Modal::SwitchQueue);
            if state.modal == Modal::SwitchQueue {
                effects.push(Effect::FetchQueues);
            }
        }
        Action::OpenLyricsModal => {
            toggle_modal(state, Modal::Lyrics);
            if state.modal == Modal::Lyrics {
                state.lyrics_scroll = 0;
                let tid = (state.status.track_id != 0).then_some(state.status.track_id);
                effects.push(Effect::FetchLyrics(tid));
            }
        }
        Action::OpenBookmarksModal => {
            toggle_modal(state, Modal::Bookmarks);
            if state.modal == Modal::Bookmarks {
                state.bookmark_selected = 0;
                let tid = (state.status.track_id != 0).then_some(state.status.track_id);
                effects.push(Effect::FetchBookmarks(tid));
            }
        }
        Action::AddBookmark => {
            if state.modal == Modal::Bookmarks {
                let tid = (state.status.track_id != 0).then_some(state.status.track_id);
                let pos_ms = (state.status.pos * 1000.0).max(0.0) as i64;
                effects.push(Effect::SendAddBookmark {
                    position_ms: pos_ms,
                    note: String::new(),
                    track_id: tid,
                });
            }
        }
        Action::DeleteBookmark => {
            if state.modal == Modal::Bookmarks {
                if let Some(bm) = state.bookmarks.get(state.bookmark_selected) {
                    effects.push(Effect::SendRemoveBookmark(bm.id));
                }
            }
        }
        Action::OpenScanModal => {
            state.prior_focus = state.focus;
            state.modal = Modal::ScanLibrary;
        }
        Action::ScanInput(ch) => {
            state.scan_path_input.push(ch);
        }
        Action::ScanBackspace => {
            state.scan_path_input.pop();
        }
        Action::ScanClear => {
            state.scan_path_input.clear();
        }
        Action::CloseModal => {
            if state.modal != Modal::None {
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
        }
        Action::RequestQuit => {
            state.stop_daemon_on_quit = false;
            state.should_quit = true;
        }
        Action::RequestQuitWithDaemon => {
            state.prior_focus = state.focus;
            state.modal = Modal::ConfirmQuitDaemon;
        }
        Action::ConfirmModal => match state.modal {
            Modal::ConfirmQuitDaemon => {
                state.modal = Modal::None;
                state.stop_daemon_on_quit = true;
                state.should_quit = true;
                effects.push(Effect::SendShutdownDaemon);
            }
            Modal::SwitchQueue => {
                if let Some(q) = state.queues.get(state.queue_modal_selected) {
                    effects.push(Effect::SendSwitchQueue(q.id));
                }
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
            Modal::ScanLibrary => {
                let path = state.scan_path_input.trim().to_string();
                state.search_req_id = state.search_req_id.wrapping_add(1);
                effects.push(Effect::SendScanLibrary {
                    path,
                    req_id: state.search_req_id,
                    query: state.search_query.clone(),
                });
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
            Modal::Bookmarks => {
                if let Some(bm) = state.bookmarks.get(state.bookmark_selected) {
                    effects.push(Effect::SendGotoBookmark(bm.id));
                }
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
            _ => {
                state.modal = Modal::None;
                state.focus = state.prior_focus;
            }
        },
        Action::TogglePlayPause => effects.push(Effect::SendTogglePlayPause),
        Action::NextTrack => effects.push(Effect::SendNext),
        Action::PrevTrack => effects.push(Effect::SendPrev),
        Action::SeekRelative(delta) => effects.push(Effect::SendSeekBy(delta)),
        Action::VolumeStep(delta) => {
            let pct = (delta * 100.0).round() as i32;
            effects.push(Effect::SendVolumeDelta(pct));
        }
        Action::ToggleMute => effects.push(Effect::SendToggleMute),
        Action::ToggleShuffle => effects.push(Effect::SendToggleShuffle),
        Action::CycleRepeat => {
            let next = match state.status.repeat {
                RepeatMode::Off => RepeatMode::All,
                RepeatMode::All => RepeatMode::One,
                RepeatMode::One | RepeatMode::Unknown => RepeatMode::Off,
            };
            effects.push(Effect::SendSetRepeat(next));
        }
        Action::ToggleVisualizer => {
            state.tui_config.visualizer_enabled = !state.tui_config.visualizer_enabled;
            if !state.tui_config.visualizer_enabled {
                state.visualizer_maximized = false;
            }
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        Action::ToggleVisualizerMaximize => {
            state.visualizer_maximized = !state.visualizer_maximized;
            if state.visualizer_maximized && !state.tui_config.visualizer_enabled {
                state.tui_config.visualizer_enabled = true;
            }
        }
        Action::CycleVisualizerStyle => {
            state.tui_config.visualizer_style = state.tui_config.visualizer_style.next();
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        Action::CycleCoverMode => {
            state.tui_config.cover_mode = state.tui_config.cover_mode.next();
            effects.push(Effect::SaveTuiConfig(state.tui_config));
            if state.tui_config.cover_mode == CoverMode::Off {
                effects.push(Effect::ClearCover);
            } else if state.status.track_id > 0 {
                state.cover_req_id = state.cover_req_id.wrapping_add(1);
                effects.push(Effect::FetchCover {
                    req_id: state.cover_req_id,
                    track_id: state.status.track_id,
                });
            }
        }
        Action::ToggleMouse => {
            state.tui_config.mouse_enabled = !state.tui_config.mouse_enabled;
            effects.push(Effect::SetMouseCapture(state.tui_config.mouse_enabled));
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        Action::RefreshCurrentTab => {
            effects.extend(refresh_for_tab(state));
        }
        Action::DaemonConnected(detail) => {
            state.daemon_connected = true;
            state.daemon_status_text = detail;
            effects.push(Effect::FetchQueue);
            effects.extend(refresh_for_tab(state));
        }
        Action::DaemonDisconnected(reason) => {
            state.daemon_connected = false;
            state.daemon_status_text = reason;
        }
        Action::StatusUpdated { status, now } => {
            let prev_track = state.status.track_id;
            let prev_q_size = state.status.q_size;
            let prev_q_idx = state.status.q_idx;
            state.status = status;
            state.last_status_at = now;
            state.daemon_connected = true;
            if state.status.state != PlaybackState::Playing {
                state.spectrum_active = false;
            }

            if state.status.track_id != prev_track {
                if state.status.track_id > 0 && state.tui_config.cover_mode != CoverMode::Off {
                    state.cover_req_id = state.cover_req_id.wrapping_add(1);
                    effects.push(Effect::FetchCover {
                        req_id: state.cover_req_id,
                        track_id: state.status.track_id,
                    });
                } else {
                    state.cover_track_id = 0;
                    effects.push(Effect::ClearCover);
                }
            }
            if state.status.q_size != prev_q_size || state.status.q_idx != prev_q_idx {
                effects.push(Effect::FetchQueue);
            }
        }
        Action::QueueLoaded { tracks, cursor } => {
            state.queue_selected =
                restore_selection(&tracks, state.queue_selected_id, state.queue_selected);
            state.queue_selected_id = tracks.get(state.queue_selected).map(|t| t.id);
            state.queue = tracks;
            state.queue_cursor = cursor;
        }
        Action::QueuesLoaded(queues) => {
            let active_idx = queues.iter().position(|q| q.active).unwrap_or(0);
            state.queue_modal_selected = active_idx;
            state.queues = queues;
        }
        Action::LibraryLoaded { req_id, tracks } => {
            if req_id != state.search_req_id {
                return effects;
            }
            state.library_selected =
                restore_selection(&tracks, state.library_selected_id, state.library_selected);
            state.library_selected_id = tracks.get(state.library_selected).map(|t| t.id);
            state.library_tracks = tracks;
        }
        Action::PlaylistsLoaded(playlists) => {
            state.playlist_selected = restore_playlist_selection(
                &playlists,
                state.playlist_selected_id,
                state.playlist_selected,
            );
            state.playlist_selected_id = playlists.get(state.playlist_selected).map(|p| p.id);
            state.playlists = playlists;
            if let Some(pl) = state.playlists.get(state.playlist_selected) {
                state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                effects.push(Effect::FetchPlaylistTracks {
                    req_id: state.playlist_tracks_req_id,
                    playlist_id: pl.id,
                });
            } else {
                state.playlist_tracks.clear();
                state.playlist_track_selected = 0;
            }
        }
        Action::PlaylistTracksLoaded { req_id, tracks } => {
            if req_id != state.playlist_tracks_req_id {
                return effects;
            }
            state.playlist_tracks = tracks;
            if state.playlist_tracks.is_empty() {
                state.playlist_track_selected = 0;
            } else {
                state.playlist_track_selected = state
                    .playlist_track_selected
                    .min(state.playlist_tracks.len() - 1);
            }
        }
        Action::StatsLoaded { stats, history } => {
            state.stats = Some(stats);
            state.history = history;
            if state.history.is_empty() {
                state.history_selected = 0;
            } else {
                state.history_selected = state.history_selected.min(state.history.len() - 1);
            }
        }
        Action::SettingsLoaded { devices, config } => {
            state.devices = devices;
            state.daemon_config = config;
            clamp_selections(state);
        }
        Action::CoverLoaded { req_id, payload } => {
            if req_id != state.cover_req_id {
                return effects;
            }
            if let Some(p) = payload {
                state.cover_track_id = p.track_id;
                effects.push(Effect::DecodeCover(p));
            } else {
                state.cover_track_id = 0;
                effects.push(Effect::ClearCover);
            }
        }
        Action::SpectrumUpdated {
            active,
            bands,
            backend,
        } => {
            let is_playing = state.status.state == PlaybackState::Playing;
            state.spectrum_active = active && is_playing;
            state.active_vis_backend = backend;
            if !state.spectrum_active || bands.is_empty() {
                return effects;
            }
            if state.spectrum_bands.len() != bands.len() {
                state.spectrum_bands.resize(bands.len(), 0.0);
                state.spectrum_peaks.resize(bands.len(), 0.0);
            }
            let direct = state.tui_config.reduced_motion || backend == "cava";
            let attack = if direct { 1.0 } else { 0.35 };
            let decay = if direct { 0.0 } else { 0.90 };
            for (idx, &raw) in bands.iter().enumerate() {
                let target = if direct {
                    f32::from(raw) / 255.0
                } else {
                    let prev_b = f32::from(bands[idx.saturating_sub(1)]) / 255.0;
                    let cur_b = f32::from(raw) / 255.0;
                    let next_b = f32::from(bands[(idx + 1).min(bands.len() - 1)]) / 255.0;
                    0.12 * prev_b + 0.76 * cur_b + 0.12 * next_b
                };
                let cur = state.spectrum_bands[idx];
                let next = if target >= cur {
                    cur + (target - cur) * attack
                } else {
                    (cur * decay).max(target)
                };
                state.spectrum_bands[idx] = next;
                state.spectrum_peaks[idx] = (state.spectrum_peaks[idx] * 0.94).max(next);
            }
        }
        Action::ErrorOccurred { message, now } => {
            state.push_error(message, now);
        }
        Action::LyricsLoaded(lyrics) => {
            state.lyrics = lyrics;
            state.lyrics_scroll = 0;
        }
        Action::BookmarksLoaded(bookmarks) => {
            state.bookmarks = bookmarks;
            state.bookmark_selected = clamp_idx(state.bookmark_selected, state.bookmarks.len());
        }
        Action::InfoMessage { message, now } => {
            state.status_banner = Some((message, now));
        }
    }

    effects
}

fn toggle_modal(state: &mut AppState, target: Modal) {
    if state.modal == target {
        state.modal = Modal::None;
        state.focus = state.prior_focus;
    } else {
        if state.modal == Modal::None {
            state.prior_focus = state.focus;
        }
        state.modal = target;
    }
}

fn refresh_for_tab(state: &mut AppState) -> Vec<Effect> {
    match state.tab {
        Tab::NowPlaying => vec![Effect::FetchQueue],
        Tab::Library => {
            state.search_req_id = state.search_req_id.wrapping_add(1);
            vec![Effect::FetchLibrary {
                req_id: state.search_req_id,
                query: state.search_query.clone(),
            }]
        }
        Tab::Playlists => vec![Effect::FetchPlaylists],
        Tab::Stats => vec![Effect::FetchStatsAndHistory],
        Tab::Settings => vec![Effect::FetchSettings],
    }
}

fn move_selection(state: &mut AppState, delta: isize, effects: &mut Vec<Effect>) {
    match state.tab {
        Tab::NowPlaying => {
            state.queue_selected = step_index(state.queue_selected, state.queue.len(), delta);
            state.queue_selected_id = state.queue.get(state.queue_selected).map(|t| t.id);
        }
        Tab::Library => {
            state.library_selected =
                step_index(state.library_selected, state.library_tracks.len(), delta);
            state.library_selected_id = state
                .library_tracks
                .get(state.library_selected)
                .map(|t| t.id);
        }
        Tab::Playlists => match state.focus {
            FocusPane::Primary => {
                let prev = state.playlist_selected;
                state.playlist_selected =
                    step_index(state.playlist_selected, state.playlists.len(), delta);
                state.playlist_selected_id =
                    state.playlists.get(state.playlist_selected).map(|p| p.id);
                if state.playlist_selected != prev {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                        effects.push(Effect::FetchPlaylistTracks {
                            req_id: state.playlist_tracks_req_id,
                            playlist_id: pl.id,
                        });
                    }
                }
            }
            FocusPane::Secondary => {
                state.playlist_track_selected = step_index(
                    state.playlist_track_selected,
                    state.playlist_tracks.len(),
                    delta,
                );
            }
        },
        Tab::Stats => match state.focused_pane {
            PaneId::StatsTopTracks => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_tracks.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_tracks_selected =
                    step_index(state.stats_top_tracks_selected, len, delta);
            }
            PaneId::StatsTopArtists => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_artists.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_artists_selected =
                    step_index(state.stats_top_artists_selected, len, delta);
            }
            PaneId::StatsTopAlbums => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_albums.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_albums_selected =
                    step_index(state.stats_top_albums_selected, len, delta);
            }
            PaneId::StatsTopGenres => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_genres.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_genres_selected =
                    step_index(state.stats_top_genres_selected, len, delta);
            }
            _ => {
                state.history_selected =
                    step_index(state.history_selected, state.history.len(), delta);
            }
        },
        Tab::Settings => {
            if state.focused_pane == PaneId::SettingsCategories {
                let prev = state.settings_category;
                state.settings_category =
                    step_index(state.settings_category, SettingsCategory::ALL.len(), delta);
                if state.settings_category != prev {
                    state.settings_item_selected = 0;
                }
            } else {
                let len = settings_item_len(state);
                state.settings_item_selected = step_index(state.settings_item_selected, len, delta);
            }
        }
    }
}

fn jump_selection(state: &mut AppState, top: bool, effects: &mut Vec<Effect>) {
    let pick = |len: usize| if top || len == 0 { 0 } else { len - 1 };
    match state.tab {
        Tab::NowPlaying => {
            state.queue_selected = pick(state.queue.len());
            state.queue_selected_id = state.queue.get(state.queue_selected).map(|t| t.id);
        }
        Tab::Library => {
            state.library_selected = pick(state.library_tracks.len());
            state.library_selected_id = state
                .library_tracks
                .get(state.library_selected)
                .map(|t| t.id);
        }
        Tab::Playlists => match state.focus {
            FocusPane::Primary => {
                let prev = state.playlist_selected;
                state.playlist_selected = pick(state.playlists.len());
                state.playlist_selected_id =
                    state.playlists.get(state.playlist_selected).map(|p| p.id);
                if state.playlist_selected != prev {
                    if let Some(pl) = state.playlists.get(state.playlist_selected) {
                        state.playlist_tracks_req_id = state.playlist_tracks_req_id.wrapping_add(1);
                        effects.push(Effect::FetchPlaylistTracks {
                            req_id: state.playlist_tracks_req_id,
                            playlist_id: pl.id,
                        });
                    }
                }
            }
            FocusPane::Secondary => {
                state.playlist_track_selected = pick(state.playlist_tracks.len());
            }
        },
        Tab::Stats => match state.focused_pane {
            PaneId::StatsTopTracks => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_tracks.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_tracks_selected = pick(len);
            }
            PaneId::StatsTopArtists => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_artists.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_artists_selected = pick(len);
            }
            PaneId::StatsTopAlbums => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_albums.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_albums_selected = pick(len);
            }
            PaneId::StatsTopGenres => {
                let len = state
                    .stats
                    .as_ref()
                    .and_then(|s| s.top_genres.as_ref())
                    .map_or(0, Vec::len);
                state.stats_top_genres_selected = pick(len);
            }
            _ => {
                state.history_selected = pick(state.history.len());
            }
        },
        Tab::Settings => {
            if state.focused_pane == PaneId::SettingsCategories {
                let prev = state.settings_category;
                state.settings_category = pick(SettingsCategory::ALL.len());
                if state.settings_category != prev {
                    state.settings_item_selected = 0;
                }
            } else {
                state.settings_item_selected = pick(settings_item_len(state));
            }
        }
    }
}

fn clamp_selections(state: &mut AppState) {
    state.queue_selected = clamp_idx(state.queue_selected, state.queue.len());
    state.library_selected = clamp_idx(state.library_selected, state.library_tracks.len());
    state.playlist_selected = clamp_idx(state.playlist_selected, state.playlists.len());
    state.playlist_track_selected =
        clamp_idx(state.playlist_track_selected, state.playlist_tracks.len());
    state.history_selected = clamp_idx(state.history_selected, state.history.len());
    if let Some(s) = &state.stats {
        state.stats_top_tracks_selected = clamp_idx(
            state.stats_top_tracks_selected,
            s.top_tracks.as_ref().map_or(0, Vec::len),
        );
        state.stats_top_artists_selected = clamp_idx(
            state.stats_top_artists_selected,
            s.top_artists.as_ref().map_or(0, Vec::len),
        );
        state.stats_top_albums_selected = clamp_idx(
            state.stats_top_albums_selected,
            s.top_albums.as_ref().map_or(0, Vec::len),
        );
        state.stats_top_genres_selected = clamp_idx(
            state.stats_top_genres_selected,
            s.top_genres.as_ref().map_or(0, Vec::len),
        );
    }
    state.settings_category = clamp_idx(state.settings_category, SettingsCategory::ALL.len());
    state.settings_item_selected =
        clamp_idx(state.settings_item_selected, settings_item_len(state));
}

pub const SHORTCUT_ENTRIES: &[(&str, &str, &str)] = &[
    (
        "Global",
        "1..5",
        "Switch tabs (Now Playing / Library / Playlists / Stats / Settings)",
    ),
    (
        "Global",
        "Tab / Shift+Tab",
        "Switch focused pane / Previous tab",
    ),
    (
        "Global",
        "↑ / ↓ / PgUp / PgDn",
        "Scroll focused list (or hover + mouse wheel)",
    ),
    ("Global", "Enter", "Play, jump, or toggle selected item"),
    (
        "Global",
        "Space / n / p",
        "Play/Pause, Next, Previous track",
    ),
    ("Global", "← / →", "Seek -5s / +5s"),
    ("Global", "+ / - / m", "Volume +5% / -5% / Mute"),
    ("Global", "s / r", "Toggle Shuffle / Cycle Repeat"),
    ("Global", "M / F5", "Toggle Mouse / Refresh current tab"),
    ("Global", "? / !", "Help overlay / Error log"),
    (
        "Global",
        "q / Q",
        "Quit TUI (keep daemon) / Quit & stop daemon",
    ),
    ("Now Playing", "u", "Open Switch Queue modal"),
    (
        "Now Playing",
        "Del / Backspace",
        "Remove selected track from queue",
    ),
    (
        "Now Playing",
        "v / V",
        "Toggle Visualizer / Cycle Visualizer style",
    ),
    ("Now Playing", "c", "Cycle Cover Art mode"),
    ("Library", "/ / Ctrl+F / Esc", "Focus search / Clear search"),
    ("Library", "a", "Enqueue selected track without playing"),
    (
        "Playlists",
        "a",
        "Enqueue selected playlist track (Tracks pane)",
    ),
    (
        "Settings",
        "← / → / Enter",
        "Adjust or toggle selected setting",
    ),
];

#[must_use]
pub fn current_settings_category(state: &AppState) -> SettingsCategory {
    SettingsCategory::ALL
        .get(state.settings_category)
        .copied()
        .unwrap_or(SettingsCategory::Interface)
}

fn settings_item_len(state: &AppState) -> usize {
    match current_settings_category(state) {
        SettingsCategory::Interface => 8,
        SettingsCategory::AudioDevices => state.devices.len(),
        SettingsCategory::EngineConfig => state.daemon_config.len(),
        SettingsCategory::Shortcuts => SHORTCUT_ENTRIES.len(),
        SettingsCategory::About => 11,
    }
}

fn activate_setting(state: &mut AppState, delta: isize, effects: &mut Vec<Effect>) {
    match current_settings_category(state) {
        SettingsCategory::Interface => {
            match state.settings_item_selected {
                0 => {
                    state.tui_config.cover_mode = state.tui_config.cover_mode.next();
                    effects.push(Effect::RebuildCoverProtocol);
                }
                1 => {
                    state.tui_config.visualizer_enabled = !state.tui_config.visualizer_enabled;
                }
                2 => {
                    state.tui_config.visualizer_style = state.tui_config.visualizer_style.next();
                }
                3 => {
                    state.tui_config.visualizer_backend = match state.tui_config.visualizer_backend
                    {
                        VisualizerBackend::Auto => VisualizerBackend::DaemonFft,
                        VisualizerBackend::DaemonFft => VisualizerBackend::Cava,
                        VisualizerBackend::Cava => VisualizerBackend::Auto,
                    };
                }
                4 => {
                    let step = if delta < 0 { -5_i16 } else { 5_i16 };
                    let next = (i16::from(state.tui_config.visualizer_fps) + step).clamp(5, 60);
                    state.tui_config.visualizer_fps = u8::try_from(next).unwrap_or(30);
                }
                5 => {
                    state.tui_config.mouse_enabled = !state.tui_config.mouse_enabled;
                    effects.push(Effect::SetMouseCapture(state.tui_config.mouse_enabled));
                }
                6 => state.tui_config.reduced_motion = !state.tui_config.reduced_motion,
                _ => return,
            }
            effects.push(Effect::SaveTuiConfig(state.tui_config));
        }
        SettingsCategory::AudioDevices => {
            if let Some(dev) = state.devices.get(state.settings_item_selected) {
                effects.push(Effect::SendSetDevice(dev.id.clone()));
            }
        }
        SettingsCategory::EngineConfig => {
            if let Some(entry) = state.daemon_config.get(state.settings_item_selected) {
                let next_val = if entry.value.eq_ignore_ascii_case("true") {
                    Some("false")
                } else if entry.value.eq_ignore_ascii_case("false") {
                    Some("true")
                } else {
                    cycle_config_enum(&entry.key, &entry.value, delta)
                };
                if let Some(val) = next_val {
                    effects.push(Effect::SendSetConfig {
                        key: entry.key.clone(),
                        value: val.to_string(),
                    });
                }
            }
        }
        SettingsCategory::Shortcuts | SettingsCategory::About => {}
    }
}

fn cycle_config_enum(key: &str, value: &str, delta: isize) -> Option<&'static str> {
    let options: &[&str] = match key {
        "queueActivationPolicy" => &["track_start", "saved_position"],
        "playingEntryPolicy" => &["finish_current", "stop_and_advance", "stop", "reject"],
        "shuffleMode" => &["upcoming", "all", "next_cycle"],
        "shuffleCyclePolicy" => &["reshuffle", "reuse"],
        "replayGain" => &["off", "track", "album"],
        "repeatDefault" => &["off", "one", "all"],
        _ => return None,
    };
    let idx = options
        .iter()
        .position(|opt| opt.eq_ignore_ascii_case(value))
        .unwrap_or(0);
    let step = if delta < 0 { options.len() - 1 } else { 1 };
    Some(options[(idx + step) % options.len()])
}

const fn set_focused_pane(state: &mut AppState, pane: PaneId) {
    state.focused_pane = pane;
    state.focus = match pane {
        PaneId::PlaylistTracks | PaneId::StatsHistory | PaneId::SettingsItems => {
            FocusPane::Secondary
        }
        _ => FocusPane::Primary,
    };
}

const fn clamp_idx(idx: usize, len: usize) -> usize {
    if len == 0 {
        0
    } else if idx >= len {
        len - 1
    } else {
        idx
    }
}

fn step_index(current: usize, len: usize, delta: isize) -> usize {
    if len == 0 {
        return 0;
    }
    if delta < 0 {
        current.saturating_sub(delta.unsigned_abs())
    } else {
        current.saturating_add(delta.unsigned_abs()).min(len - 1)
    }
}

fn restore_selection(tracks: &[Track], prev_id: Option<i64>, prev_idx: usize) -> usize {
    if tracks.is_empty() {
        return 0;
    }
    if let Some(id) = prev_id {
        if let Some(pos) = tracks.iter().position(|t| t.id == id) {
            return pos;
        }
    }
    prev_idx.min(tracks.len() - 1)
}

fn restore_playlist_selection(
    playlists: &[Playlist],
    prev_id: Option<i64>,
    prev_idx: usize,
) -> usize {
    if playlists.is_empty() {
        return 0;
    }
    if let Some(id) = prev_id {
        if let Some(pos) = playlists.iter().position(|p| p.id == id) {
            return pos;
        }
    }
    prev_idx.min(playlists.len() - 1)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track_with_id(id: i64, title: &str) -> Track {
        Track {
            id,
            title: title.to_string(),
            ..Track::default()
        }
    }

    #[test]
    fn stale_search_results_are_discarded() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        let eff1 = update(&mut state, Action::SearchInput('a'));
        assert_eq!(eff1.len(), 1);
        let req1 = state.search_req_id;

        let _eff2 = update(&mut state, Action::SearchInput('b'));
        let req2 = state.search_req_id;
        assert_ne!(req1, req2);

        // Stale reply for req1 must be ignored.
        update(
            &mut state,
            Action::LibraryLoaded {
                req_id: req1,
                tracks: vec![track_with_id(1, "Old")],
            },
        );
        assert_eq!(state.library_tracks.len(), 0);

        // Current reply for req2 is applied.
        update(
            &mut state,
            Action::LibraryLoaded {
                req_id: req2,
                tracks: vec![track_with_id(2, "New")],
            },
        );
        assert_eq!(state.library_tracks.len(), 1);
        assert_eq!(state.library_tracks[0].title, "New");
    }

    #[test]
    fn queue_selection_tracks_identity_across_refresh() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        update(
            &mut state,
            Action::QueueLoaded {
                tracks: vec![
                    track_with_id(10, "A"),
                    track_with_id(20, "B"),
                    track_with_id(30, "C"),
                ],
                cursor: Some(0),
            },
        );
        update(&mut state, Action::MoveDown);
        assert_eq!(state.queue_selected, 1);
        assert_eq!(state.queue_selected_id, Some(20));

        // Track 10 was removed; track 20 shifted to index 0.
        update(
            &mut state,
            Action::QueueLoaded {
                tracks: vec![track_with_id(20, "B"), track_with_id(30, "C")],
                cursor: Some(0),
            },
        );
        assert_eq!(state.queue_selected, 0);
        assert_eq!(state.queue_selected_id, Some(20));
    }

    #[test]
    fn modal_restores_prior_focus_on_close() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        state.focus = FocusPane::Secondary;
        update(&mut state, Action::ToggleHelp);
        assert_eq!(state.modal, Modal::Help);
        update(&mut state, Action::CloseModal);
        assert_eq!(state.modal, Modal::None);
        assert_eq!(state.focus, FocusPane::Secondary);
    }

    #[test]
    fn paused_visualizer_decays_smoothly_instead_of_vanishing() {
        let now = Instant::now();
        let mut state = AppState::new(TuiConfig::default(), now);
        state.status.state = PlaybackState::Playing;
        update(
            &mut state,
            Action::SpectrumUpdated {
                active: true,
                bands: vec![255, 128],
                backend: "cava",
            },
        );
        assert!(state.spectrum_bands[0] > 0.9);

        // Pausing (either via StatusUpdated or inactive SpectrumUpdated) preserves
        // bars and lets Tick decay them smoothly.
        state.status.state = PlaybackState::Paused;
        update(
            &mut state,
            Action::SpectrumUpdated {
                active: false,
                bands: vec![0, 0],
                backend: "cava",
            },
        );
        assert!(!state.spectrum_active);
        assert!(state.spectrum_bands[0] > 0.9);

        update(&mut state, Action::Tick(now));
        assert!(state.spectrum_bands[0] > 0.7 && state.spectrum_bands[0] < 0.9);
    }
}
