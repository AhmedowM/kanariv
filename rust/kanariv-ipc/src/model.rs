//! Shared wire records, mirroring `kanariv::types` and `utils/record_json.cpp`.

use std::fmt;

use serde::{Deserialize, Serialize};

/// Playback state as it appears on the wire ("Stopped", "Ready", ...).
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
pub enum PlaybackState {
    /// No track loaded and output is stopped.
    #[default]
    Stopped,
    /// Track is loaded and ready to start playback.
    Ready,
    /// Audio is actively playing.
    Playing,
    /// Playback is paused at the current position.
    Paused,
    /// `PlaybackState::Error`, numeric value 4. The engine never parks it in a
    /// `Status` today, but the wire vocabulary and `state_value` carry it.
    Error,
    /// Numeric value outside the C++ enum range (renders as `"Unknown"`).
    ///
    /// `as_value` reports 5 for it, which is this enum's own spelling: the C++
    /// emits whatever raw integer it parsed, and that number is not preserved
    /// once the value has been classified as unknown.
    Unknown,
}

impl PlaybackState {
    /// Returns the wire string representation (`"Stopped"`, `"Ready"`, `"Playing"`, `"Paused"`, `"Error"`, or `"Unknown"`).
    #[must_use]
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Stopped => "Stopped",
            Self::Ready => "Ready",
            Self::Playing => "Playing",
            Self::Paused => "Paused",
            Self::Error => "Error",
            Self::Unknown => "Unknown",
        }
    }

    /// `std::to_underlying`, which the reply emits next to the name.
    #[must_use]
    pub fn as_value(self) -> i64 {
        match self {
            Self::Stopped => 0,
            Self::Ready => 1,
            Self::Playing => 2,
            Self::Paused => 3,
            Self::Error => 4,
            Self::Unknown => 5,
        }
    }

    /// Parses a symbolic wire state string, returning `None` if unrecognized.
    #[must_use]
    pub fn from_wire(text: &str) -> Option<Self> {
        match text {
            "Stopped" => Some(Self::Stopped),
            "Ready" => Some(Self::Ready),
            "Playing" => Some(Self::Playing),
            "Paused" => Some(Self::Paused),
            "Error" => Some(Self::Error),
            _ => None,
        }
    }

    /// Converts a numeric state value from the wire, returning [`PlaybackState::Unknown`] if out of range.
    #[must_use]
    pub fn from_value(value: i64) -> Self {
        match value {
            0 => Self::Stopped,
            1 => Self::Ready,
            2 => Self::Playing,
            3 => Self::Paused,
            4 => Self::Error,
            _ => Self::Unknown,
        }
    }
}

impl fmt::Display for PlaybackState {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Queue advancement mode as it appears on the wire ("Off", "All", "One").
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub enum RepeatMode {
    /// Stop at the end of the queue.
    #[default]
    Off,
    /// Wrap around to the start of the queue after the last track.
    All,
    /// Repeat the current track indefinitely.
    One,
    /// Numeric value outside the C++ enum range (renders as `"Unknown"`).
    Unknown,
}

impl RepeatMode {
    /// Returns the wire string representation (`"Off"`, `"All"`, `"One"`, or `"Unknown"`).
    #[must_use]
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Off => "Off",
            Self::All => "All",
            Self::One => "One",
            Self::Unknown => "Unknown",
        }
    }

    /// `std::to_underlying` for the `repeat_value` companion key.
    #[must_use]
    pub fn as_value(self) -> i64 {
        match self {
            Self::Off => 0,
            Self::All => 1,
            Self::One => 2,
            Self::Unknown => 3,
        }
    }

    /// Parses a symbolic wire repeat mode string, returning `None` if unrecognized.
    #[must_use]
    pub fn from_wire(text: &str) -> Option<Self> {
        match text {
            "Off" => Some(Self::Off),
            "All" => Some(Self::All),
            "One" => Some(Self::One),
            _ => None,
        }
    }

    /// Converts a numeric repeat mode value from the wire, returning [`RepeatMode::Unknown`] if out of range.
    #[must_use]
    pub fn from_value(value: i64) -> Self {
        match value {
            0 => Self::Off,
            1 => Self::All,
            2 => Self::One,
            _ => Self::Unknown,
        }
    }
}

impl fmt::Display for RepeatMode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Durable source identity attached to a track.
#[derive(Clone, Debug, PartialEq, Deserialize)]
#[serde(default)]
pub struct SourceRef {
    /// Source kind (for example `"path"` or `"android-document"`).
    pub kind: String,
    /// Opaque, stable source key within `kind`.
    pub key: String,
    /// Human-readable display label for the source.
    pub display_name: String,
    /// Whether the underlying media source is currently reachable.
    pub available: bool,
}

impl Default for SourceRef {
    fn default() -> Self {
        Self {
            kind: "path".to_string(),
            key: String::new(),
            display_name: String::new(),
            available: true,
        }
    }
}

/// A library track row (`utils::trackToJson` / `trackFromJson`).
///
/// `fingerprint` is kept as the wire's lowercase hex string; the C++ codec
/// decodes it into 32 bytes. Missing fields fall back to the C++ defaults.
#[derive(Clone, Debug, PartialEq, Deserialize)]
#[serde(default)]
pub struct Track {
    /// Database row identifier.
    pub id: i64,
    /// File size in bytes.
    pub size: i64,
    /// File modification timestamp (Unix seconds).
    pub mtime: i64,
    /// Track duration in seconds.
    pub duration: f64,
    /// `ReplayGain` in dB, as written by the `library analyze` pass
    /// (`trackToJson`).
    pub replay_gain_track: f64,
    /// Album `ReplayGain` in dB (`trackToJson`).
    pub replay_gain_album: f64,
    /// Audio sample rate in Hz.
    pub sample_rate: u32,
    /// Number of audio channels.
    pub channels: u32,
    /// Audio bitrate in kbps (or 0 if unknown).
    pub bitrate: i32,
    /// Release year (0 if unset).
    pub year: i32,
    /// Track number within the disc/album (0 if unset).
    pub track_num: i32,
    /// Disc number (0 if unset).
    pub disc_num: i32,
    /// User rating (0..5).
    pub rating: i32,
    /// Total completed/recorded play count.
    pub play_count: i64,
    /// Timestamp of last playback (Unix seconds).
    pub last_played: i64,
    /// Timestamp when the track was added to the library (Unix seconds).
    pub date_added: i64,
    /// Timestamp when the track was last scanned (Unix seconds).
    pub last_scanned: i64,
    /// Whether the track has unsynced local edits or needs re-indexing.
    pub dirty: bool,
    /// Owning library identifier.
    pub library_id: i64,
    /// Content fingerprint as a lowercase hex string.
    pub fingerprint: String,
    /// Filesystem path or source URI.
    pub path: String,
    /// Durable source descriptor.
    pub source: SourceRef,
    /// Track title.
    pub title: String,
    /// Track artist.
    pub artist: String,
    /// Album title.
    pub album: String,
    /// Album artist.
    pub album_artist: String,
    /// Genre name.
    pub genre: String,
    /// Cached cover art path, if extracted.
    pub cover_art_path: String,
}

impl Default for Track {
    fn default() -> Self {
        Self {
            id: 0,
            size: 0,
            mtime: 0,
            duration: 0.0,
            replay_gain_track: 0.0,
            replay_gain_album: 0.0,
            sample_rate: 0,
            channels: 0,
            bitrate: 0,
            year: 0,
            track_num: 0,
            disc_num: 0,
            rating: 0,
            play_count: 0,
            last_played: 0,
            date_added: 0,
            last_scanned: 0,
            dirty: false,
            library_id: 1,
            fingerprint: String::new(),
            path: String::new(),
            source: SourceRef::default(),
            title: String::new(),
            artist: String::new(),
            album: String::new(),
            album_artist: String::new(),
            genre: String::new(),
            cover_art_path: String::new(),
        }
    }
}

/// Playlist row (`ipc::detail::playlistToJson`).
#[derive(Clone, Debug, Deserialize)]
#[serde(default)]
pub struct Playlist {
    /// Playlist row identifier.
    pub id: i64,
    /// Playlist name.
    pub name: String,
    /// Playlist kind (`0` = static, `1` = smart).
    #[serde(rename = "type")]
    pub kind: i32,
    /// Query expression for smart playlists.
    pub smart_query: String,
    /// Creation timestamp (Unix seconds).
    pub created: i64,
    /// Last modification timestamp (Unix seconds).
    pub modified: i64,
    /// Owning library identifier.
    pub library_id: i64,
}

impl Default for Playlist {
    fn default() -> Self {
        Self {
            id: 0,
            name: String::new(),
            kind: 0,
            smart_query: String::new(),
            created: 0,
            modified: 0,
            library_id: 1,
        }
    }
}

/// One entry of the `Queues` result.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct QueueEntry {
    /// Queue identifier.
    pub id: i64,
    /// Queue name.
    pub name: String,
    /// Number of tracks currently in the queue.
    pub tracks: u64,
    /// Whether this queue is the active playback queue.
    pub active: bool,
    /// Whether this is an ephemeral temporary queue.
    pub temp: bool,
}

/// Top-N report row (`types::TopEntity`).
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct TopEntity {
    /// Artist, album, or genre name.
    pub name: String,
    /// Number of matching tracks.
    pub track_count: u64,
    /// Cumulative play count across matching tracks.
    pub total_plays: i64,
}

/// `types::LibraryStats`; each `top_*` is `Some` only when requested.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct LibraryStats {
    /// Total track count in the library.
    pub tracks: u64,
    /// Total queue count.
    pub queues: u64,
    /// Total playlist count.
    pub playlists: u64,
    /// Sum of track durations in milliseconds.
    pub total_duration_ms: i64,
    /// Cumulative playback time in milliseconds.
    pub total_play_time_ms: i64,
    /// Optional top tracks breakdown.
    pub top_tracks: Option<Vec<Track>>,
    /// Optional top albums breakdown.
    pub top_albums: Option<Vec<TopEntity>>,
    /// Optional top genres breakdown.
    pub top_genres: Option<Vec<TopEntity>>,
    /// Optional top artists breakdown.
    pub top_artists: Option<Vec<TopEntity>>,
}

/// Playback history row (`types::HistoryEntry`).
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct HistoryEntry {
    /// History entry row identifier.
    pub id: i64,
    /// Associated track identifier.
    pub track_id: i64,
    /// Playback start timestamp (Unix seconds).
    pub started_at: i64,
    /// Playback completion timestamp (Unix seconds).
    pub completed_at: i64,
    /// Playback position reached in milliseconds.
    pub position_ms: i64,
    /// Fraction of the track played (`0.0..=100.0`).
    pub completion_pct: f64,
    /// Queue identifier from which the track was played.
    pub queue_id: i64,
    /// Track title at playback time.
    pub title: String,
    /// Track artist at playback time.
    pub artist: String,
    /// Track path at playback time.
    pub path: String,
    /// Track duration in seconds.
    pub duration: f64,
}

/// Bookmark row (`types::Bookmark`).
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct Bookmark {
    /// Bookmark row identifier.
    pub id: i64,
    /// Associated track identifier.
    pub track_id: i64,
    /// Bookmarked position in milliseconds.
    pub position_ms: i64,
    /// Optional user note attached to the bookmark.
    pub note: String,
    /// Creation timestamp (Unix seconds).
    pub created: i64,
}

/// Audio device row (`types::DeviceInfo`).
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct DeviceInfo {
    /// Platform-specific audio device identifier.
    pub id: String,
    /// Human-readable device name.
    pub name: String,
    /// Whether this device is the system default output.
    #[serde(rename = "isDefault")]
    pub is_default: bool,
}

/// Lyrics row (`types::Lyrics`).
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct Lyrics {
    /// Lyrics row identifier.
    pub id: i64,
    /// Associated track identifier.
    pub track_id: i64,
    /// Raw lyrics or LRC text.
    pub lrc_text: String,
    /// Whether `lrc_text` contains synchronized timestamps.
    pub is_synced: bool,
    /// Provider or source label (for example `"embedded"` or `"local"`).
    pub source: String,
    /// Fetch timestamp (Unix seconds).
    pub fetched_at: i64,
}

/// One `ConfigValue` row.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct ConfigValue {
    /// Configuration key name.
    pub key: String,
    /// Stringified configuration value.
    pub value: String,
}

/// Per-entry outcome of a `TagBatchEdit`.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub struct TagBatchEditEntryResult {
    /// Target track identifier, when addressed by ID.
    pub id: Option<i64>,
    /// Target track path, when addressed by path.
    pub path: Option<String>,
    /// Tag field name that was edited.
    pub field: String,
    /// Whether the edit succeeded for this entry.
    pub ok: bool,
    /// Error message when `ok` is `false`.
    pub error: String,
}
