//! Row value types mirroring `include/kanariv/types/record.hpp` and `db.hpp`.
//!
//! Fields use plain integers with `0` meaning "absent", matching the C++ value
//! types. Keeping the same representation makes cross-language parity checks
//! direct; [`crate::Store`] also treats SQL `NULL` as `0`/empty, as the C++
//! column helpers do.

/// Durable identity category for a track's bytes.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
#[repr(i32)]
pub enum SourceKind {
    /// Ordinary filesystem path (legacy default).
    #[default]
    Path = 0,
    /// Stable host-issued identifier, not a filesystem path.
    External = 1,
    /// App-private copy created by the host.
    Imported = 2,
    /// Source is known but cannot currently be reopened.
    Unavailable = 3,
}

impl SourceKind {
    /// Converts the integer column stored in SQLite into a [`SourceKind`], defaulting to [`SourceKind::Path`].
    #[must_use]
    pub fn from_db(value: i64) -> Self {
        match value {
            1 => Self::External,
            2 => Self::Imported,
            3 => Self::Unavailable,
            _ => Self::Path,
        }
    }
}

/// Persisted source identity and availability for a track.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SourceRef {
    /// Identity category.
    pub kind: SourceKind,
    /// Stable key within `kind`.
    pub key: String,
    /// Human-readable display label.
    pub display_name: String,
    /// Whether the backing media source is currently available.
    pub available: bool,
}

/// `SourceRef`'s member defaults in `include/kanariv/types/record.hpp`, where `available`
/// starts **true**: a row is built for a file the caller just opened, and it takes an explicit
/// act -- a failed reopen, a lost mount -- to mark one unavailable.
impl Default for SourceRef {
    fn default() -> Self {
        Self {
            kind: SourceKind::Path,
            key: String::new(),
            display_name: String::new(),
            available: true,
        }
    }
}

impl SourceRef {
    /// Fills path keys/display names, matching `kanariv::types::normalizedSource`.
    #[must_use]
    pub fn normalized(&self, path: &str) -> Self {
        let mut out = self.clone();
        if out.kind == SourceKind::Path {
            if out.key.is_empty() {
                path.clone_into(&mut out.key);
            }
            if out.display_name.is_empty() {
                path.clone_into(&mut out.display_name);
            }
        }
        out
    }
}

/// A single audio track row.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct TrackRow {
    /// Row identifier (`0` before insertion).
    pub id: i64,
    /// File size in bytes.
    pub size: i64,
    /// File modification timestamp (Unix seconds).
    pub mtime: i64,
    /// Track duration in seconds.
    pub duration: f64,
    /// Cumulative play count.
    pub play_count: i64,
    /// Timestamp of last playback (Unix seconds).
    pub last_played: i64,
    /// Timestamp when added to the library (Unix seconds).
    pub date_added: i64,
    /// Timestamp when last scanned (Unix seconds).
    pub last_scanned: i64,
    /// Owning library identifier (`0` normalizes to `1`).
    pub library_id: i64,
    /// Filesystem path or source URI.
    pub path: String,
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
    /// Cached cover art path.
    pub cover_art_path: String,
    /// Sample rate in Hz.
    pub sample_rate: u32,
    /// Channel count.
    pub channels: u32,
    /// Bitrate in kbps (`0` if unknown).
    pub bitrate: i32,
    /// Release year (`0` if unset).
    pub year: i32,
    /// Track number (`0` if unset).
    pub track_num: i32,
    /// Disc number (`0` if unset).
    pub disc_num: i32,
    /// User rating (`0..=5`).
    pub rating: i32,
    /// 32-byte BLAKE3 content fingerprint.
    pub fingerprint: [u8; 32],
    /// Whether metadata/tags need re-indexing.
    pub dirty: bool,
    /// Durable source identity.
    pub source: SourceRef,
    /// Track `ReplayGain` in dB.
    pub replay_gain_track: f64,
    /// Album `ReplayGain` in dB.
    pub replay_gain_album: f64,
}

impl TrackRow {
    /// Applies the C++ defaults: a zero library id means the default library.
    #[must_use]
    pub fn normalized_library_id(&self) -> i64 {
        if self.library_id == 0 {
            1
        } else {
            self.library_id
        }
    }
}

/// Queue container row (`queues` table).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Queue {
    /// Queue row identifier.
    pub id: i64,
    /// Queue name.
    pub name: String,
    /// Repeat mode integer (`0` = off, `1` = all, `2` = one).
    pub repeat_mode: i32,
    /// Whether this queue is temporary/ephemeral.
    pub temp: bool,
    /// Owning library identifier.
    pub library_id: i64,
}

/// Single entry in a playback queue (`queue` table).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct QueueItem {
    /// Queue item row identifier.
    pub id: i64,
    /// Owning queue identifier.
    pub queue_id: i64,
    /// Referenced track identifier.
    pub track_id: i64,
    /// Sparse ordering position (spaced by `POSITION_GAP`).
    pub position: i64,
    /// Insertion timestamp (Unix seconds).
    pub added: i64,
}

/// Playlist row (`playlists` table).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Playlist {
    /// Playlist row identifier.
    pub id: i64,
    /// Playlist name.
    pub name: String,
    /// Playlist type (`0` = static, `1` = smart).
    pub playlist_type: i32,
    /// Smart playlist query expression.
    pub smart_query: String,
    /// Creation timestamp (Unix seconds).
    pub created: i64,
    /// Last modification timestamp (Unix seconds).
    pub modified: i64,
    /// Owning library identifier.
    pub library_id: i64,
}

/// Library (scan root) row (`libraries` table).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Library {
    /// Library row identifier.
    pub id: i64,
    /// Root directory path.
    pub path: String,
    /// Human-readable library name.
    pub name: String,
    /// Timestamp when the library was added (Unix seconds).
    pub date_added: i64,
    /// Timestamp of the last scan (Unix seconds).
    pub last_scanned: i64,
    /// Whether automatic background scanning is enabled.
    pub auto_scan: bool,
    /// Whether subdirectories are scanned recursively.
    pub recursive: bool,
    /// Comma-separated extension filter list.
    pub extensions: String,
}

/// Counters from one configured scan's persistence batches.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct ScanTotals {
    /// Total files examined.
    pub scanned: u64,
    /// New tracks inserted.
    pub added: u64,
    /// Existing tracks updated.
    pub updated: u64,
    /// Files that failed to scan or persist.
    pub failed: u64,
}

/// Playback history entry, including the track snapshot produced by JOINs.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct HistoryEntry {
    /// History row identifier.
    pub id: i64,
    /// Referenced track identifier.
    pub track_id: i64,
    /// Playback start timestamp (Unix seconds).
    pub started_at: i64,
    /// Playback completion timestamp (Unix seconds).
    pub completed_at: i64,
    /// Position reached in milliseconds.
    pub position_ms: i64,
    /// Completion percentage (`0.0..=100.0`).
    pub completion_pct: f64,
    /// Queue identifier from which the track was played.
    pub queue_id: i64,
    /// Joined track title.
    pub title: String,
    /// Joined track artist.
    pub artist: String,
    /// Joined track path.
    pub path: String,
    /// Joined track duration in seconds.
    pub duration: f64,
}

/// Bookmark / saved position (`bookmarks` table).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Bookmark {
    /// Bookmark row identifier.
    pub id: i64,
    /// Referenced track identifier.
    pub track_id: i64,
    /// Saved position in milliseconds.
    pub position_ms: i64,
    /// Optional user note.
    pub note: String,
    /// Creation timestamp (Unix seconds).
    pub created: i64,
}

/// Lyrics row (`lyrics` table).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Lyrics {
    /// Lyrics row identifier.
    pub id: i64,
    /// Referenced track identifier.
    pub track_id: i64,
    /// Raw lyrics or LRC text.
    pub lrc_text: String,
    /// Whether `lrc_text` contains synchronized timestamps.
    pub is_synced: bool,
    /// Provider or source label.
    pub source: String,
    /// Fetch timestamp (Unix seconds).
    pub fetched_at: i64,
}

/// One row of a top-N listening report (`types::TopEntity`).
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TopRow {
    /// Artist, album, or genre name.
    pub name: String,
    /// Number of tracks in this group.
    pub track_count: u64,
    /// Total play count across those tracks.
    pub total_plays: i64,
}

/// `Database::libraryStats`'s report.
///
/// The `Option`s are the contract, not convenience: the C++ engages a group only
/// when the caller asked for it, and it engages `top_tracks` even for a zero count,
/// so an asked-for-but-empty group serializes as `[]` while an unasked one is
/// omitted.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct LibraryReport {
    /// Total track count.
    pub tracks: u64,
    /// Total queue count.
    pub queues: u64,
    /// Total playlist count.
    pub playlists: u64,
    /// Sum of track durations in milliseconds.
    pub total_duration_ms: i64,
    /// Cumulative playback time in milliseconds.
    pub total_play_time_ms: i64,
    /// Optional top tracks list.
    pub top_tracks: Option<Vec<TrackRow>>,
    /// Optional top albums list.
    pub top_albums: Option<Vec<TopRow>>,
    /// Optional top genres list.
    pub top_genres: Option<Vec<TopRow>>,
    /// Optional top artists list.
    pub top_artists: Option<Vec<TopRow>>,
}

/// Aggregate database statistics, mirroring `types::PlaybackStats`.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct PlaybackStats {
    /// Total tracks in the database.
    pub num_tracks: i64,
    /// Total playlists in the database.
    pub num_playlists: i64,
    /// Total queue items across all queues.
    pub num_queue_items: i64,
    /// Total playback history entries.
    pub num_history: i64,
    /// Total saved bookmarks.
    pub num_bookmarks: i64,
    /// Total configured libraries.
    pub num_libraries: i64,
    /// Sum of track durations in milliseconds.
    pub total_duration_ms: i64,
}
