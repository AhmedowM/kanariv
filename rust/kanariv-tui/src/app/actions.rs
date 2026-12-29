use std::time::Instant;

use kanariv_ipc::model::{
    Bookmark, ConfigValue, DeviceInfo, HistoryEntry, LibraryStats, Lyrics, Playlist, QueueEntry,
    RepeatMode, Track,
};
use kanariv_ipc::reply::{DspSettingsData, EqPresetItem, Status};

use crate::config::TuiConfig;

use super::state::{CoverPayload, PaneId, Tab};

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
        daemon_build_info: Option<String>,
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
    VisualizerFrameUpdated {
        active: bool,
        bands: Vec<u8>,
        backend: &'static str,
        bass_energy: f32,
        bass_punch: f32,
        mid_punch: f32,
        high_energy: f32,
        overall_energy: f32,
        reactivity: &'static str,
    },
    DspLoaded(DspSettingsData),
    EqSelectDelta(i32),
    EqAdjust(i32),
    EqResetAll,
    OpenEqPresetsModal,
    EqPresetsLoaded(Vec<EqPresetItem>),
    EqPresetStartSave,
    EqPresetCancelSave,
    EqPresetSaveInput(char),
    EqPresetSaveBackspace,
    EqPresetDelete,
    WaveformLoaded {
        track_id: i64,
        peaks: Vec<u8>,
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
    FetchDsp,
    ApplyDsp(DspSettingsData),
    FetchEqPresets,
    SendEqPresetSave {
        name: String,
        settings: DspSettingsData,
    },
    SendEqPresetLoad(String),
    SendEqPresetDelete(String),
    FetchWaveform {
        track_id: i64,
        buckets: i32,
    },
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
