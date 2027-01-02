//! Typed `Command` model mirroring `kanariv::ipc::toJson(const Command&)`.
//!
//! Serialization is key-for-key compatible with `src/ipc/protocol.cpp`:
//! optional fields that C++ emits as `null` stay `Option` without
//! `skip_serializing_if`, while the two commands that C++ omits when absent
//! (`TagGet`, `TagBatchEditEntry`) skip `None` explicitly.

use serde::{Deserialize, Serialize};

use crate::model::RepeatMode;
use crate::reply::ParametricBand;

/// One `TagBatchEdit` assignment.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct TagBatchEditEntry {
    /// Target track ID (mutually optional with `path`).
    #[serde(skip_serializing_if = "Option::is_none", default)]
    pub id: Option<i64>,
    /// Target track path (mutually optional with `id`).
    #[serde(skip_serializing_if = "Option::is_none", default)]
    pub path: Option<String>,
    /// Tag field name (for example `"title"`, `"artist"`, `"album"`, `"year"`).
    pub field: String,
    /// New field value (`""` clears the tag item).
    pub value: String,
}

/// A command sent to the daemon in the `cmd` field of an `IpcRequest`.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(tag = "type")]
pub enum Command {
    /// Start or resume playback of the active queue.
    Play,
    /// Pause active playback.
    Pause,
    /// Resume paused playback.
    Resume,
    /// Restart the current track from the beginning.
    Restart,
    /// Stop playback and release the current track.
    Stop,
    /// Advance to the next track in the queue.
    Next,
    /// Return to the previous track in the queue.
    Prev,
    /// Seek to an absolute position in seconds.
    Seek {
        /// Target position in seconds.
        seconds: f64,
    },
    /// Seek relative to the current playback position.
    SeekBy {
        /// Signed offset in seconds.
        delta: f64,
    },
    /// Request the current playback status snapshot.
    StatusReq,
    /// Wait for a playback state/track change up to `timeout_ms`.
    StatusWait {
        /// Maximum wait duration in milliseconds (`0` = non-blocking).
        timeout_ms: i32,
    },
    /// Query or update volume and mute state.
    VolumeSet {
        /// Absolute volume scalar (`0.0..=1.0+`), if setting directly.
        level: Option<f32>,
        /// Explicit mute state, if toggling/setting mute.
        mute: Option<bool>,
        /// Relative volume step in percentage points, if adjusting relatively.
        #[serde(rename = "deltaPct")]
        delta_pct: Option<i32>,
    },
    /// List tracks in the active (or specified) queue.
    QueueList {
        /// Ordering mode (`"playback"` or `"added"`).
        order: String,
        /// Optional target queue ID (`None` = active queue).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        qid: Option<i64>,
    },
    /// List all queues.
    QueueQueues,
    /// Create a new named queue.
    QueueCreate {
        /// Queue name.
        name: String,
    },
    /// Delete a queue by ID.
    QueueDelete {
        /// Queue identifier.
        qid: i64,
    },
    /// Play one or more filesystem paths, optionally saving them to a queue.
    PlayFiles {
        /// File or directory paths to play.
        paths: Vec<String>,
        /// Whether to persist the temporary queue.
        save: bool,
    },
    /// Switch the active queue.
    QueueSwitch {
        /// Target queue identifier.
        qid: i64,
    },
    /// Jump to and play a specific track within the active queue.
    QueueJump {
        /// Target track identifier.
        track_id: i64,
    },
    /// Add a single path or library search match to the active queue.
    QueueAdd {
        /// File path or search query.
        query: String,
        /// When `true`, resolve `query` as a library search instead of a path.
        search: bool,
    },
    /// Add multiple paths or search matches to the active queue.
    QueueAddBatch {
        /// File paths or search queries.
        queries: Vec<String>,
        /// When `true`, resolve entries as library searches.
        search: bool,
    },
    /// Remove a track from the active queue by track ID or 1-based index.
    QueueRemove {
        /// Track ID or 1-based queue position.
        #[serde(rename = "idOrIndex")]
        id_or_index: String,
    },
    /// Remove multiple tracks from the active queue.
    QueueRemoveBatch {
        /// Track IDs or 1-based queue positions.
        selectors: Vec<String>,
    },
    /// Move a track within the active queue.
    QueueMove {
        /// Source 0-based index.
        from: usize,
        /// Destination 0-based index.
        to: usize,
    },
    /// Clear all tracks from the active queue.
    QueueClear,
    /// Query or toggle queue shuffle mode.
    QueueShuffle {
        /// `Some(true/false)` to set explicitly, or `None` to toggle.
        on: Option<bool>,
    },
    /// Query or set queue repeat mode.
    QueueRepeat {
        /// Target repeat mode, or `None` to cycle.
        mode: Option<RepeatMode>,
    },
    /// List all playlists.
    PlaylistList,
    /// List tracks in a playlist.
    PlaylistTracks {
        /// Playlist identifier.
        pid: i64,
    },
    /// Create a static or smart playlist.
    PlaylistCreate {
        /// Playlist name.
        name: String,
        /// Smart playlist query (empty for a static playlist).
        smart_query: String,
    },
    /// Add a track to a static playlist.
    PlaylistAdd {
        /// Playlist identifier.
        pid: i64,
        /// Track identifier.
        track_id: i64,
    },
    /// Remove a track from a manual playlist.
    PlaylistRemove {
        /// Playlist identifier.
        pid: i64,
        /// Track identifier.
        track_id: i64,
    },
    /// Reorder a track within a manual playlist.
    PlaylistReorder {
        /// Playlist identifier.
        pid: i64,
        /// Zero-based source index.
        from: i64,
        /// Zero-based destination index.
        to: i64,
    },
    /// Load a playlist into a queue.
    PlaylistLoad {
        /// Playlist identifier.
        pid: i64,
        /// Start playback immediately after loading.
        play: bool,
        /// Replace the active queue contents instead of appending.
        replace: bool,
    },
    /// Save a queue as a new playlist.
    PlaylistSave {
        /// New playlist name.
        name: String,
        /// Source queue identifier (`None` = active queue).
        queue_id: Option<i64>,
    },
    /// Delete a playlist.
    PlaylistDelete {
        /// Playlist identifier.
        pid: i64,
    },
    /// Rename a playlist.
    PlaylistRename {
        /// Playlist identifier.
        pid: i64,
        /// New playlist name.
        #[serde(rename = "newName")]
        new_name: String,
    },
    /// Export a playlist to a file.
    PlaylistExport {
        /// Playlist identifier.
        pid: i64,
        /// Destination file path.
        path: String,
        /// Export format (`"m3u"`, `"pls"`, `"json"`, etc.).
        format: String,
    },
    /// Import a playlist from a file.
    PlaylistImport {
        /// Source playlist file path.
        path: String,
        /// Optional override name for the imported playlist.
        name: Option<String>,
    },
    /// Scan a directory (or configured library roots) for audio files.
    LibraryScan {
        /// Optional directory path (`None` scans configured roots).
        path: Option<String>,
        /// Compute full-file BLAKE3 fingerprints instead of fast partial hashes.
        full_hash: bool,
    },
    /// Run `ReplayGain` 2.0 / EBU R128 loudness analysis over library tracks.
    LibraryAnalyze {
        /// Re-analyze tracks that already have stored `ReplayGain` values.
        reanalyze: bool,
        /// Optional library identifier filter.
        library_id: Option<i64>,
    },
    /// Full-text search across the music library.
    LibrarySearch {
        /// FTS5 search query.
        query: String,
        /// Maximum number of results to return.
        limit: i32,
    },
    /// Compute library summary statistics and optional top-N breakdowns.
    LibraryStats {
        /// Maximum top tracks to include (`None` omits).
        #[serde(skip_serializing_if = "Option::is_none")]
        top_tracks: Option<i32>,
        /// Maximum top albums to include (`None` omits).
        #[serde(skip_serializing_if = "Option::is_none")]
        top_albums: Option<i32>,
        /// Maximum top genres to include (`None` omits).
        #[serde(skip_serializing_if = "Option::is_none")]
        top_genres: Option<i32>,
        /// Maximum top artists to include (`None` omits).
        #[serde(skip_serializing_if = "Option::is_none")]
        top_artists: Option<i32>,
        /// Optional Unix epoch milliseconds lower bound (`history.started_at >= since_ms`).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        since_ms: Option<i64>,
    },
    /// Add a file or directory directly to the library.
    LibraryAdd {
        /// File or directory path.
        path: String,
        /// Recurse into subdirectories when `path` is a directory.
        recursive: bool,
    },
    /// Remove matching tracks from the library.
    LibraryRemove {
        /// Path, track ID, or search query selecting tracks to remove.
        query: String,
    },
    /// List library tracks with optional filtering, sorting, and pagination.
    LibraryList {
        /// Optional text search filter.
        // `optionalString`/`optionalNumber` treat an absent key as no filter, so
        // both spellings must parse.
        #[serde(default)]
        query: Option<String>,
        /// Page size limit.
        limit: i32,
        /// Pagination offset.
        offset: i32,
        /// Sort column (`""` defaults to `id`).
        ///
        /// `toJson` writes both, always, and `fromJson` reads them tolerantly: a
        /// payload from before the keys existed parses with both empty, which is the
        /// default ordering (`ORDER BY id`).
        #[serde(default)]
        sort: String,
        /// Sort direction (`"asc"` or `"desc"`, `""` defaults to `"asc"`).
        #[serde(default)]
        order: String,
        /// Optional exact/substring artist filter.
        #[serde(default)]
        artist: Option<String>,
        /// Optional album filter.
        #[serde(default)]
        album: Option<String>,
        /// Optional genre filter.
        #[serde(default)]
        genre: Option<String>,
        /// Optional minimum rating filter.
        #[serde(default)]
        rating: Option<i32>,
    },
    /// Run library maintenance (`"report"`, `"prune"`).
    LibraryMaintenance {
        /// Maintenance action name.
        action: String,
        /// Report changes without modifying the database.
        dry_run: bool,
        /// Target library identifier.
        library_id: i64,
    },
    /// Export the full library catalog to a JSON file.
    LibraryExport {
        /// Destination JSON file path.
        path: String,
    },
    /// Import library catalog entries from a JSON export file.
    LibraryImport {
        /// Source JSON file path.
        path: String,
    },
    /// Edit a single tag field on a track and persist it to disk and DB.
    TagEdit {
        /// Track identifier.
        id: i64,
        /// Writable tag field name.
        field: String,
        /// New field value (`""` clears the field).
        value: String,
    },
    /// Read tag metadata (and optionally embedded cover art) for a track.
    TagGet {
        /// Track identifier.
        #[serde(skip_serializing_if = "Option::is_none")]
        id: Option<i64>,
        /// Track file path.
        #[serde(skip_serializing_if = "Option::is_none")]
        path: Option<String>,
        /// Include base64-encoded front cover art in the reply.
        cover: bool,
    },
    /// Embed or remove front-cover artwork inside an audio file's metadata tags.
    TagSetCover {
        /// Track identifier (`None` if `path` is given).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        id: Option<i64>,
        /// Track file path (`None` if `id` is given).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        path: Option<String>,
        /// Path to JPEG/PNG image file, or empty string to remove embedded cover.
        image_path: String,
    },
    /// Apply multiple tag edits in a single batch.
    TagBatchEdit {
        /// Validate and report outcomes without writing files or DB.
        dry_run: bool,
        /// Batch edit entries to apply.
        entries: Vec<TagBatchEditEntry>,
    },
    /// Read a single configuration key.
    ConfigGet {
        /// Configuration key name.
        key: String,
    },
    /// Update a single configuration key.
    ConfigSet {
        /// Configuration key name.
        key: String,
        /// New value string.
        value: String,
    },
    /// List all configuration keys and values.
    ConfigList,
    /// Export configuration to a file.
    ConfigExport {
        /// Destination file path.
        path: String,
    },
    /// Import configuration from a file.
    ConfigImport {
        /// Source file path.
        path: String,
    },
    /// Reset one configuration key or the entire configuration to defaults.
    ConfigReset {
        /// Key to reset, or `None` to reset all keys.
        key: Option<String>,
    },
    /// List recent playback history entries.
    HistoryList {
        /// Maximum entries to return.
        limit: Option<i32>,
    },
    /// Clear playback history.
    HistoryClear,
    /// List bookmarks, optionally filtered by track.
    BookmarkList {
        /// Optional track identifier filter.
        track_id: Option<i64>,
    },
    /// Create a playback bookmark.
    BookmarkAdd {
        /// Position in milliseconds.
        position_ms: i64,
        /// Optional bookmark note.
        note: String,
        /// Target track identifier (`None` = currently playing track).
        track_id: Option<i64>,
    },
    /// Delete a bookmark by ID.
    BookmarkRemove {
        /// Bookmark identifier.
        id: i64,
    },
    /// Seek/jump to a saved bookmark.
    BookmarkGoto {
        /// Bookmark identifier.
        id: i64,
    },
    /// Fetch lyrics for a track.
    LyricsGet {
        /// Target track identifier (`None` = currently playing track).
        track_id: Option<i64>,
    },
    /// Store lyrics for a track.
    LyricsSet {
        /// Lyrics or LRC payload.
        lrc_text: String,
        /// Whether `lrc_text` contains synchronized timestamps.
        is_synced: bool,
        /// Provider or source label.
        source: String,
        /// Target track identifier (`None` = currently playing track).
        track_id: Option<i64>,
    },
    /// Remove stored lyrics for a track.
    LyricsRemove {
        /// Target track identifier (`None` = currently playing track).
        track_id: Option<i64>,
    },
    /// Gracefully shut down the daemon.
    Shutdown,
    /// Preview a local audio file non-blockingly without modifying queues, seek, or stop an active preview.
    Preview {
        /// Path to the audio file (empty when `stop` or `seek_sec` is set).
        #[serde(default)]
        file: String,
        /// Stop any active preview playback when `true`.
        #[serde(default, skip_serializing_if = "std::ops::Not::not")]
        stop: bool,
        /// Optional seek target in seconds for an active preview clip.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        seek_sec: Option<f64>,
    },
    /// List available audio output devices.
    DeviceList,
    /// Select the active audio output device.
    DeviceSet {
        /// Platform-specific device identifier.
        id: String,
    },
    /// Probe or play a test tone on an audio output device.
    DeviceTest {
        /// Device identifier (`None` = default/active device).
        id: Option<String>,
        /// Emit an audible test tone when `true`.
        tone: bool,
    },
    /// Return metadata and counters for the currently playing track.
    Info,
    /// Set a user rating (`0..=5`) on a track.
    TrackRate {
        /// Track identifier.
        track_id: i64,
        /// Rating value.
        rating: i32,
    },
    /// Request real-time frequency spectrum bands for the active playback stream.
    SpectrumReq {
        /// Number of output bands (`1..=128`, default 32).
        #[serde(default = "default_spectrum_bands")]
        bands: u16,
        /// Optional DSP backend override (`"auto"`, `"fft"`, or `"cava"`).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        backend: Option<String>,
    },
    /// Request a synchronized spectrum + raw-PCM reactivity frame.
    VisualizerFrameReq {
        /// Number of output bands (`1..=128`, default 32).
        #[serde(default = "default_spectrum_bands")]
        bands: u16,
        /// Optional bar backend override (`"cava"`, `"smart"`, or `"fft"`).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        backend: Option<String>,
        /// Optional reactivity preset (`"calm"`, `"balanced"`, or `"punchy"`).
        #[serde(default, skip_serializing_if = "Option::is_none")]
        reactivity: Option<String>,
    },
    /// Request real-time multi-feature audio analysis snapshot for the active stream.
    AudioFeaturesReq,
    /// Fetch current inline DSP settings (EQ, limiter, balance, mono, crossfeed).
    DspGet,
    /// Fetch the daemon's C++ library and build metadata JSON.
    BuildInfoReq,
    /// Update and persist inline DSP settings.
    DspSet {
        /// Enable ISO 10-band graphic EQ.
        eq_enabled: bool,
        /// Enable soft-knee peak limiter.
        limiter_enabled: bool,
        /// Preamp gain in dB (`-36..=24`).
        preamp_db: f64,
        /// 10 ISO band gains in dB (`-24..=24`).
        gains_db: [f64; 10],
        /// Stereo balance (`-1.0..=1.0`).
        balance: f32,
        /// Downmix output to mono.
        mono: bool,
        /// Bauer bs2b crossfeed preset (`0..=3`).
        crossfeed_preset: i32,
        /// WSOLA pitch-preserving playback speed (`0.5..=2.0`).
        #[serde(default = "default_speed")]
        speed: f64,
        /// Independent pitch shift in semitones (`-12.0..=12.0`).
        #[serde(default)]
        pitch_semitones: f64,
        /// Enable series parametric EQ stage.
        #[serde(default)]
        parametric_enabled: bool,
        /// Optional series parametric EQ biquad bands.
        #[serde(default)]
        parametric_bands: Vec<ParametricBand>,
    },
    /// Compute (or fetch cached) downsampled waveform overview peaks.
    WaveformGet {
        /// Optional explicit file path; defaults to the currently playing track.
        #[serde(default, skip_serializing_if = "Option::is_none")]
        path: Option<String>,
        /// Number of output buckets (`8..=512`).
        buckets: i32,
    },
    /// List saved equalizer presets from SQLite `eq_presets`.
    EqPresetList,
    /// Save or overwrite a named equalizer preset.
    EqPresetSave {
        /// Preset name.
        name: String,
        /// JSON array of 10 band gain values in dB.
        bands_json: String,
    },
    /// Parse an `AutoEQ` / Equalizer APO `ParametricEQ.txt` profile, save as preset, and optionally apply it.
    EqImportAutoEq {
        /// Preset name.
        name: String,
        /// Raw ParametricEQ.txt contents.
        text: String,
        /// Apply immediately to live DSP.
        #[serde(default = "default_true")]
        apply_now: bool,
    },
    /// Load a saved equalizer preset by name and apply it live.
    EqPresetLoad {
        /// Preset name.
        name: String,
    },
    /// Delete a saved equalizer preset by name.
    EqPresetDelete {
        /// Preset name.
        name: String,
    },
    /// Set folder-level preferences (remember position / exclude from scan).
    FolderPrefsSet {
        path: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        remember_position: Option<bool>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        excluded: Option<bool>,
    },
    /// List all saved folder preferences.
    FolderPrefsList,
    /// Set or clear saved resume position (ms) for a track.
    TrackResumeSet { track_id: i64, position_ms: i64 },
    /// Find duplicate tracks in the library.
    LibraryDuplicates,
    /// Compute on-device listening recap and daily heatmap over `[from_ms, to_ms]`.
    StatsRecap {
        #[serde(default)]
        from_ms: i64,
        #[serde(default)]
        to_ms: i64,
        #[serde(default = "default_top_n")]
        top_n: i32,
    },
    /// Export a track or A-B clip segment offline.
    AudioExport {
        track_id: i64,
        output_path: String,
        #[serde(default = "default_wav")]
        format: String,
        #[serde(default = "default_bitrate")]
        bitrate_kbps: i32,
        #[serde(default)]
        start_ms: i64,
        #[serde(default)]
        end_ms: i64,
        #[serde(default)]
        fade_in_ms: i32,
        #[serde(default)]
        fade_out_ms: i32,
    },
}

fn default_wav() -> String {
    "wav".to_string()
}

const fn default_bitrate() -> i32 {
    192
}

const fn default_top_n() -> i32 {
    10
}

const fn default_spectrum_bands() -> u16 {
    32
}

const fn default_speed() -> f64 {
    1.0
}

const fn default_true() -> bool {
    true
}
