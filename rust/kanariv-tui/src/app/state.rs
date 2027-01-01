use std::sync::Arc;
use std::time::{Duration, Instant};

use image::DynamicImage;

use kanariv_ipc::model::{
    Bookmark, ConfigValue, DeviceInfo, HistoryEntry, LibraryStats, Lyrics, PlaybackState, Playlist,
    QueueEntry, Track,
};
use kanariv_ipc::reply::{DspSettingsData, EqPresetItem, Status};

use crate::config::TuiConfig;

/// Top-level navigation tabs.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Tab {
    #[default]
    NowPlaying,
    Library,
    Playlists,
    Stats,
    Settings,
    Eq,
}

impl Tab {
    pub const ALL: [Self; 6] = [
        Self::NowPlaying,
        Self::Library,
        Self::Playlists,
        Self::Stats,
        Self::Settings,
        Self::Eq,
    ];

    #[must_use]
    pub const fn title(self) -> &'static str {
        match self {
            Self::NowPlaying => "Now Playing",
            Self::Library => "Library",
            Self::Playlists => "Playlists",
            Self::Stats => "Stats",
            Self::Settings => "Settings",
            Self::Eq => "EQ",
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
            Self::Eq => 5,
        }
    }

    #[must_use]
    pub const fn next(self) -> Self {
        match self {
            Self::NowPlaying => Self::Library,
            Self::Library => Self::Playlists,
            Self::Playlists => Self::Stats,
            Self::Stats => Self::Settings,
            Self::Settings => Self::Eq,
            Self::Eq => Self::NowPlaying,
        }
    }

    #[must_use]
    pub const fn prev(self) -> Self {
        match self {
            Self::NowPlaying => Self::Eq,
            Self::Library => Self::NowPlaying,
            Self::Playlists => Self::Library,
            Self::Stats => Self::Playlists,
            Self::Settings => Self::Stats,
            Self::Eq => Self::Settings,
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
    EqControls,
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
    pub target: String,
    pub libs: String,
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
            target: String::new(),
            libs: String::new(),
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
        pick("target", &mut info.target);
        pick("libs", &mut info.libs);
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
            Tab::Eq => &[Self::EqControls],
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
    EqPresets,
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
    pub vis_bass_energy: f32,
    pub vis_bass_punch: f32,
    pub vis_mid_punch: f32,
    pub vis_high_energy: f32,
    pub vis_overall_energy: f32,
    pub active_vis_reactivity: &'static str,
    pub visualizer_maximized: bool,
    pub dsp: DspSettingsData,
    pub eq_selected: usize,
    pub eq_presets: Vec<EqPresetItem>,
    pub eq_preset_selected: usize,
    pub eq_preset_saving: bool,
    pub eq_preset_name_input: String,
    pub waveform_track_id: i64,
    pub waveform_peaks: Vec<u8>,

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
    pub daemon_build_info: Option<BuildInfo>,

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
            vis_bass_energy: 0.0,
            vis_bass_punch: 0.0,
            vis_mid_punch: 0.0,
            vis_high_energy: 0.0,
            vis_overall_energy: 0.0,
            active_vis_reactivity: "balanced",
            visualizer_maximized: false,
            dsp: DspSettingsData::default(),
            eq_selected: 0,
            eq_presets: Vec::new(),
            eq_preset_selected: 0,
            eq_preset_saving: false,
            eq_preset_name_input: String::new(),
            waveform_track_id: 0,
            waveform_peaks: Vec::new(),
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
            daemon_build_info: None,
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
