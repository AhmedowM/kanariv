//! Command-line surface (clap).
//!
//! Parse failures keep clap's exit 2, which is what the C++ shell normalizes
//! CLI11's own codes to (`detail::exitUsage`). Help/version displays exit 0.

use std::path::PathBuf;

use clap::{Args, Parser, Subcommand};

// The root options are the C++ `GlobalOptions` field for field, so the flags that
// have no subcommand to hide in (`--version`, `--save`, `--daemon`, `--foreground`)
// stay as the flat bools the parser was written against.
#[allow(clippy::struct_excessive_bools)]
#[derive(Debug, Parser)]
#[command(
    name = "kanariv",
    bin_name = "kanariv",
    about = "kanariv - terminal player",
    disable_version_flag = true,
    subcommand_help_heading = "SUBCOMMANDS",
    trailing_var_arg = true
)]
pub struct Cli {
    /// Config file
    #[arg(long, global = true, value_name = "PATH")]
    pub config: Option<PathBuf>,
    /// trace|debug|info|warn|error
    #[arg(long = "log-level", global = true, value_name = "LEVEL")]
    pub log_level: Option<String>,
    /// Audio output device
    #[arg(long, global = true, value_name = "DEVICE")]
    pub device: Option<String>,
    /// Print the version and exit
    #[arg(long = "version", action = clap::ArgAction::SetTrue, global = true)]
    pub version: bool,
    /// Host the service in this process. The C++ daemon is this same shape: one
    /// executable, `--daemon --foreground` is its daemon mode.
    #[arg(long, hide = true, action = clap::ArgAction::SetTrue)]
    pub daemon: bool,
    /// Paired with `--daemon`; kept so the spawn line matches the C++ exactly.
    #[arg(long, hide = true, action = clap::ArgAction::SetTrue)]
    pub foreground: bool,
    /// Keep the direct-play queue (default: temporary)
    #[arg(long)]
    pub save: bool,
    /// Direct play: files, folders or globs. Takes no subcommand.
    #[arg(value_name = "PATH")]
    pub paths: Vec<String>,
    #[command(subcommand)]
    pub command: Option<Command>,
}

#[derive(Debug, Subcommand)]
pub enum Command {
    /// Show version and build details
    Version {
        #[arg(long)]
        json: bool,
    },
    /// Start daemon
    Start {
        /// Run in foreground
        #[arg(long)]
        foreground: bool,
    },
    /// Stop daemon
    Shutdown,
    /// Launch interactive terminal UI
    Tui,
    /// Play current queue
    Play {
        #[arg(long)]
        json: bool,
    },
    /// Pause playback
    Pause {
        #[arg(long)]
        json: bool,
    },
    /// Resume playback
    Resume {
        #[arg(long)]
        json: bool,
    },
    /// Restart current track
    Restart {
        #[arg(long)]
        json: bool,
    },
    /// Stop playback
    Stop {
        #[arg(long)]
        json: bool,
    },
    /// Next track
    Next {
        #[arg(long)]
        json: bool,
    },
    /// Prev track
    Prev {
        #[arg(long)]
        json: bool,
    },
    /// Seek to position
    Seek {
        /// mm:ss or seconds or +N/-N
        #[arg(allow_negative_numbers = true)]
        time: String,
        #[arg(long)]
        json: bool,
    },
    /// Show status
    Status(StatusArgs),
    /// Get/set volume
    Volume {
        /// 0-100|+N|-N|mute|unmute
        #[arg(allow_negative_numbers = true)]
        level: Option<String>,
        #[arg(long)]
        json: bool,
    },
    /// Queue operations
    Queue {
        #[command(subcommand)]
        command: Option<QueueCommand>,
    },
    /// Show current track info
    Info {
        #[arg(long)]
        json: bool,
    },
    /// Config operations
    Config {
        #[command(subcommand)]
        command: Option<ConfigCommand>,
    },
    /// Audio device operations
    Device {
        #[command(subcommand)]
        command: Option<DeviceCommand>,
    },
    /// Playlist operations
    Playlist {
        #[command(subcommand)]
        command: Option<PlaylistCommand>,
    },
    /// Library operations
    Library {
        #[command(subcommand)]
        command: Option<LibraryCommand>,
    },
    /// Tag operations
    Tag {
        #[command(subcommand)]
        command: Option<TagCommand>,
    },
    /// Track operations
    Track {
        #[command(subcommand)]
        command: Option<TrackCommand>,
    },
    /// Playback history operations
    History {
        #[command(subcommand)]
        command: Option<HistoryCommand>,
    },
    /// Bookmark operations
    Bookmark {
        #[command(subcommand)]
        command: Option<BookmarkCommand>,
    },
    /// Lyrics operations
    Lyrics {
        #[command(subcommand)]
        command: Option<LyricsCommand>,
    },
    /// Preview file (non-blocking ephemeral audition) or stop active preview
    Preview {
        /// Audio file path (required unless --stop is passed)
        #[arg(required_unless_present = "stop")]
        file: Option<String>,
        /// Stop any currently playing preview
        #[arg(long)]
        stop: bool,
        /// Seek active preview playback to target seconds
        #[arg(long)]
        seek: Option<f64>,
        /// Do not pause a playing daemon while previewing
        #[arg(long)]
        keep_playing: bool,
    },
    /// Generate shell completion script to stdout
    Completions {
        /// Target shell
        shell: clap_complete::Shell,
    },
    /// Equalizer, limiter, balance, mono, speed, parametric EQ, and crossfeed controls
    Eq {
        #[command(subcommand)]
        command: Option<EqCommand>,
    },
    /// Set or inspect WSOLA pitch-preserving playback speed (0.5..=2.0)
    Speed {
        /// Playback speed multiplier (omit to print current speed)
        rate: Option<f64>,
        #[arg(long)]
        json: bool,
    },
    /// Compute and print a downsampled waveform overview for a track (or current track)
    Waveform {
        /// Optional audio file path (defaults to currently playing track)
        file: Option<String>,
        /// Number of output buckets (8..=512)
        #[arg(long, default_value_t = 64)]
        buckets: i32,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum EqCommand {
    /// Show current EQ/DSP settings
    Status {
        #[arg(long)]
        json: bool,
    },
    /// Enable the 10-band graphic EQ
    On {
        #[arg(long)]
        json: bool,
    },
    /// Bypass the 10-band graphic EQ
    Off {
        #[arg(long)]
        json: bool,
    },
    /// Set EQ preamp gain in dB (-36..+24)
    Preamp {
        #[arg(allow_negative_numbers = true)]
        db: f64,
        #[arg(long)]
        json: bool,
    },
    /// Set one EQ band gain (band 0..9, gain in dB -24..+24)
    Band {
        #[arg(value_parser = clap::value_parser!(u8).range(0..=9))]
        index: u8,
        #[arg(allow_negative_numbers = true)]
        db: f64,
        #[arg(long)]
        json: bool,
    },
    /// Set all 10 ISO band gains in dB (-24..+24)
    Set {
        #[arg(allow_negative_numbers = true, num_args = 10)]
        gains: Vec<f64>,
        #[arg(long)]
        json: bool,
    },
    /// Reset all EQ bands and preamp to 0 dB
    Reset {
        #[arg(long)]
        json: bool,
    },
    /// Toggle soft-knee peak limiter (on|off)
    Limiter {
        state: String,
        #[arg(long)]
        json: bool,
    },
    /// Set stereo pan balance (-1.0 left .. +1.0 right)
    Balance {
        #[arg(allow_negative_numbers = true)]
        value: f32,
        #[arg(long)]
        json: bool,
    },
    /// Toggle mono downmix (on|off)
    Mono {
        state: String,
        #[arg(long)]
        json: bool,
    },
    /// Set Bauer bs2b headphone crossfeed preset (off|default|cmoy|jmeier)
    Crossfeed {
        preset: String,
        #[arg(long)]
        json: bool,
    },
    /// Set WSOLA pitch-preserving playback speed (0.5..=2.0)
    Speed {
        rate: f64,
        #[arg(long)]
        json: bool,
    },
    /// Set independent pitch shift in semitones (-12.0..=12.0)
    Pitch {
        semitones: f64,
        #[arg(long)]
        json: bool,
    },
    /// Manage series parametric EQ bands
    Param {
        #[command(subcommand)]
        command: ParamEqCommand,
    },
    /// Manage saved EQ presets in SQLite
    Preset {
        #[command(subcommand)]
        command: EqPresetCommand,
    },
    /// Import an `AutoEQ` / Equalizer APO `ParametricEQ.txt` file as a parametric preset
    ImportAutoeq {
        /// Preset name
        name: String,
        /// Path to ParametricEQ.txt file
        file: String,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum ParamEqCommand {
    /// List configured parametric EQ bands
    List {
        #[arg(long)]
        json: bool,
    },
    /// Enable the series parametric EQ stage
    On {
        #[arg(long)]
        json: bool,
    },
    /// Disable the series parametric EQ stage
    Off {
        #[arg(long)]
        json: bool,
    },
    /// Append a parametric EQ biquad band
    Add {
        /// peaking|lowshelf|highshelf|lowpass|highpass|bandpass|notch
        #[arg(long = "type", default_value = "peaking")]
        filter_type: String,
        /// Center/cutoff frequency in Hz (20..=20000)
        freq: f64,
        /// Gain in dB (-24..=24)
        #[arg(allow_negative_numbers = true, default_value_t = 0.0)]
        gain_db: f64,
        /// Quality factor (0.1..=20.0)
        #[arg(long, default_value_t = 0.707)]
        q: f64,
        #[arg(long)]
        json: bool,
    },
    /// Remove a parametric EQ band by 0-based index
    Remove {
        index: usize,
        #[arg(long)]
        json: bool,
    },
    /// Clear all parametric EQ bands
    Clear {
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum EqPresetCommand {
    /// List saved presets
    List {
        #[arg(long)]
        json: bool,
    },
    /// Save current 10-band gains as a named preset
    Save {
        name: String,
        #[arg(long)]
        json: bool,
    },
    /// Load and apply a saved preset
    Load {
        name: String,
        #[arg(long)]
        json: bool,
    },
    /// Delete a saved preset
    Delete {
        name: String,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Args)]
pub struct StatusArgs {
    #[arg(long)]
    pub json: bool,
    /// Continuous polling
    #[arg(long)]
    pub watch: bool,
    /// Alias for --watch
    #[arg(long)]
    pub follow: bool,
    /// Poll interval in ms
    #[arg(long, allow_negative_numbers = true, default_value_t = 1000)]
    pub interval: i64,
}

#[derive(Debug, Subcommand)]
pub enum QueueCommand {
    /// List all queues
    List {
        #[arg(long)]
        json: bool,
    },
    /// List all queues (alias)
    Queues {
        #[arg(long)]
        json: bool,
    },
    /// List tracks in active (or specified) queue
    Tracks {
        /// Track order: added|playback
        #[arg(long, default_value = "playback", value_parser = ["added", "playback"])]
        order: String,
        /// Target queue id (default: active queue)
        #[arg(long)]
        queue: Option<i64>,
        #[arg(long)]
        json: bool,
    },
    /// Switch active queue
    Switch {
        /// Queue id
        qid: i64,
        #[arg(long)]
        json: bool,
    },
    /// Create a new queue
    Create {
        /// Queue name
        name: String,
        #[arg(long)]
        json: bool,
    },
    /// Delete a queue
    Delete {
        /// Queue id
        qid: i64,
        #[arg(long)]
        json: bool,
    },
    /// Add to queue
    Add {
        /// File, folder, or glob (repeatable)
        #[arg(value_name = "PATH")]
        paths: Vec<String>,
        /// Library track id
        #[arg(long, default_value = "")]
        id: String,
        /// Treat path as FTS query (single)
        #[arg(long)]
        search: bool,
        /// Recurse into folders
        #[arg(long)]
        recursive: bool,
        /// Playlist id to append
        #[arg(long, default_value_t = 0)]
        playlist: i64,
        /// Clear queue first (with --playlist)
        #[arg(long)]
        replace: bool,
        #[arg(long)]
        json: bool,
    },
    /// Remove from queue
    Remove {
        /// File, folder, or glob (repeatable)
        #[arg(value_name = "PATH")]
        paths: Vec<String>,
        /// Library track id
        #[arg(long, default_value = "")]
        id: String,
        /// Queue position
        #[arg(long, default_value = "")]
        pos: String,
        /// Recurse into folders
        #[arg(long)]
        recursive: bool,
        #[arg(long)]
        json: bool,
    },
    /// Move within queue
    Move {
        /// from index
        from: usize,
        /// to index
        to: usize,
        #[arg(long)]
        json: bool,
    },
    /// Jump to track in active queue
    Jump {
        /// Track ID
        id: i64,
        #[arg(long)]
        json: bool,
    },
    /// Clear queue
    Clear {
        #[arg(long)]
        json: bool,
    },
    /// Set shuffle
    Shuffle {
        /// on|off
        #[arg(value_parser = ["on", "off"])]
        mode: Option<String>,
        #[arg(long)]
        json: bool,
    },
    /// Set repeat
    Repeat {
        /// off|one|all
        #[arg(value_parser = ["off", "one", "all"])]
        mode: Option<String>,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum ConfigCommand {
    /// Get config value
    Get {
        /// Key
        key: String,
        #[arg(long)]
        json: bool,
    },
    /// Set config value
    Set {
        /// Key
        key: String,
        /// Value
        value: String,
    },
    /// List config
    List {
        #[arg(long)]
        json: bool,
    },
    /// Export config
    Export {
        /// Path
        path: String,
        #[arg(long)]
        json: bool,
    },
    /// Import config
    Import {
        /// Path
        path: String,
        #[arg(long)]
        json: bool,
    },
    /// Reset config to defaults
    Reset {
        /// Key to reset (omit to reset all)
        key: Option<String>,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum DeviceCommand {
    /// List audio output devices
    List {
        #[arg(long)]
        json: bool,
    },
    /// Set default audio device
    Set {
        /// Device index, name, or stable id
        id: String,
        #[arg(long)]
        json: bool,
    },
    /// Check audio device is available
    Test {
        /// Device index, name, or stable id (default: current config)
        #[arg(long)]
        id: Option<String>,
        /// Play an audible test tone
        #[arg(long)]
        tone: bool,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum PlaylistCommand {
    /// List playlists
    List {
        #[arg(long)]
        json: bool,
    },
    /// Tracks in playlist
    Tracks {
        /// Playlist id
        pid: i64,
        #[arg(long)]
        json: bool,
    },
    /// Create an empty playlist
    Create {
        /// Playlist name
        name: String,
        /// Smart-playlist filter expression
        #[arg(long)]
        smart: Option<String>,
        #[arg(long)]
        json: bool,
    },
    /// Add tracks to playlist
    Add {
        /// Playlist id
        pid: i64,
        /// Library track id (repeatable)
        #[arg(long = "id", value_name = "ID")]
        ids: Vec<String>,
        /// File, folder, or glob (repeatable)
        #[arg(value_name = "PATH")]
        paths: Vec<String>,
        /// Recurse into folders
        #[arg(long)]
        recursive: bool,
        #[arg(long)]
        json: bool,
    },
    /// Remove a track from a playlist
    Remove {
        /// Playlist id
        pid: i64,
        /// Library track id
        track_id: i64,
        #[arg(long)]
        json: bool,
    },
    /// Reorder a track within a playlist
    Reorder {
        /// Playlist id
        pid: i64,
        /// Zero-based source index
        from: i64,
        /// Zero-based destination index
        to: i64,
        #[arg(long)]
        json: bool,
    },
    /// Load playlist into queue
    Load {
        /// Playlist id
        pid: i64,
        /// Play after load
        #[arg(long)]
        play: bool,
        /// Replace active queue
        #[arg(long)]
        replace: bool,
        #[arg(long)]
        json: bool,
    },
    /// Save queue as playlist
    Save {
        /// Playlist name
        name: String,
        /// Queue id
        #[arg(long)]
        queue: Option<i64>,
        #[arg(long)]
        json: bool,
    },
    /// Delete playlist
    Delete {
        /// Playlist id
        pid: i64,
        #[arg(long)]
        json: bool,
    },
    /// Rename playlist
    Rename {
        /// Playlist id
        pid: i64,
        /// New name
        name: String,
        #[arg(long)]
        json: bool,
    },
    /// Export playlist to file
    Export {
        /// Playlist id
        pid: i64,
        /// Output file path
        path: String,
        /// Format: m3u|pls|json
        #[arg(long, default_value = "m3u", value_parser = ["m3u", "pls", "json"])]
        format: String,
    },
    /// Import playlist from file
    Import {
        /// Input file path
        path: String,
        /// Playlist name (default: filename)
        #[arg(long)]
        name: Option<String>,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum LibraryCommand {
    /// Scan library
    Scan {
        /// Scan path (default: library music dir)
        #[arg(long, value_name = "PATH")]
        path: Option<String>,
        /// Full-file BLAKE3 (slower)
        #[arg(long)]
        full_hash: bool,
        #[arg(long)]
        json: bool,
    },
    #[command(about = "Measure ReplayGain 2.0 gains")]
    Analyze {
        /// Re-measure tracks that already carry gains
        #[arg(long)]
        reanalyze: bool,
        /// Library id (0 = all tracks)
        #[arg(long, default_value_t = 0)]
        library: i64,
        #[arg(long)]
        json: bool,
    },
    /// Search library
    Search {
        /// FTS query
        query: String,
        /// Limit
        #[arg(long, default_value_t = 50)]
        limit: i32,
        #[arg(long)]
        json: bool,
    },
    /// Library stats
    Stats {
        /// Top-N most played tracks (0 = totals only)
        #[arg(long, default_value_t = -1, allow_hyphen_values = true)]
        top_tracks: i32,
        /// Top-N albums by total plays (0 = not requested)
        #[arg(long, default_value_t = 0, allow_hyphen_values = true)]
        top_albums: i32,
        /// Top-N genres by total plays (0 = not requested)
        #[arg(long, default_value_t = 0, allow_hyphen_values = true)]
        top_genres: i32,
        /// Top-N artists by total plays (0 = not requested)
        #[arg(long, default_value_t = 0, allow_hyphen_values = true)]
        top_artists: i32,
        /// Restrict top charts and play time to the last N days
        #[arg(long, value_name = "DAYS")]
        since_days: Option<u32>,
        /// Queue overview: all or id (repeatable)
        #[arg(long = "queue", value_name = "QUEUE")]
        queues: Vec<String>,
        /// Playlist overview by id (repeatable)
        #[arg(long = "playlist", value_name = "ID")]
        playlists: Vec<i64>,
        #[arg(long)]
        json: bool,
    },
    /// Add file or directory to library
    Add {
        /// File or directory path
        path: String,
        /// Recurse into subdirectories
        #[arg(long)]
        recursive: bool,
        #[arg(long)]
        json: bool,
    },
    /// Remove track from library
    Remove {
        /// Track id or path
        id: String,
        #[arg(long)]
        json: bool,
    },
    /// List all tracks in library
    List {
        /// Search query (title, artist, album, genre)
        #[arg(long, default_value = "")]
        query: String,
        #[arg(
            long,
            default_value = "",
            help = "Sort field: id, title, artist, album, year, rating, play_count, duration, date_added"
        )]
        sort: String,
        /// Sort direction: asc or desc
        #[arg(long, default_value = "")]
        order: String,
        /// Column allowlist: id,title,artist,album,genre,year,rating,duration,path
        #[arg(long, default_value = "")]
        columns: String,
        /// Filter by artist
        #[arg(long, default_value = "")]
        artist: String,
        /// Filter by album
        #[arg(long, default_value = "")]
        album: String,
        /// Filter by genre
        #[arg(long, default_value = "")]
        genre: String,
        /// Filter by user rating (0-5)
        #[arg(long, default_value_t = 0, value_parser = clap::value_parser!(i32).range(0..=5))]
        rating: i32,
        /// Limit results
        #[arg(long, default_value_t = 50)]
        limit: i32,
        /// Offset for pagination
        #[arg(long, default_value_t = 0)]
        offset: i32,
        #[arg(long)]
        json: bool,
    },
    /// List favorited (rated) tracks
    Favorites {
        /// Minimum rating (0-5)
        #[arg(
            long,
            default_value_t = 1,
            value_parser = clap::value_parser!(i32).range(0..=5)
        )]
        min_rating: i32,
        /// Limit results
        #[arg(long, default_value_t = 50)]
        limit: i32,
        #[arg(long)]
        json: bool,
    },
    /// Find duplicate tracks in the library
    Duplicates {
        #[arg(long)]
        json: bool,
    },
    /// Report or prune missing/duplicate tracks
    Maintenance {
        /// report or prune
        #[arg(default_value = "report", value_parser = ["report", "prune"])]
        action: String,
        /// Report only, no changes
        #[arg(long)]
        dry_run: bool,
        /// Library id (default: 1)
        #[arg(long, default_value_t = 1)]
        library: i64,
        #[arg(long)]
        json: bool,
    },
    /// Export the library catalog to a JSON file
    Export {
        /// Destination JSON file path
        path: String,
        #[arg(long)]
        json: bool,
    },
    /// Import a library catalog JSON file
    Import {
        /// Source JSON file path
        path: String,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum TagCommand {
    /// Edit track tag
    Edit {
        /// Track id or file path
        id: String,
        #[arg(
            help = "Field (title,artist,album,album_artist,genre,year,track_number,disc_number)",
            value_parser = ["title", "artist", "album", "album_artist", "genre", "year", "track_number", "disc_number"]
        )]
        field: String,
        /// New value
        value: String,
        #[arg(long)]
        json: bool,
    },
    /// Embed or remove front-cover artwork on a track
    Cover {
        /// Track id or file path
        id: String,
        /// Image file path (omit or pass --clear to remove embedded cover)
        image: Option<String>,
        /// Remove embedded front cover
        #[arg(long)]
        clear: bool,
        #[arg(long)]
        json: bool,
    },
    /// Get track tags
    Get {
        /// Track id or file path
        id: String,
        /// Single field (default: all)
        field: Option<String>,
        /// Output file path (cover art only)
        #[arg(long, default_value = "")]
        out: String,
        #[arg(long)]
        json: bool,
    },
    /// Batch-edit tags from a file
    Batch {
        /// Tag assignments file (JSON or id|field|value lines)
        #[arg(long)]
        file: String,
        /// Validate only, do not write
        #[arg(long)]
        dry_run: bool,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum TrackCommand {
    /// Rate a track (0-5)
    Rate {
        /// Track id or file path
        id: String,
        /// Rating (0-5)
        #[arg(default_value_t = 0, value_parser = clap::value_parser!(i32).range(0..=5))]
        rating: i32,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum HistoryCommand {
    /// List playback history
    List {
        /// Limit entries
        #[arg(long, default_value_t = 50, allow_negative_numbers = true)]
        limit: i32,
        #[arg(long)]
        json: bool,
    },
    /// Clear playback history
    Clear {
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum BookmarkCommand {
    /// Add bookmark at a position
    Add {
        /// mm:ss or seconds (default: current position)
        #[arg(allow_negative_numbers = true)]
        time: Option<String>,
        /// Bookmark note
        #[arg(long, default_value = "")]
        note: String,
        /// Track id (default: current track)
        #[arg(long, default_value_t = 0)]
        track: i64,
        #[arg(long)]
        json: bool,
    },
    /// List bookmarks
    List {
        /// Track id (default: current track)
        #[arg(long, default_value_t = 0)]
        track: i64,
        #[arg(long)]
        json: bool,
    },
    /// Remove a bookmark
    Remove {
        /// Bookmark id
        id: i64,
        #[arg(long)]
        json: bool,
    },
    /// Play and seek to a bookmark
    Goto {
        /// Bookmark id
        id: i64,
        #[arg(long)]
        json: bool,
    },
}

#[derive(Debug, Subcommand)]
pub enum LyricsCommand {
    /// Set lyrics for a track
    Set {
        /// Lyrics text (LRC format when synced)
        text: Option<String>,
        /// Text is time-coded LRC
        #[arg(long)]
        synced: bool,
        /// Read lyrics from .lrc file
        #[arg(long)]
        file: Option<String>,
        /// Provenance label (default: local)
        #[arg(long, default_value = "local")]
        source: String,
        /// Track id or path (default: current track)
        #[arg(long)]
        track: Option<String>,
        #[arg(long)]
        json: bool,
    },
    /// Get lyrics for a track
    Get {
        /// Track id or path (default: current track)
        #[arg(long)]
        track: Option<String>,
        /// Write lyrics to .lrc file
        #[arg(long)]
        out: Option<String>,
        /// Display live lyrics synced to playback
        #[arg(long)]
        live: bool,
        #[arg(long)]
        json: bool,
    },
    /// Remove lyrics for a track
    Remove {
        /// Track id or path (default: current track)
        #[arg(long)]
        track: Option<String>,
        #[arg(long)]
        json: bool,
    },
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn direct_paths_and_a_subcommand_are_separate_groups() {
        // `trailing_var_arg` collects everything after the first bare token, so
        // a subcommand has to come first; the shell then rejects the pairing.
        let cli = Cli::try_parse_from(["kanariv", "--save", "a.wav", "b.wav"]).expect("parse");
        assert!(cli.save);
        assert_eq!(cli.paths, ["a.wav", "b.wav"]);
        assert!(cli.command.is_none());

        let cli = Cli::try_parse_from(["kanariv", "play"]).expect("parse");
        assert!(!cli.save);
        assert_eq!(cli.paths, Vec::<std::path::PathBuf>::new());
        assert!(matches!(cli.command, Some(Command::Play { .. })));
    }

    #[test]
    fn playlist_add_takes_repeatable_ids_and_paths() {
        let cli = Cli::try_parse_from([
            "kanariv",
            "playlist",
            "add",
            "3",
            "--id",
            "7",
            "--id",
            "9",
            "one.mp3",
            "two.mp3",
            "--recursive",
        ])
        .expect("parse");
        let Some(Command::Playlist {
            command:
                Some(PlaylistCommand::Add {
                    pid,
                    ids,
                    paths,
                    recursive,
                    ..
                }),
        }) = cli.command
        else {
            panic!("expected playlist add");
        };
        assert_eq!(pid, 3);
        assert_eq!(ids, ["7", "9"]);
        assert_eq!(paths, ["one.mp3", "two.mp3"]);
        assert!(recursive);
    }

    #[test]
    fn playlist_save_queue_is_optional() {
        let cli = Cli::try_parse_from(["kanariv", "playlist", "save", "mix"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Playlist {
                command: Some(PlaylistCommand::Save { queue: None, .. })
            })
        ));
    }

    #[test]
    fn playlist_export_rejects_unknown_format() {
        assert!(Cli::try_parse_from([
            "kanariv", "playlist", "export", "1", "out.txt", "--format", "txt"
        ])
        .is_err());
    }

    #[test]
    fn playlist_export_format_defaults_to_m3u() {
        let cli =
            Cli::try_parse_from(["kanariv", "playlist", "export", "1", "out.bin"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Playlist {
                command: Some(PlaylistCommand::Export { ref format, .. })
            }) if format == "m3u"
        ));
    }

    #[test]
    fn preview_parses_file_and_keep_playing() {
        let cli = Cli::try_parse_from(["kanariv", "preview", "clip.wav", "--keep-playing"])
            .expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Preview {
                file: Some(ref file),
                stop: false,
                seek: None,
                keep_playing: true
            }) if file == "clip.wav"
        ));

        let stop_cli = Cli::try_parse_from(["kanariv", "preview", "--stop"]).expect("parse");
        assert!(matches!(
            stop_cli.command,
            Some(Command::Preview {
                file: None,
                stop: true,
                seek: None,
                keep_playing: false
            })
        ));
    }

    #[test]
    fn tag_edit_rejects_a_field_the_writer_cannot_set() {
        let cli =
            Cli::try_parse_from(["kanariv", "tag", "edit", "3", "title", "New"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Tag {
                command: Some(TagCommand::Edit { ref id, ref field, ref value, json: false })
            }) if id == "3" && field == "title" && value == "New"
        ));
        // `cover` is readable but not an `edit` target (CLI11 IsMember).
        assert!(Cli::try_parse_from(["kanariv", "tag", "edit", "3", "cover", "x"]).is_err());
    }

    #[test]
    fn tag_get_field_is_optional_and_out_defaults_empty() {
        let cli = Cli::try_parse_from(["kanariv", "tag", "get", "3"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Tag {
                command: Some(TagCommand::Get { ref id, field: None, ref out, json: false })
            }) if id == "3" && out.is_empty()
        ));
        let cli = Cli::try_parse_from(["kanariv", "tag", "get", "3", "cover", "--out", "c.jpg"])
            .expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Tag {
                command: Some(TagCommand::Get { field: Some(ref field), ref out, .. })
            }) if field == "cover" && out == "c.jpg"
        ));
    }

    #[test]
    fn tag_batch_requires_a_file() {
        assert!(Cli::try_parse_from(["kanariv", "tag", "batch"]).is_err());
        let cli = Cli::try_parse_from(["kanariv", "tag", "batch", "--file", "e.txt", "--dry-run"])
            .expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Tag {
                command: Some(TagCommand::Batch { ref file, dry_run: true, json: false })
            }) if file == "e.txt"
        ));
    }

    #[test]
    fn track_rate_defaults_to_zero_and_bounds_the_rating() {
        let cli = Cli::try_parse_from(["kanariv", "track", "rate", "3"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Track {
                command: Some(TrackCommand::Rate {
                    rating: 0,
                    json: false,
                    ..
                })
            })
        ));
        assert!(Cli::try_parse_from(["kanariv", "track", "rate", "3", "6"]).is_err());
    }

    #[test]
    fn volume_accepts_negative_delta() {
        let cli = Cli::try_parse_from(["kanariv", "volume", "-10"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Volume { level: Some(ref level), .. }) if level == "-10"
        ));
    }

    #[test]
    fn seek_accepts_negative_relative_time() {
        let cli = Cli::try_parse_from(["kanariv", "seek", "-5"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Seek { ref time, .. }) if time == "-5"
        ));
    }

    #[test]
    fn library_stats_defaults_match_the_cpp_options() {
        let cli = Cli::try_parse_from(["kanariv", "library", "stats"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Library {
                command: Some(LibraryCommand::Stats {
                    top_tracks: -1,
                    top_albums: 0,
                    top_genres: 0,
                    top_artists: 0,
                    json: false,
                    ..
                })
            })
        ));
    }

    #[test]
    fn library_stats_collects_repeatable_selectors() {
        let cli = Cli::try_parse_from([
            "kanariv",
            "library",
            "stats",
            "--top-tracks",
            "5",
            "--since-days",
            "7",
            "--queue",
            "all",
            "--queue",
            "3",
            "--playlist",
            "2",
        ])
        .expect("parse");
        let Some(Command::Library {
            command:
                Some(LibraryCommand::Stats {
                    top_tracks,
                    since_days,
                    queues,
                    playlists,
                    ..
                }),
        }) = cli.command
        else {
            panic!("expected library stats");
        };
        assert_eq!(top_tracks, 5);
        assert_eq!(since_days, Some(7));
        assert_eq!(queues, ["all", "3"]);
        assert_eq!(playlists, [2]);
    }

    #[test]
    fn library_maintenance_action_defaults_to_report() {
        let cli = Cli::try_parse_from(["kanariv", "library", "maintenance"]).expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Library {
                command: Some(LibraryCommand::Maintenance { ref action, library: 1, dry_run: false, json: false })
            }) if action == "report"
        ));
        assert!(Cli::try_parse_from(["kanariv", "library", "maintenance", "vacuum"]).is_err());
    }

    #[test]
    fn library_list_bounds_the_rating_filter() {
        assert!(Cli::try_parse_from(["kanariv", "library", "list", "--rating", "6"]).is_err());
        let cli = Cli::try_parse_from(["kanariv", "library", "favorites", "--min-rating", "0"])
            .expect("parse");
        assert!(matches!(
            cli.command,
            Some(Command::Library {
                command: Some(LibraryCommand::Favorites {
                    min_rating: 0,
                    limit: 50,
                    json: false
                })
            })
        ));
    }
}
