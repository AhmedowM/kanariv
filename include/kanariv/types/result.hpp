#pragma once

/**
 * @file result.hpp
 * @brief CLI result types and variants for the kanariv IPC protocol.
 * @ingroup kanariv_ipc
 *
 * Defines all result structs returned by the kanariv service daemon
 * and the `Result` variant.
 */

#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <cstddef>
#include <array>
#include <cstdint>
#include <optional>
#include <string>
#include <variant>
#include <vector>

// ---- playback ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Playback Status Result
// ---------------------------------------------------------------------------

/**
 * @struct Status
 * @brief Current playback status returned by StatusReq and most mutating commands.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Status", "state": "Playing", "pos": 120.5, "dur": 240.0, "vol": 0.8,
 * "muted": false, "shuffle": true, "repeat": "Off", "track_id": 123, "title": "Song", "artist":
 * "Artist", "path": "/music/song.mp3", "q_size": 10, "q_idx": 0}
 *
 * @param state Current playback state.
 * @param pos Current playback position in seconds.
 * @param dur Total duration of current track in seconds.
 * @param vol Current volume level (0.0 to 1.0).
 * @param muted Whether playback is muted.
 * @param shuffle Whether shuffle mode is enabled.
 * @param repeat Current repeat mode.
 * @param track_id ID of the currently playing track (0 if none).
 * @param title Title of the current track.
 * @param artist Artist of the current track.
 * @param path File path of the current track.
 * @param q_size Number of tracks in the active queue.
 * @param q_idx Index of the current track in the queue (0-based).
 */
struct Status final {
    /**
     * @brief Current playback state.
     */
    kanariv::types::PlaybackState state{kanariv::types::PlaybackState::Stopped};
    /**
     * @brief Current playback position in seconds.
     */
    double pos{0.0};
    /**
     * @brief Total duration of current track in seconds.
     */
    double dur{0.0};
    /**
     * @brief Current volume level (0.0 to 1.0).
     */
    float vol{1.0f};
    /**
     * @brief Whether playback is muted.
     */
    bool muted{false};
    /**
     * @brief Whether shuffle mode is enabled.
     */
    bool shuffle{false};
    /**
     * @brief Current repeat mode.
     */
    kanariv::types::RepeatMode repeat{kanariv::types::RepeatMode::Off};
    /**
     * @brief ID of the currently playing track (0 if none).
     */
    int64_t track_id{0};
    /**
     * @brief Title of the current track.
     */
    std::string title{};
    /**
     * @brief Artist of the current track.
     */
    std::string artist{};
    /**
     * @brief File path of the current track.
     */
    std::string path{};
    /**
     * @brief Number of tracks in the active queue.
     */
    std::size_t q_size{0};
    /**
     * @brief Index of the current track in the queue (0-based).
     */
    std::size_t q_idx{0};
    /**
     * @brief Daemon/library version (full git tag).
     * @details Populated by the daemon (service_detail::buildStatus); empty
     * when the producer did not set one.
     */
    std::string version;
    /**
     * @brief How the command that produced this status changed playback.
     * @details `"resumed"` when playback continued in place (paused ->
     * playing, or a restored session), `"started"` when it began from a track
     * head, `"already_playing"` for a no-op resume. Empty for
     * read-only replies (`StatusReq`/`StatusWait`) and transitions that need
     * no wording, so a client never probes before acting to choose a message.
     */
    std::string transition;
    /// True while a non-blocking Preview audition clip is actively playing.
    bool preview_active{false};
    /// Current playback position of the active Preview clip in seconds.
    double preview_pos{0.0};
    /// Total duration of the active Preview clip in seconds.
    double preview_dur{0.0};
    /// File path of the active Preview clip.
    std::string preview_file{};
    /// Optional daemon-side A-B repeat loop start (seconds).
    std::optional<double> ab_point_a{};
    /// Optional daemon-side A-B repeat loop end (seconds).
    std::optional<double> ab_point_b{};
    /// Active daemon-side sleep timer mode ("off", "duration", "tracks", or "end_of_track").
    std::string sleep_timer_mode{"off"};
    /// Remaining seconds for timed sleep timer (0 when off, tracks, or end_of_track).
    int64_t sleep_timer_remaining_sec{0};
    /// Remaining tracks for track-count sleep timer (or 1 when waiting for end_of_track).
    int32_t sleep_timer_remaining_tracks{0};
    /// True when timed sleep timer finishes the active track after time expires.
    bool sleep_timer_finish_track{false};
    /// Configured sleep timer fade-out duration in seconds (0 = off).
    int32_t sleep_timer_fade_out_sec{0};
    /// Read-only peek of the previous track in active playback order (0 if none).
    int64_t prev_track_id{0};
    std::string prev_title{};
    std::string prev_artist{};
    std::string prev_album{};
    std::string prev_path{};
    double prev_dur{0.0};
    /// Read-only peek of the next track in active playback order (0 if none).
    int64_t next_track_id{0};
    std::string next_title{};
    std::string next_artist{};
    std::string next_album{};
    std::string next_path{};
    double next_dur{0.0};
};

// ---------------------------------------------------------------------------
// Volume Results
// ---------------------------------------------------------------------------

/**
 * @struct VolumeInfo
 * @brief Current volume level and mute state (returned by VolumeSet).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "VolumeInfo", "vol": 0.8, "muted": false}
 *
 * @param vol Current volume level (0.0 to 1.0).
 * @param muted Whether playback is muted.
 */
struct VolumeInfo final {
    /**
     * @brief Current volume level (0.0 to 1.0).
     */
    float vol{1.0f};
    /**
     * @brief Whether playback is muted.
     */
    bool muted{false};
};

} // namespace kanariv::ipc

// ---- queue ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Queue Results
// ---------------------------------------------------------------------------

/**
 * @struct QueueTracks
 * @brief List of tracks in a queue (returned by QueueList, QueueAdd, QueueRemove, etc.).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueTracks", "tracks": [{"id": 1, "title": "Song", ...}]}
 *
 * @param tracks Vector of tracks in the queue.
 */
struct QueueTracks final {
    /**
     * @brief Vector of tracks in the queue.
     */
    std::vector<kanariv::types::TrackRow> tracks{};
};

/**
 * @struct QueueAddItem
 * @brief One resolved track's outcome inside a QueueAddReport.
 * @ingroup kanariv_ipc
 *
 * @param query The query as sent.
 * @param track Resolved track (empty id when the query did not resolve).
 * @param status "added", "duplicate" (already queued), or "failed".
 * @param detail Failure message; empty unless the status is "failed".
 */
struct QueueAddItem final {
    /**
     * @brief The query as sent.
     */
    std::string query{};
    /**
     * @brief Resolved track (empty id when the query did not resolve).
     */
    kanariv::types::TrackRow track{};
    /**
     * @brief "added", "duplicate", or "failed".
     */
    std::string status{};
    /**
     * @brief Failure message; empty unless the status is "failed".
     */
    std::string detail{};
};

/**
 * @struct QueueAddReport
 * @brief Per-query outcome of a QueueAddBatch.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueAddReport", "items": [{"query": "12", "status": "added"}]}
 *
 * @param items One entry per resolved track, in request order; a query that
 * resolves to nothing yields one entry with an empty track.
 */
struct QueueAddReport final {
    /**
     * @brief One entry per resolved track, in request order; a query that
     * resolves to nothing yields one entry with an empty track.
     */
    std::vector<QueueAddItem> items{};
};

/**
 * @struct QueueRemoveItem
 * @brief One selector's outcome inside a QueueRemoveReport.
 * @ingroup kanariv_ipc
 *
 * @param selector The selector as sent.
 * @param track Resolved track (empty id when the selector did not match).
 * @param status "removed", "missing", or "failed".
 * @param detail Failure message; empty unless the status is "failed".
 */
struct QueueRemoveItem final {
    /**
     * @brief The selector as sent.
     */
    std::string selector{};
    /**
     * @brief Resolved track (empty id when the selector did not match).
     */
    kanariv::types::TrackRow track{};
    /**
     * @brief "removed", "missing", or "failed".
     */
    std::string status{};
    /**
     * @brief Failure message; empty unless the status is "failed".
     */
    std::string detail{};
};

/**
 * @struct QueueRemoveReport
 * @brief Per-selector outcome of a QueueRemoveBatch.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueRemoveReport", "items": [{"selector": "#pos:2", "status":
 * "removed"}]}
 *
 * @param items One entry per selector, in request order.
 */
struct QueueRemoveReport final {
    /**
     * @brief One entry per selector, in request order.
     */
    std::vector<QueueRemoveItem> items{};
};

/**
 * @struct QueueEntry
 * @brief One queue in a Queues listing.
 * @ingroup kanariv_ipc
 *
 * @param id Queue id.
 * @param name Queue display name.
 * @param tracks Number of tracks in the queue.
 * @param active Whether this is the active queue.
 */
struct QueueEntry final {
    /**
     * @brief Queue id.
     */
    int64_t id{0};
    /**
     * @brief Queue display name.
     */
    std::string name{};
    /**
     * @brief Number of tracks in the queue.
     */
    std::size_t tracks{0};
    /**
     * @brief Whether this is the active queue.
     */
    bool active{false};
    /**
     * @brief Whether this is an ephemeral direct-play queue.
     */
    bool temp{false};
};

/**
 * @struct Queues
 * @brief List of queues (returned by QueueQueues).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Queues", "queues": [{"id": 1, "name": "q", "tracks": 3}]}
 *
 * @param entries Queue entries.
 */
struct Queues final {
    /**
     * @brief Queue entries.
     */
    std::vector<QueueEntry> entries{};
};

/**
 * @struct QueueCreated
 * @brief New queue id (returned by QueueCreate).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueCreated", "id": 3, "name": "mix"}
 *
 * @param id New queue id.
 * @param name New queue name.
 */
struct QueueCreated final {
    /**
     * @brief New queue id.
     */
    int64_t id{0};
    /**
     * @brief New queue name.
     */
    std::string name{};
};

} // namespace kanariv::ipc

// ---- playlist ----

namespace kanariv::ipc {

/**
 * @struct PlaylistLoaded
 * @brief Playlist load target and status (returned by PlaylistLoad).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistLoaded", "queue_id": 3, "status": {...}}
 *
 * @param queue_id Target queue id (new queue, or active queue with replace).
 * @param status Playback status after loading.
 */
struct PlaylistLoaded final {
    /**
     * @brief Target queue id.
     */
    int64_t queue_id{0};
    /**
     * @brief Playback status after loading.
     */
    Status status{};
};

/**
 * @struct Playlists
 * @brief List of playlists (returned by PlaylistList).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Playlists", "playlists": [{"id": 1, "name": "My Playlist", ...}]}
 *
 * @param playlists Vector of playlists.
 */
struct Playlists final {
    /**
     * @brief Vector of playlists.
     */
    std::vector<kanariv::types::Playlist> playlists{};
};

/**
 * @struct PlaylistData
 * @brief Playlist contents with format info (returned by PlaylistExport, PlaylistTracks).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistData", "tracks": [...], "format": "m3u"}
 *
 * @param tracks Tracks in the playlist.
 * @param format Export format (e.g., "m3u").
 */
struct PlaylistData final {
    /**
     * @brief Tracks in the playlist.
     */
    std::vector<kanariv::types::TrackRow> tracks{};
    /**
     * @brief Export format (e.g., "m3u").
     */
    std::string format{};
};

/**
 * @struct PlaylistCreated
 * @brief New playlist id (returned by PlaylistCreate).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistCreated", "id": 2, "name": "mix"}
 *
 * @param id New playlist id.
 * @param name New playlist name.
 */
struct PlaylistCreated final {
    /**
     * @brief New playlist id.
     */
    int64_t id{0};
    /**
     * @brief New playlist name.
     */
    std::string name{};
};

/**
 * @struct PlaylistImportReport
 * @brief Playlist import outcome (returned by PlaylistImport).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistImportReport", "pid": 2, "matched": 9}
 *
 * @param pid Created playlist id.
 * @param name Created playlist name.
 * @param tracks Imported tracks.
 * @param matched Lines matched to library tracks.
 * @param skipped Lines with no library match.
 * @param duplicates Lines already present (skipped).
 */
struct PlaylistImportReport final {
    /**
     * @brief Created playlist id.
     */
    int64_t pid{0};
    /**
     * @brief Created playlist name.
     */
    std::string name{};
    /**
     * @brief Imported tracks.
     */
    std::vector<kanariv::types::TrackRow> tracks{};
    /**
     * @brief Lines matched to library tracks.
     */
    std::size_t matched{0};
    /**
     * @brief Lines with no library match.
     */
    std::size_t skipped{0};
    /**
     * @brief Lines already present (skipped).
     */
    std::size_t duplicates{0};
};

} // namespace kanariv::ipc

// ---- library ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Library Statistics Results
// ---------------------------------------------------------------------------

// The canonical type is `kanariv::types::LibraryStats`.

// ---------------------------------------------------------------------------
// TrackRow and Playlist Results
// ---------------------------------------------------------------------------

/**
 * @struct Tracks
 * @brief List of tracks (returned by LibraryList).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Tracks", "tracks": [{"id": 1, "title": "Song", ...}]}
 *
 * @param tracks Vector of tracks.
 */
struct Tracks final {
    /**
     * @brief Vector of tracks.
     */
    std::vector<kanariv::types::TrackRow> tracks{};
};

/**
 * @struct SearchResults
 * @brief Library search hits with the query (returned by LibrarySearch).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "SearchResults", "query": "beatles", "tracks": [...]}
 *
 * @param query Search query string (for match highlighting).
 * @param tracks Matching tracks.
 */
struct SearchResults final {
    /**
     * @brief Search query string.
     */
    std::string query{};
    /**
     * @brief Matching tracks.
     */
    std::vector<kanariv::types::TrackRow> tracks{};
};

/**
 * @struct ScanReport
 * @brief Library scan outcome (returned by LibraryScan).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ScanReport", "added": 12}
 *
 * @param added Number of newly inserted tracks.
 */
struct ScanReport final {
    /**
     * @brief Number of newly inserted tracks.
     */
    std::size_t added{0};
};

/**
 * @struct AnalyzeReport
 * @brief ReplayGain analysis outcome (returned by LibraryAnalyze).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "AnalyzeReport", "tracks": 120, "analyzed": 118, "failed": 2,
 *   "skipped": 0}
 *
 * @param tracks Tracks considered in the pass.
 * @param analyzed Tracks measured and written.
 * @param failed Tracks that could not be measured or stored.
 * @param skipped Tracks left alone because they already had gains.
 */
struct AnalyzeReport final {
    /**
     * @brief Tracks considered in the pass.
     */
    int64_t tracks{0};
    /**
     * @brief Tracks measured and written.
     */
    int64_t analyzed{0};
    /**
     * @brief Tracks that could not be measured or stored.
     */
    int64_t failed{0};
    /**
     * @brief Tracks left alone because they already had gains.
     */
    int64_t skipped{0};
};

// ---------------------------------------------------------------------------
// TrackRow Detail Results
// ---------------------------------------------------------------------------

/**
 * @struct SingleTrack
 * @brief Single track with full metadata (returned by TagGet, LibrarySearch single result).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "SingleTrack", "track": {"id": 1, "title": "Song", ...}}
 *
 * @param track TrackRow metadata.
 * @param cover_mime MIME type of cover art (e.g., "image/jpeg"), empty when no cover.
 * @param cover_data Base64-encoded cover art (RFC 4648), empty when no cover.
 */
struct SingleTrack final {
    /**
     * @brief TrackRow metadata.
     */
    kanariv::types::TrackRow track{};
    /**
     * @brief MIME type of cover art (e.g., "image/jpeg"), empty when no cover.
     */
    std::string cover_mime{};
    /**
     * @brief Base64-encoded cover art (RFC 4648), empty when no cover.
     */
    std::string cover_data{};
    /**
     * @brief Raw cover art bytes when binary framing is requested (not serialized in JSON).
     */
    std::vector<std::byte> cover_bytes{};
};

/**
 * @struct TrackInfo
 * @brief TrackRow with play statistics (returned by Info command).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TrackInfo", "track": {...}, "play_count": 42, "last_played":
 * 1699999999000}
 *
 * @param track TrackRow metadata.
 * @param play_count Number of times this track has been played.
 * @param last_played Timestamp of last play (milliseconds since epoch, 0 if never).
 */
struct TrackInfo final {
    /**
     * @brief TrackRow metadata.
     */
    kanariv::types::TrackRow track{};
    /**
     * @brief Number of times this track has been played.
     */
    int64_t play_count{0};
    /**
     * @brief Timestamp of last play (milliseconds since epoch, 0 if never).
     */
    int64_t last_played{0};
};

/**
 * @struct LibraryMaintenanceReport
 * @brief Library reconciliation report (returned by LibraryMaintenance).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryMaintenanceReport", "tracks_checked": 100,
 *   "missing_tracks": [...], "duplicate_groups": 2, "duplicate_tracks": 3}
 *
 * @param tracks_checked Number of live rows examined.
 * @param missing_tracks Tracks whose paths no longer exist on disk.
 * @param duplicate_groups Number of path-sharing groups.
 * @param duplicate_tracks Number of redundant rows in duplicate groups.
 */
struct LibraryMaintenanceReport final {
    /**
     * @brief Number of live rows examined.
     */
    std::size_t tracks_checked{};
    /**
     * @brief Tracks whose paths no longer exist on disk.
     */
    std::vector<kanariv::types::TrackRow> missing_tracks{};
    /**
     * @brief Number of path-sharing groups.
     */
    std::size_t duplicate_groups{};
    /**
     * @brief Number of redundant rows in duplicate groups.
     */
    std::size_t duplicate_tracks{};
};

} // namespace kanariv::ipc

// ---- tag ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Tag Batch-Edit Results
// ---------------------------------------------------------------------------

/**
 * @struct TagBatchEditEntryResult
 * @brief Per-entry result of a TagBatchEdit command.
 * @ingroup kanariv_ipc
 *
 * @json_example {"id": 123, "field": "artist", "ok": true}
 *
 * @param id Resolved track id (nullopt if identification failed).
 * @param path Path used to identify the track (if id was not given).
 * @param field Tag field that was attempted.
 * @param ok True when the entry was applied successfully.
 * @param error Human-readable error message when ok is false.
 */
struct TagBatchEditEntryResult final {
    /// Track ID targeted by this entry (if provided or resolved).
    std::optional<int64_t> id{};
    /// File path targeted by this entry (if provided).
    std::optional<std::string> path{};
    /// Tag field that was attempted.
    std::string field{};
    /// True when the edit succeeded.
    bool ok{false};
    /// Diagnostic error message when @p ok is false.
    std::string error{};
};

/**
 * @struct TagBatchEditResult
 * @brief Aggregate result of a TagBatchEdit command.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TagBatchEditResult", "results": [...], "succeeded": 2, "failed": 0}
 *
 * @param results Per-entry success/failure details.
 * @param succeeded Number of entries applied successfully.
 * @param failed Number of entries that failed.
 */
struct TagBatchEditResult final {
    /// Per-entry outcomes in request order.
    std::vector<TagBatchEditEntryResult> results{};
    /// Count of entries applied successfully.
    int64_t succeeded{0};
    /// Count of entries that failed.
    int64_t failed{0};
};

} // namespace kanariv::ipc

// ---- config ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Config Results
// ---------------------------------------------------------------------------

/**
 * @struct ConfigValue
 * @brief Single configuration key-value pair (returned by ConfigGet).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigValue", "key": "volume", "value": "0.8"}
 *
 * @param key Configuration key.
 * @param value Configuration value.
 */
struct ConfigValue final {
    /**
     * @brief Configuration key.
     */
    std::string key{};
    /**
     * @brief Configuration value.
     */
    std::string value{};
};

/**
 * @struct ConfigValues
 * @brief Multiple configuration key-value pairs (returned by ConfigList).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigValues", "values": [{"key": "volume", "value": "0.8"}, ...]}
 *
 * @param values Vector of configuration values.
 */
struct ConfigValues final {
    /**
     * @brief Vector of configuration values.
     */
    std::vector<ConfigValue> values{};
};

} // namespace kanariv::ipc

// ---- history ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// History Results
// ---------------------------------------------------------------------------

/**
 * @struct History
 * @brief List of playback history entries (returned by HistoryList).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "History", "entries": [...]}
 *
 * @param entries Vector of history entries.
 */
struct History final {
    /**
     * @brief Vector of history entries.
     */
    std::vector<types::HistoryEntry> entries{};
};

} // namespace kanariv::ipc

// ---- bookmark ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Bookmark Results
// ---------------------------------------------------------------------------

/**
 * @struct Bookmarks
 * @brief List of bookmarks (returned by BookmarkList).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Bookmarks", "entries": [...]}
 *
 * @param entries Vector of bookmark entries.
 */
struct Bookmarks final {
    /**
     * @brief Vector of bookmark entries.
     */
    std::vector<types::Bookmark> entries{};
};

} // namespace kanariv::ipc

// ---- lyrics ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Lyrics Results
// ---------------------------------------------------------------------------

/**
 * @struct Lyrics
 * @brief Lyrics for a single track (returned by LyricsGet).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Lyrics", "id": 1, "track_id": 123, "lrc_text": "[00:12.34]Hello world",
 * "is_synced": true, "source": "import", "fetched_at": 1763500000000}
 *
 * @param id Row id (PK).
 * @param track_id Owning track id.
 * @param lrc_text Lyrics text (LRC format when synced).
 * @param is_synced True when lrc_text contains time-coded lines.
 * @param source Provenance label.
 * @param fetched_at Epoch milliseconds when the lyrics were stored.
 */
/**
 * @struct LyricLine
 * @brief Single parsed lyric line (optional millisecond timestamp for synced LRC).
 * @ingroup kanariv_ipc
 */
struct LyricLine final {
    std::optional<int64_t> time_ms{};
    std::string text{};
};

struct Lyrics final {
    /**
     * @brief Row id (PK).
     */
    int64_t id{};
    /**
     * @brief Owning track id.
     */
    int64_t track_id{};
    /**
     * @brief Lyrics text (LRC format when synced).
     */
    std::string lrc_text{};
    /**
     * @brief True when lrc_text contains time-coded lines.
     */
    bool is_synced{false};
    /**
     * @brief Provenance label.
     */
    std::string source{};
    /**
     * @brief Epoch milliseconds when the lyrics were stored.
     */
    int64_t fetched_at{};
    /**
     * @brief Canonical SDK-parsed synced/plain lyric lines.
     */
    std::vector<LyricLine> lines{};
};

} // namespace kanariv::ipc

// ---- device ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Device Results
// ---------------------------------------------------------------------------

/**
 * @struct Devices
 * @brief List of audio output devices (returned by DeviceList).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Devices", "devices": [{"id": "alsa:68773a", "name": "Built-in Audio",
 * "isDefault": true}, ...]}
 *
 * @param devices Vector of device information.
 */
struct Devices final {
    /**
     * @brief Vector of device information.
     */
    std::vector<types::DeviceInfo> devices{};
};

} // namespace kanariv::ipc

// ---- special ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Special Result Types
// ---------------------------------------------------------------------------

/**
 * @brief Empty result (success with no data) - uses std::monostate.
 * @ingroup kanariv_ipc
 */
using Empty = std::monostate;

/**
 * @struct Spectrum
 * @brief Real-time frequency spectrum snapshot for the active playback stream.
 * @ingroup kanariv_ipc
 */
struct Spectrum final {
    /// True when playback is active and spectrum data is populated.
    bool active{false};
    /// Normalized `0..255` frequency band levels.
    std::vector<std::uint8_t> bands{};
};

/**
 * @struct VisualizerFrame
 * @brief Synchronized spectrum bars + raw-PCM reactivity signals for any visualizer.
 * @ingroup kanariv_ipc
 */
struct VisualizerFrame final {
    bool active{false};
    std::vector<std::uint8_t> bands{};
    float bass_energy{0.0f};
    float bass_punch{0.0f};
    float mid_punch{0.0f};
    float high_energy{0.0f};
    float overall_energy{0.0f};
    std::string backend{"cava"};
    std::string reactivity{"balanced"};
};

/**
 * @struct AudioFeatures
 * @brief Real-time multi-feature audio analysis snapshot for the active playback stream.
 * @ingroup kanariv_ipc
 */
struct AudioFeatures final {
    bool active{false};
    std::array<float, 6> bands{};
    std::array<float, 6> envelopes{};
    std::array<float, 6> harmonic_bands{};
    std::array<float, 6> percussive_bands{};
    float harmonic_energy{0.0f};
    float percussive_energy{0.0f};
    float harmonic_ratio{0.5f};
    float kick_strength{0.0f};
    bool kick_triggered{false};
    float snare_strength{0.0f};
    bool snare_triggered{false};
    float hat_strength{0.0f};
    bool hat_triggered{false};
    float overall_strength{0.0f};
    bool overall_triggered{false};
    float centroid_hz{0.0f};
    float flatness{0.0f};
    float rolloff_hz{0.0f};
    float rms{0.0f};
    float peak{0.0f};
    float crest_factor{0.0f};
    float bpm{0.0f};
    float beat_confidence{0.0f};
    float beat_phase{0.0f};
    std::uint64_t frame_index{0};
};

/**
 * @struct ParametricBandResult
 * @brief Applied parametric EQ filter band descriptor.
 * @ingroup kanariv_ipc
 */
struct ParametricBandResult final {
    std::string type{"peaking"};
    double frequency_hz{1000.0};
    double q{0.7071067811865476};
    double gain_db{0.0};
    bool enabled{true};
};

/**
 * @struct DspSettings
 * @brief Applied inline DSP settings snapshot.
 * @ingroup kanariv_ipc
 */
struct DspSettings final {
    bool eq_enabled{false};
    bool limiter_enabled{true};
    double preamp_db{0.0};
    std::array<double, 10> gains_db{};
    float balance{0.0f};
    bool mono{false};
    int crossfeed_preset{0};
    double speed{1.0};
    double pitch_semitones{0.0};
    bool parametric_enabled{false};
    std::vector<ParametricBandResult> parametric_bands{};
};

/**
 * @struct WaveformData
 * @brief Downsampled normalized waveform overview (`0..255` peaks) for seekbars/CLI.
 * @ingroup kanariv_ipc
 */
struct WaveformData final {
    std::string path;
    std::uint64_t total_frames{0};
    float global_peak{0.0f};
    std::vector<std::uint8_t> peaks{};
};

/**
 * @struct EqPresetItem
 * @brief Stored equalizer preset entry.
 * @ingroup kanariv_ipc
 */
struct EqPresetItem final {
    std::int64_t id{0};
    std::string name;
    std::string bands_json;
};

/**
 * @struct EqPresets
 * @brief List of saved equalizer presets.
 * @ingroup kanariv_ipc
 */
struct EqPresets final {
    std::vector<EqPresetItem> presets{};
};

} // namespace kanariv::ipc

// ---- variant ----

namespace kanariv::ipc {

/**
 * @brief Variant type representing any successful CLI result.
 *
 * Used for JSON serialization/deserialization. Contains all possible
 * result types plus Empty for successful operations with no data.
 * @ingroup kanariv_ipc
 *
 * @see toJson for serialization
 * @see resultFromJson for deserialization
 * @see protocol.cppm for IPC framing
 * @par Ownership
 * The variant owns its active result payload; vectors and strings are copied
 * or moved with the normal `std::variant` value semantics.
 */
struct BuildInfo final {
    std::string json;
};

struct FolderPrefsResult final {
    std::vector<kanariv::types::FolderPrefs> items;
};

struct DuplicatesResult final {
    std::vector<kanariv::types::DuplicateGroup> groups;
};

struct ListeningRecapResult final {
    kanariv::types::ListeningRecap recap;
};

struct FolderTreeResult final {
    kanariv::types::FolderTree tree;
};

struct DeviceProfilesResult final {
    std::vector<kanariv::types::DeviceAudioProfile> profiles;
};

struct PatternBatchItem final {
    int64_t track_id{0};
    std::string source{};
    std::string target{};
    bool applied{false};
    std::string error{};
};

struct PatternBatchResult final {
    bool dry_run{true};
    std::vector<PatternBatchItem> items;
};

using Result =
    std::variant<Status, QueueTracks, QueueAddReport, QueueRemoveReport, Queues, QueueCreated,
                 PlaylistLoaded, VolumeInfo, kanariv::types::LibraryStats, Tracks, SearchResults,
                 Playlists, PlaylistData, PlaylistCreated, PlaylistImportReport, ScanReport,
                 AnalyzeReport, LibraryMaintenanceReport, ConfigValue, ConfigValues, SingleTrack,
                 TrackInfo, History, Bookmarks, Lyrics, TagBatchEditResult, Empty, Devices,
                 Spectrum, VisualizerFrame, AudioFeatures, DspSettings, EqPresets, BuildInfo,
                 WaveformData, FolderPrefsResult, DuplicatesResult, ListeningRecapResult,
                 FolderTreeResult, DeviceProfilesResult, PatternBatchResult>;

/**
 * @brief Expected type for replies that can fail.
 * @ingroup kanariv_ipc
 *
 * `IpcReply.result` is the only error channel: a daemon-side failure is the
 * `unexpected` side, never a `Result` alternative.
 * @see kanariv::utils::Error
 */
using ExpectedReply = kanariv::utils::Expected<Result>;

} // namespace kanariv::ipc
