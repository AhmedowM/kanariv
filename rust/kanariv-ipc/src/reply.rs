//! Typed reply model mirroring `kanariv::ipc::toJson(const Result&)`.
//!
//! Parsing is deliberately tolerant in the same places as the C++ codec:
//! unknown fields are ignored, missing fields take their defaults, and a
//! non-array container yields an empty list. A malformed item or an unknown
//! `type` still fails (or becomes [`Reply::Other`] for the latter).

use serde::de::DeserializeOwned;
use serde_json::Value;

use crate::error::{Result, StatusCode, WireError};
use crate::model::{
    Bookmark, ConfigValue, DeviceInfo, HistoryEntry, LibraryStats, Lyrics, PlaybackState, Playlist,
    QueueEntry, RepeatMode, TagBatchEditEntryResult, TopEntity, Track,
};

/// Current playback status (`ipc::Status`).
#[derive(Clone, Debug)]
pub struct Status {
    /// Current playback state.
    pub state: PlaybackState,
    /// Current playback position in seconds.
    pub pos: f64,
    /// Current track duration in seconds.
    pub dur: f64,
    /// Output volume scalar (`0.0..=1.0+`).
    pub vol: f32,
    /// Whether output audio is muted.
    pub muted: bool,
    /// Whether shuffle mode is enabled.
    pub shuffle: bool,
    /// Active repeat mode.
    pub repeat: RepeatMode,
    /// Currently loaded track identifier (`0` if none).
    pub track_id: i64,
    /// Currently loaded track title.
    pub title: String,
    /// Currently loaded track artist.
    pub artist: String,
    /// Currently loaded track path.
    pub path: String,
    /// Number of tracks in the active queue.
    pub q_size: u64,
    /// Zero-based index of the current track in the active queue.
    pub q_idx: u64,
    /// Daemon version string.
    pub version: String,
    /// `"resumed"|"started"|"already_playing"`, empty when the daemon did not
    /// transition anything; the wire omits the key entirely when empty.
    pub transition: String,
    /// True while a non-blocking Preview audition clip is actively playing.
    pub preview_active: bool,
    /// Current playback position of the active Preview clip in seconds.
    pub preview_pos: f64,
    /// Total duration of the active Preview clip in seconds.
    pub preview_dur: f64,
    /// File path of the active Preview clip.
    pub preview_file: String,
}

impl Default for Status {
    fn default() -> Self {
        Self {
            state: PlaybackState::Stopped,
            pos: 0.0,
            dur: 0.0,
            vol: 1.0,
            muted: false,
            shuffle: false,
            repeat: RepeatMode::Off,
            track_id: 0,
            title: String::new(),
            artist: String::new(),
            path: String::new(),
            q_size: 0,
            q_idx: 0,
            version: String::new(),
            transition: String::new(),
            preview_active: false,
            preview_pos: 0.0,
            preview_dur: 0.0,
            preview_file: String::new(),
        }
    }
}

impl Status {
    /// Returns `true` when playback is paused.
    #[must_use]
    pub fn is_paused(&self) -> bool {
        self.state == PlaybackState::Paused
    }

    /// Returns `true` when playback is stopped.
    #[must_use]
    pub fn is_stopped(&self) -> bool {
        self.state == PlaybackState::Stopped
    }

    /// Returns `true` when audio is actively playing.
    #[must_use]
    pub fn is_playing(&self) -> bool {
        self.state == PlaybackState::Playing
    }

    fn from_json(j: &Value) -> Result<Self> {
        let mut status = Self::default();
        if let Some(text) = j.get("state").and_then(Value::as_str) {
            status.state = PlaybackState::from_wire(text)
                .ok_or_else(|| WireError::invalid_arg("unknown PlaybackState"))?;
        } else if let Some(value) = j.get("state_value").and_then(Value::as_i64) {
            status.state = PlaybackState::from_value(value);
        }
        if let Some(value) = j.get("pos").and_then(Value::as_f64) {
            status.pos = value;
        }
        if let Some(value) = j.get("dur").and_then(Value::as_f64) {
            status.dur = value;
        }
        if let Some(value) = j.get("vol").and_then(Value::as_f64) {
            status.vol = value as f32;
        }
        if let Some(value) = j.get("muted").and_then(Value::as_bool) {
            status.muted = value;
        }
        if let Some(value) = j.get("shuffle").and_then(Value::as_bool) {
            status.shuffle = value;
        }
        if let Some(text) = j.get("repeat").and_then(Value::as_str) {
            status.repeat = RepeatMode::from_wire(text)
                .ok_or_else(|| WireError::invalid_arg("unknown RepeatMode"))?;
        } else if let Some(value) = j.get("repeat_value").and_then(Value::as_i64) {
            status.repeat = RepeatMode::from_value(value);
        }
        if let Some(value) = j.get("track_id").and_then(Value::as_i64) {
            status.track_id = value;
        }
        if let Some(value) = j.get("q_size").and_then(Value::as_u64) {
            status.q_size = value;
        }
        if let Some(value) = j.get("q_idx").and_then(Value::as_u64) {
            status.q_idx = value;
        }
        status.title = string_field(j, "title").unwrap_or_default();
        status.artist = string_field(j, "artist").unwrap_or_default();
        status.path = string_field(j, "path").unwrap_or_default();
        status.version = string_field(j, "version").unwrap_or_default();
        status.transition = string_field(j, "transition").unwrap_or_default();
        if let Some(value) = j.get("preview_active").and_then(Value::as_bool) {
            status.preview_active = value;
        }
        if let Some(value) = j.get("preview_pos").and_then(Value::as_f64) {
            status.preview_pos = value;
        }
        if let Some(value) = j.get("preview_dur").and_then(Value::as_f64) {
            status.preview_dur = value;
        }
        status.preview_file = string_field(j, "preview_file").unwrap_or_default();
        Ok(status)
    }
}

/// One `QueueAddBatch` outcome (`ipc::QueueAddItem`).
#[derive(Clone, Debug)]
pub struct QueueAddItem {
    /// Input path or query string submitted in the batch.
    pub query: String,
    /// Absent when the query resolved to nothing.
    pub track: Option<Track>,
    /// Outcome status label (for example `"added"` or `"skipped"`).
    pub status: String,
    /// Optional diagnostic detail when an item failed or was skipped.
    pub detail: Option<String>,
}

/// One `QueueRemoveBatch` outcome (`ipc::QueueRemoveItem`).
#[derive(Clone, Debug)]
pub struct QueueRemoveItem {
    /// Selector string submitted in the batch.
    pub selector: String,
    /// Absent when the selector did not match.
    pub track: Option<Track>,
    /// Outcome status label.
    pub status: String,
    /// Optional diagnostic detail when an item failed or did not match.
    pub detail: Option<String>,
}

/// A typed daemon result. `Other` preserves replies this crate does not model.
#[derive(Clone, Debug)]
pub enum Reply {
    /// Playback status snapshot.
    Status(Status),
    /// Tracks belonging to a queue.
    QueueTracks(Vec<Track>),
    /// Per-item report for `QueueAddBatch`.
    QueueAddReport {
        /// Per-query outcomes in submission order.
        items: Vec<QueueAddItem>,
    },
    /// Per-item report for `QueueRemoveBatch`.
    QueueRemoveReport {
        /// Per-selector outcomes in submission order.
        items: Vec<QueueRemoveItem>,
    },
    /// List of known queues.
    Queues(Vec<QueueEntry>),
    /// Newly created or resolved queue metadata.
    QueueCreated {
        /// Queue identifier.
        id: i64,
        /// Queue name.
        name: String,
    },
    /// Result of loading a playlist into a queue.
    PlaylistLoaded {
        /// Target queue identifier.
        queue_id: i64,
        /// Resulting playback status.
        status: Status,
    },
    /// Current volume and mute state.
    VolumeInfo {
        /// Volume scalar.
        vol: f32,
        /// Whether output is muted.
        muted: bool,
    },
    /// Library summary (and optional detailed top-N) statistics.
    LibraryStats(LibraryStats),
    /// List of library tracks.
    Tracks(Vec<Track>),
    /// Full-text search results.
    SearchResults {
        /// Executed search query.
        query: String,
        /// Matching tracks.
        tracks: Vec<Track>,
    },
    /// Result of a library scan.
    ScanReport {
        /// Number of tracks added or updated.
        added: u64,
    },
    /// Result of a `ReplayGain` / loudness analysis pass.
    AnalyzeReport {
        /// Total candidate tracks considered.
        tracks: i64,
        /// Tracks newly analyzed.
        analyzed: i64,
        /// Tracks that failed analysis.
        failed: i64,
        /// Tracks skipped (already analyzed or unsupported).
        skipped: i64,
    },
    /// List of playlists.
    Playlists(Vec<Playlist>),
    /// Exported playlist contents.
    PlaylistData {
        /// Tracks in the playlist.
        tracks: Vec<Track>,
        /// Export format (`"json"`, `"m3u"`, `"pls"`, etc.).
        format: String,
    },
    /// Newly created playlist metadata.
    PlaylistCreated {
        /// Playlist identifier.
        id: i64,
        /// Playlist name.
        name: String,
    },
    /// Result of importing a playlist file.
    PlaylistImportReport {
        /// Target playlist identifier.
        pid: i64,
        /// Target playlist name.
        name: String,
        /// Imported tracks.
        tracks: Vec<Track>,
        /// Count of entries matched to library tracks.
        matched: u64,
        /// Count of entries skipped.
        skipped: u64,
        /// Count of duplicate entries ignored.
        duplicates: u64,
    },
    /// Result of library integrity/duplicate maintenance.
    LibraryMaintenanceReport {
        /// Total tracks checked.
        tracks_checked: u64,
        /// Tracks whose backing files were missing.
        missing_tracks: Vec<Track>,
        /// Number of duplicate fingerprint groups found.
        duplicate_groups: u64,
        /// Total duplicate tracks across groups.
        duplicate_tracks: u64,
    },
    /// Single configuration entry.
    ConfigValue(ConfigValue),
    /// All configuration entries.
    ConfigValues(Vec<ConfigValue>),
    /// Single track with optional base64-encoded cover art.
    SingleTrack {
        /// Track metadata.
        track: Track,
        /// Cover art MIME type, if present.
        cover_mime: Option<String>,
        /// Base64-encoded cover art bytes, if present.
        cover_data: Option<String>,
    },
    /// Track metadata with playback counters.
    TrackInfo {
        /// Track metadata.
        track: Track,
        /// Total play count.
        play_count: i64,
        /// Last played timestamp (Unix seconds).
        last_played: i64,
    },
    /// Single playback history entry.
    HistoryEntry(HistoryEntry),
    /// Playback history list.
    History(Vec<HistoryEntry>),
    /// List of track bookmarks.
    Bookmarks(Vec<Bookmark>),
    /// Track lyrics payload.
    Lyrics(Lyrics),
    /// Batch tag edit summary.
    TagBatchEditResult {
        /// Number of entries that succeeded.
        succeeded: u64,
        /// Number of entries that failed.
        failed: u64,
        /// Per-entry outcomes.
        results: Vec<TagBatchEditEntryResult>,
    },
    /// Available audio output devices.
    Devices(Vec<DeviceInfo>),
    /// Real-time frequency spectrum snapshot.
    Spectrum {
        /// Whether playback is actively producing audio.
        active: bool,
        /// Normalized `0..=255` band levels.
        bands: Vec<u8>,
    },
    /// Synchronized spectrum bars + raw-PCM reactivity signals.
    VisualizerFrame {
        /// Whether playback is actively producing audio.
        active: bool,
        /// Normalized `0..=255` band levels from the chosen backend.
        bands: Vec<u8>,
        /// Sustained sub-bass energy (`30..120 Hz`) in `0.0..=1.0`.
        bass_energy: f32,
        /// Transient sub-bass kick/drop punch in `0.0..=1.0`.
        bass_punch: f32,
        /// Transient snare/mid punch (`150..500 Hz`) in `0.0..=1.0`.
        mid_punch: f32,
        /// Treble/hi-hat shimmer (`>= 4 kHz`) in `0.0..=1.0`.
        high_energy: f32,
        /// Slow-tracked loudness baseline in `0.0..=1.0`.
        overall_energy: f32,
        /// Active bar backend label (`"cava"`, `"smart"`, or `"fft"`).
        backend: String,
        /// Active reactivity preset label (`"calm"`, `"balanced"`, or `"punchy"`).
        reactivity: String,
    },
    /// Real-time multi-feature audio analysis snapshot (bands, HPSS, onsets, descriptors, beat).
    AudioFeatures(AudioFeaturesData),
    /// Current inline DSP settings snapshot.
    DspSettings(DspSettingsData),
    /// Saved equalizer presets list.
    EqPresets(Vec<EqPresetItem>),
    /// Daemon C++ library and build metadata JSON.
    BuildInfo(String),
    /// Downsampled waveform overview peaks (`0..=255`).
    WaveformData(WaveformOverviewData),
    FolderPrefsResult(FolderPrefsListData),
    DuplicatesResult(DuplicatesListData),
    ListeningRecapResult(ListeningRecapData),
    /// Empty acknowledgement reply.
    Empty,
    /// Unrecognized reply `type` preserved via [`Payload::json`].
    Other,
}

/// Real-time multi-feature audio analysis payload returned by `AudioFeaturesReq`.
#[derive(Clone, Debug, Default, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
#[allow(clippy::struct_excessive_bools)]
pub struct AudioFeaturesData {
    /// Whether playback is actively producing audio.
    pub active: bool,
    /// Instantaneous 6 musical band energies (`subBass..air`).
    pub bands: [f32; 6],
    /// Asymmetric attack/release envelopes for the 6 bands.
    pub envelopes: [f32; 6],
    /// HPSS harmonic-masked band energies (synths/vocals/pads).
    pub harmonic_bands: [f32; 6],
    /// HPSS percussive-masked band energies (drums/transients).
    pub percussive_bands: [f32; 6],
    /// Total HPSS harmonic energy.
    pub harmonic_energy: f32,
    /// Total HPSS percussive energy.
    pub percussive_energy: f32,
    /// Ratio of harmonic to total energy (`0..=1`).
    pub harmonic_ratio: f32,
    /// Kick onset strength.
    pub kick_strength: f32,
    /// Kick onset trigger flag.
    pub kick_triggered: bool,
    /// Snare onset strength.
    pub snare_strength: f32,
    /// Snare onset trigger flag.
    pub snare_triggered: bool,
    /// Hi-hat onset strength.
    pub hat_strength: f32,
    /// Hi-hat onset trigger flag.
    pub hat_triggered: bool,
    /// Overall spectral flux onset strength.
    pub overall_strength: f32,
    /// Overall onset trigger flag.
    pub overall_triggered: bool,
    /// Spectral centroid in Hz (brightness).
    pub centroid_hz: f32,
    /// Spectral flatness (`0..=1`, tonal vs noisy).
    pub flatness: f32,
    /// 85% spectral rolloff frequency in Hz.
    pub rolloff_hz: f32,
    /// Time-domain RMS amplitude.
    pub rms: f32,
    /// Time-domain peak amplitude.
    pub peak: f32,
    /// Peak-to-RMS crest factor.
    pub crest_factor: f32,
    /// Estimated tempo in BPM (`0` when undetermined).
    pub bpm: f32,
    /// Beat tracker confidence (`0..=1`).
    pub beat_confidence: f32,
    /// Beat cycle phase (`0..1`).
    pub beat_phase: f32,
    /// Monotonic frame index.
    pub frame_index: u64,
}

/// Parametric EQ band descriptor carried by `DspSet` / `DspSettings`.
#[derive(Clone, Debug, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct ParametricBand {
    /// Filter shape: `peaking|lowshelf|highshelf|lowpass|highpass|bandpass|notch`.
    #[serde(rename = "type")]
    pub filter_type: String,
    /// Center/cutoff frequency in Hz (`20..=20000`).
    pub frequency_hz: f64,
    /// Quality factor (`0.1..=20.0`).
    pub q: f64,
    /// Gain in dB (`-24..=24`).
    pub gain_db: f64,
    /// Whether this band is active.
    pub enabled: bool,
}

impl Default for ParametricBand {
    fn default() -> Self {
        Self {
            filter_type: "peaking".to_string(),
            frequency_hz: 1000.0,
            q: std::f64::consts::FRAC_1_SQRT_2,
            gain_db: 0.0,
            enabled: true,
        }
    }
}

/// Downsampled normalized waveform overview payload returned by `WaveformGet`.
#[derive(Clone, Debug, Default, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct WaveformOverviewData {
    /// Track file path.
    pub path: String,
    /// Total decoded PCM frames.
    pub total_frames: u64,
    /// Peak sample amplitude across the track.
    pub global_peak: f32,
    /// Normalized `0..=255` peak buckets.
    pub peaks: Vec<u8>,
}

/// Inline DSP settings payload returned by `DspGet` / `DspSet` / `EqPresetLoad`.
#[derive(Clone, Debug, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
#[allow(clippy::struct_excessive_bools)]
pub struct DspSettingsData {
    /// Enable ISO 10-band graphic EQ.
    pub eq_enabled: bool,
    /// Enable soft-knee peak limiter.
    pub limiter_enabled: bool,
    /// Preamp gain in dB (`-36..=24`).
    pub preamp_db: f64,
    /// 10 ISO band gains in dB (`-24..=24`).
    pub gains_db: [f64; 10],
    /// Stereo balance (`-1.0..=1.0`).
    pub balance: f32,
    /// Downmix output to mono.
    pub mono: bool,
    /// Bauer bs2b crossfeed preset (`0..=3`).
    pub crossfeed_preset: i32,
    /// WSOLA pitch-preserving playback speed (`0.5..=2.0`).
    pub speed: f64,
    /// Independent pitch shift in semitones (`-12.0..=12.0`).
    pub pitch_semitones: f64,
    /// Enable series parametric EQ stage.
    pub parametric_enabled: bool,
    /// Series parametric EQ bands.
    pub parametric_bands: Vec<ParametricBand>,
}

impl Default for DspSettingsData {
    fn default() -> Self {
        Self {
            eq_enabled: false,
            limiter_enabled: true,
            preamp_db: 0.0,
            gains_db: [0.0; 10],
            balance: 0.0,
            mono: false,
            crossfeed_preset: 0,
            speed: 1.0,
            pitch_semitones: 0.0,
            parametric_enabled: false,
            parametric_bands: Vec::new(),
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct FolderPrefsItem {
    pub path: String,
    pub remember_position: bool,
    pub excluded: bool,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct FolderPrefsListData {
    pub items: Vec<FolderPrefsItem>,
}

#[derive(Clone, Debug, Default, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct DuplicateTrackItem {
    pub id: i64,
    pub path: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration: f64,
    pub size: i64,
}

#[derive(Clone, Debug, Default, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct DuplicateGroupItem {
    pub key: String,
    pub tracks: Vec<DuplicateTrackItem>,
}

#[derive(Clone, Debug, Default, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct DuplicatesListData {
    pub groups: Vec<DuplicateGroupItem>,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct DailyListeningItem {
    pub day_epoch_ms: i64,
    pub listen_ms: i64,
    pub play_count: i32,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct RecapTopEntityItem {
    pub name: String,
    pub plays: i64,
}

#[derive(Clone, Debug, Default, PartialEq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct ListeningRecapData {
    pub from_ms: i64,
    pub to_ms: i64,
    pub total_listen_ms: i64,
    pub total_plays: i32,
    pub unique_tracks: i32,
    pub unique_artists: i32,
    pub current_streak_days: i32,
    pub longest_streak_days: i32,
    pub peak_hour: i32,
    pub daily: Vec<DailyListeningItem>,
    pub top_artists: Vec<RecapTopEntityItem>,
    pub top_albums: Vec<RecapTopEntityItem>,
    pub top_genres: Vec<RecapTopEntityItem>,
}

/// Saved equalizer preset entry from SQLite `eq_presets`.
#[derive(Clone, Debug, Default, PartialEq, Eq, serde::Deserialize, serde::Serialize)]
#[serde(default)]
pub struct EqPresetItem {
    /// Database row identifier.
    pub id: i64,
    /// Unique preset name.
    pub name: String,
    /// JSON array of 10 band gain values in dB.
    pub bands_json: String,
}

/// A parsed reply plus the original result JSON.
///
/// `json` is the untouched `result` value, so JSON mode can re-emit fields
/// this crate does not model.
#[derive(Clone, Debug)]
pub struct Payload {
    /// Raw JSON `result` object from the daemon envelope.
    pub json: Value,
    /// Parsed typed reply variant.
    pub reply: Reply,
}

impl Payload {
    /// Parses a `result` object into a typed reply.
    ///
    /// # Errors
    /// Returns `InvalidArg` for a missing/malformed `type` or an unknown
    /// state/repeat spelling, and `Corrupt` for malformed member values.
    pub fn from_json(value: &Value) -> Result<Self> {
        Ok(Self {
            json: value.clone(),
            reply: Reply::from_json(value)?,
        })
    }

    /// Returns the inner [`Status`] if `self.reply` is [`Reply::Status`].
    #[must_use]
    pub fn status(&self) -> Option<&Status> {
        match &self.reply {
            Reply::Status(status) => Some(status),
            _ => None,
        }
    }
}

impl Reply {
    #[allow(clippy::too_many_lines)]
    fn from_json(j: &Value) -> Result<Self> {
        let type_name = j
            .get("type")
            .and_then(Value::as_str)
            .ok_or_else(|| WireError::invalid_arg("missing Result type"))?;
        match type_name {
            "Status" => Ok(Self::Status(Status::from_json(j)?)),
            "QueueTracks" => Ok(Self::QueueTracks(track_array(j, "tracks")?)),
            "QueueAddReport" => Ok(Self::QueueAddReport {
                items: queue_add_items(j)?,
            }),
            "QueueRemoveReport" => Ok(Self::QueueRemoveReport {
                items: queue_remove_items(j)?,
            }),
            "Queues" => Ok(Self::Queues(array(j, "queues")?)),
            "QueueCreated" => Ok(Self::QueueCreated {
                id: i64_field(j, "id"),
                name: string_field(j, "name").unwrap_or_default(),
            }),
            "PlaylistLoaded" => Ok(Self::PlaylistLoaded {
                queue_id: i64_field(j, "queue_id"),
                status: match j.get("status") {
                    Some(value) => Status::from_json(value)?,
                    None => Status::default(),
                },
            }),
            "VolumeInfo" => Ok(Self::VolumeInfo {
                vol: f64_field(j, "vol").unwrap_or(1.0) as f32,
                muted: bool_field(j, "muted").unwrap_or(false),
            }),
            "LibraryStats" => Ok(Self::LibraryStats(library_stats(j, false)?)),
            "LibraryStatsDetailed" => Ok(Self::LibraryStats(library_stats(j, true)?)),
            "Tracks" => Ok(Self::Tracks(track_array(j, "tracks")?)),
            "SearchResults" => Ok(Self::SearchResults {
                query: string_field(j, "query").unwrap_or_default(),
                tracks: track_array(j, "tracks")?,
            }),
            "ScanReport" => Ok(Self::ScanReport {
                added: u64_field(j, "added"),
            }),
            "AnalyzeReport" => Ok(Self::AnalyzeReport {
                tracks: i64_field(j, "tracks"),
                analyzed: i64_field(j, "analyzed"),
                failed: i64_field(j, "failed"),
                skipped: i64_field(j, "skipped"),
            }),
            "Playlists" => Ok(Self::Playlists(array(j, "playlists")?)),
            "PlaylistData" => Ok(Self::PlaylistData {
                tracks: track_array(j, "tracks")?,
                format: string_field(j, "format").unwrap_or_default(),
            }),
            "PlaylistCreated" => Ok(Self::PlaylistCreated {
                id: i64_field(j, "id"),
                name: string_field(j, "name").unwrap_or_default(),
            }),
            "PlaylistImportReport" => Ok(Self::PlaylistImportReport {
                pid: i64_field(j, "pid"),
                name: string_field(j, "name").unwrap_or_default(),
                tracks: track_array(j, "tracks")?,
                matched: u64_field(j, "matched"),
                skipped: u64_field(j, "skipped"),
                duplicates: u64_field(j, "duplicates"),
            }),
            "LibraryMaintenanceReport" => Ok(Self::LibraryMaintenanceReport {
                tracks_checked: u64_field(j, "tracks_checked"),
                missing_tracks: track_array(j, "missing_tracks")?,
                duplicate_groups: u64_field(j, "duplicate_groups"),
                duplicate_tracks: u64_field(j, "duplicate_tracks"),
            }),
            "ConfigValue" => Ok(Self::ConfigValue(ConfigValue {
                key: string_field(j, "key").unwrap_or_default(),
                value: string_field(j, "value").unwrap_or_default(),
            })),
            "ConfigValues" => Ok(Self::ConfigValues(array(j, "values")?)),
            "SingleTrack" => Ok(Self::SingleTrack {
                track: normalize_track(track_field(j, "track")?),
                cover_mime: string_field(j, "cover_mime"),
                cover_data: string_field(j, "cover_data"),
            }),
            "TrackInfo" => Ok(Self::TrackInfo {
                track: normalize_track(track_field(j, "track")?),
                play_count: i64_field(j, "play_count"),
                last_played: i64_field(j, "last_played"),
            }),
            "HistoryEntry" => Ok(Self::HistoryEntry(
                serde_json::from_value(j.clone())
                    .map_err(|err| WireError::corrupt(format!("malformed HistoryEntry: {err}")))?,
            )),
            "History" => Ok(Self::History(array(j, "entries")?)),
            "Bookmarks" => Ok(Self::Bookmarks(array(j, "entries")?)),
            "Lyrics" => Ok(Self::Lyrics(serde_json::from_value(j.clone()).map_err(
                |err| WireError::corrupt(format!("malformed Lyrics: {err}")),
            )?)),
            "TagBatchEditResult" => Ok(Self::TagBatchEditResult {
                succeeded: u64_field(j, "succeeded"),
                failed: u64_field(j, "failed"),
                results: array(j, "results")?,
            }),
            "Devices" => Ok(Self::Devices(array(j, "devices")?)),
            "Spectrum" => Ok(Self::Spectrum {
                active: bool_field(j, "active").unwrap_or(false),
                bands: array(j, "bands")?,
            }),
            "VisualizerFrame" => {
                let f32_field = |key: &str| {
                    j.get(key)
                        .and_then(Value::as_f64)
                        .map_or(0.0_f32, |v| v as f32)
                };
                Ok(Self::VisualizerFrame {
                    active: bool_field(j, "active").unwrap_or(false),
                    bands: array(j, "bands")?,
                    bass_energy: f32_field("bass_energy"),
                    bass_punch: f32_field("bass_punch"),
                    mid_punch: f32_field("mid_punch"),
                    high_energy: f32_field("high_energy"),
                    overall_energy: f32_field("overall_energy"),
                    backend: j
                        .get("backend")
                        .and_then(Value::as_str)
                        .unwrap_or("cava")
                        .to_string(),
                    reactivity: j
                        .get("reactivity")
                        .and_then(Value::as_str)
                        .unwrap_or("balanced")
                        .to_string(),
                })
            }
            "AudioFeatures" => Ok(Self::AudioFeatures(
                serde_json::from_value(j.clone())
                    .map_err(|err| WireError::corrupt(format!("malformed AudioFeatures: {err}")))?,
            )),
            "DspSettings" => Ok(Self::DspSettings(
                serde_json::from_value(j.clone())
                    .map_err(|err| WireError::corrupt(format!("malformed DspSettings: {err}")))?,
            )),
            "EqPresets" => Ok(Self::EqPresets(array(j, "presets")?)),
            "BuildInfo" => Ok(Self::BuildInfo(
                j.get("json")
                    .and_then(Value::as_str)
                    .unwrap_or_default()
                    .to_string(),
            )),
            "WaveformData" => Ok(Self::WaveformData(
                serde_json::from_value(j.clone())
                    .map_err(|err| WireError::corrupt(format!("malformed WaveformData: {err}")))?,
            )),
            "FolderPrefsResult" => Ok(Self::FolderPrefsResult(
                serde_json::from_value(j.clone()).map_err(|err| {
                    WireError::corrupt(format!("malformed FolderPrefsResult: {err}"))
                })?,
            )),
            "DuplicatesResult" => Ok(Self::DuplicatesResult(
                serde_json::from_value(j.clone()).map_err(|err| {
                    WireError::corrupt(format!("malformed DuplicatesResult: {err}"))
                })?,
            )),
            "ListeningRecapResult" => Ok(Self::ListeningRecapResult(
                serde_json::from_value(j.clone()).map_err(|err| {
                    WireError::corrupt(format!("malformed ListeningRecapResult: {err}"))
                })?,
            )),
            "Empty" => Ok(Self::Empty),
            _ => Ok(Self::Other),
        }
    }
}

fn library_stats(j: &Value, detailed: bool) -> Result<LibraryStats> {
    let mut stats = LibraryStats {
        tracks: u64_field(j, "tracks"),
        queues: u64_field(j, "queues"),
        playlists: u64_field(j, "playlists"),
        total_duration_ms: i64_field(j, "total_duration_ms"),
        total_play_time_ms: i64_field(j, "total_play_time_ms"),
        ..LibraryStats::default()
    };
    stats.top_tracks = optional_track_array(j, "top_tracks")?;
    stats.top_albums = optional_array::<TopEntity>(j, "top_albums")?;
    stats.top_genres = optional_array::<TopEntity>(j, "top_genres")?;
    stats.top_artists = optional_array::<TopEntity>(j, "top_artists")?;
    if detailed && stats.top_tracks.is_none() {
        stats.top_tracks = Some(Vec::new());
    }
    Ok(stats)
}

/// Mirrors `trackFromJson`: unknown `library_id` defaults to 1 and a `path`
/// source fills its empty key/display name from the track path.
fn normalize_track(mut track: Track) -> Track {
    if track.library_id == 0 {
        track.library_id = 1;
    }
    if track.source.kind == "path" {
        if track.source.key.is_empty() {
            track.source.key.clone_from(&track.path);
        }
        if track.source.display_name.is_empty() {
            track.source.display_name.clone_from(&track.path);
        }
    }
    track
}

fn track_array(j: &Value, key: &str) -> Result<Vec<Track>> {
    Ok(array(j, key)?.into_iter().map(normalize_track).collect())
}

fn optional_track_array(j: &Value, key: &str) -> Result<Option<Vec<Track>>> {
    match j.get(key) {
        Some(Value::Array(_)) => track_array(j, key).map(Some),
        _ => Ok(None),
    }
}

fn array<T: DeserializeOwned>(j: &Value, key: &str) -> Result<Vec<T>> {
    match j.get(key) {
        Some(Value::Array(items)) => items
            .iter()
            .map(|item| {
                serde_json::from_value(item.clone())
                    .map_err(|err| WireError::corrupt(format!("malformed {key}: {err}")))
            })
            .collect(),
        _ => Ok(Vec::new()),
    }
}

fn optional_array<T: DeserializeOwned>(j: &Value, key: &str) -> Result<Option<Vec<T>>> {
    match j.get(key) {
        Some(Value::Array(_)) => array(j, key).map(Some),
        _ => Ok(None),
    }
}

fn queue_add_items(j: &Value) -> Result<Vec<QueueAddItem>> {
    let mut items = Vec::new();
    for item in report_item_objects(j) {
        items.push(QueueAddItem {
            query: string_field(&item, "query").unwrap_or_default(),
            track: report_item_track(&item)?,
            status: string_field(&item, "status").unwrap_or_default(),
            detail: string_field(&item, "detail"),
        });
    }
    Ok(items)
}

fn queue_remove_items(j: &Value) -> Result<Vec<QueueRemoveItem>> {
    let mut items = Vec::new();
    for item in report_item_objects(j) {
        items.push(QueueRemoveItem {
            selector: string_field(&item, "selector").unwrap_or_default(),
            track: report_item_track(&item)?,
            status: string_field(&item, "status").unwrap_or_default(),
            detail: string_field(&item, "detail"),
        });
    }
    Ok(items)
}

fn report_item_objects(j: &Value) -> Vec<Value> {
    match j.get("items") {
        Some(Value::Array(items)) => items.clone(),
        _ => Vec::new(),
    }
}

/// C++ omits `track` when the entry did not resolve; a present non-object is
/// treated as absent rather than fatal, matching the crate's tolerant parsing.
fn report_item_track(item: &Value) -> Result<Option<Track>> {
    match item.get("track") {
        Some(Value::Object(_)) => Ok(Some(normalize_track(track_field(item, "track")?))),
        _ => Ok(None),
    }
}

fn track_field(j: &Value, key: &str) -> Result<Track> {
    match j.get(key) {
        Some(value @ Value::Object(_)) => serde_json::from_value(value.clone())
            .map_err(|err| WireError::corrupt(format!("malformed {key}: {err}"))),
        _ => Ok(Track::default()),
    }
}

fn string_field(j: &Value, key: &str) -> Option<String> {
    j.get(key).and_then(Value::as_str).map(ToString::to_string)
}

fn bool_field(j: &Value, key: &str) -> Option<bool> {
    j.get(key).and_then(Value::as_bool)
}

fn i64_field(j: &Value, key: &str) -> i64 {
    j.get(key).and_then(Value::as_i64).unwrap_or_default()
}

fn u64_field(j: &Value, key: &str) -> u64 {
    j.get(key).and_then(Value::as_u64).unwrap_or_default()
}

fn f64_field(j: &Value, key: &str) -> Option<f64> {
    j.get(key).and_then(Value::as_f64)
}

fn error_from_json(value: &Value) -> WireError {
    let code = value
        .get("code")
        .and_then(Value::as_str)
        .map(StatusCode::from_wire)
        .or_else(|| {
            value
                .get("code_value")
                .and_then(Value::as_u64)
                .map(|v| StatusCode::from_value(u8::try_from(v).unwrap_or(255)))
        })
        .unwrap_or(StatusCode::Internal);
    WireError::new(code, string_field(value, "message").unwrap_or_default())
}

/// Parses a framed reply body, mapping `ok:false` to a [`WireError`].
///
/// # Errors
/// Fails on malformed JSON (`Corrupt`), a missing `result` (`InvalidArg`),
/// a daemon error object, or a malformed typed result.
pub fn parse_reply(bytes: &[u8]) -> Result<Payload> {
    let json: Value = serde_json::from_slice(bytes)
        .map_err(|err| WireError::corrupt(format!("malformed reply: {err}")))?;
    let ok = json
        .get("ok")
        .and_then(Value::as_bool)
        .unwrap_or_else(|| json.get("error").is_none());
    if !ok {
        let error = json
            .get("error")
            .or_else(|| json.get("result"))
            .ok_or_else(|| WireError::invalid_arg("missing error"))?;
        return Err(error_from_json(error));
    }
    let result = json
        .get("result")
        .ok_or_else(|| WireError::invalid_arg("missing result"))?;
    Payload::from_json(result)
}

/// Parses a JSON or Binary wire frame, returning `(Payload, Option<raw_cover_bytes>)`.
///
/// # Errors
/// Fails on malformed payloads, truncated binary frames, or daemon error replies.
pub fn parse_frame_with_cover(frame: crate::frame::Frame) -> Result<(Payload, Option<Vec<u8>>)> {
    match frame {
        crate::frame::Frame::Json(bytes) => parse_reply(&bytes).map(|p| (p, None)),
        crate::frame::Frame::Binary(bytes) => {
            if bytes.len() < 5 {
                return Err(WireError::corrupt("binary frame too short"));
            }
            let kind = bytes[4];
            match kind {
                1 => {
                    if bytes.len() < 6 {
                        return Err(WireError::corrupt("binary spectrum frame too short"));
                    }
                    let active = bytes[5] != 0;
                    let bands = bytes[6..].to_vec();
                    Ok((
                        Payload {
                            json: Value::Null,
                            reply: Reply::Spectrum { active, bands },
                        },
                        None,
                    ))
                }
                2 => {
                    if bytes.len() < 9 {
                        return Err(WireError::corrupt("binary cover frame too short"));
                    }
                    let meta_len =
                        u32::from_be_bytes([bytes[5], bytes[6], bytes[7], bytes[8]]) as usize;
                    let meta_end = 9usize
                        .checked_add(meta_len)
                        .ok_or_else(|| WireError::corrupt("binary cover meta length overflow"))?;
                    if meta_end > bytes.len() {
                        return Err(WireError::corrupt("binary cover meta truncated"));
                    }
                    let meta_val: Value =
                        serde_json::from_slice(&bytes[9..meta_end]).map_err(|err| {
                            WireError::corrupt(format!("malformed cover meta: {err}"))
                        })?;
                    let payload = Payload::from_json(&meta_val)?;
                    let cover = bytes[meta_end..].to_vec();
                    Ok((payload, Some(cover)))
                }
                3 => {
                    if bytes.len() < 28 {
                        return Err(WireError::corrupt("binary visualizer frame too short"));
                    }
                    let active = bytes[5] != 0;
                    let backend = match bytes[6] {
                        1 => "fft",
                        2 => "smart",
                        _ => "cava",
                    }
                    .to_string();
                    let reactivity = match bytes[7] {
                        0 => "calm",
                        2 => "punchy",
                        _ => "balanced",
                    }
                    .to_string();
                    let read_f32 = |off: usize| -> f32 {
                        f32::from_le_bytes([
                            bytes[off],
                            bytes[off + 1],
                            bytes[off + 2],
                            bytes[off + 3],
                        ])
                    };
                    let bass_energy = read_f32(8);
                    let bass_punch = read_f32(12);
                    let mid_punch = read_f32(16);
                    let high_energy = read_f32(20);
                    let overall_energy = read_f32(24);
                    let bands = bytes[28..].to_vec();
                    Ok((
                        Payload {
                            json: Value::Null,
                            reply: Reply::VisualizerFrame {
                                active,
                                bands,
                                bass_energy,
                                bass_punch,
                                mid_punch,
                                high_energy,
                                overall_energy,
                                backend,
                                reactivity,
                            },
                        },
                        None,
                    ))
                }
                other => Err(WireError::corrupt(format!(
                    "unknown binary frame kind: {other}"
                ))),
            }
        }
    }
}
