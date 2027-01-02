#pragma once

/**
 * @file command.hpp
 * @brief CLI command types and variants for the kanariv IPC protocol.
 * @ingroup kanariv_ipc
 *
 * Defines all command structs that can be sent from a client to the
 * kanariv service daemon and the `Command` variant.
 */

#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <optional>
#include <string>
#include <type_traits>
#include <variant>
#include <vector>

// ---- track ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// TrackRow Commands
// ---------------------------------------------------------------------------

/**
 * @struct TrackRate
 * @brief Set the user rating (0..5) on a library track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TrackRate", "track_id": 7, "rating": 5}
 *
 * @param track_id Library track ID.
 * @param rating User rating (0..5).
 * @return Empty (success with no data).
 */
struct TrackRate final {
    /**
     * @brief Library track ID.
     */
    int64_t track_id{0};
    /**
     * @brief User rating (0..5).
     */
    int32_t rating{0};
};

} // namespace kanariv::ipc

// ---- playback ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Playback Control Commands
// ---------------------------------------------------------------------------

/**
 * @struct Play
 * @brief Start playback of the active queue.
 *
 * If no track is currently loaded, starts from the beginning of the queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Play"}
 */
struct Play final {};

/**
 * @struct Pause
 * @brief Pause the currently playing track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Pause"}
 */
struct Pause final {};

/**
 * @struct Resume
 * @brief Resume playback from a paused state.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Resume"}
 */
struct Resume final {};

/**
 * @struct Restart
 * @brief Restart the current track from the beginning.
 *
 * Seeks to position 0 and ensures playback is started.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Restart"}
 */
struct Restart final {};

/**
 * @struct Stop
 * @brief Stop playback and clear the current track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Stop"}
 */
struct Stop final {};

/**
 * @struct Next
 * @brief Advance to the next track in the queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Next"}
 */
struct Next final {};

/**
 * @struct Prev
 * @brief Go to the previous track in the queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Prev"}
 */
struct Prev final {};

/**
 * @struct Seek
 * @brief Seek to a specific position in the current track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Seek", "seconds": 120.5}
 *
 * @param seconds Target position in seconds.
 */

struct Seek final {
    double seconds{0.0}; ///< Non-negative position from the start, in seconds.
};

/**
 * @struct SeekBy
 * @brief Seek relative to the current position of the current track.
 *
 * The daemon resolves the base position and clamps the result at zero, so a
 * relative seek is one atomic command instead of a status read followed by an
 * absolute seek (which races other clients).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "SeekBy", "delta": -10.0}
 *
 * @param delta Offset in seconds; negative rewinds, positive advances.
 */
struct SeekBy final {
    double delta{0.0}; ///< Offset from the current position, in seconds.
};

/**
 * @struct AbRepeatSet
 * @brief Configure or clear daemon-side A-B repeat loop points on the current track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "AbRepeatSet", "point_a": 12.5, "point_b": 42.0}
 */
struct AbRepeatSet final {
    std::optional<double> point_a{}; ///< Loop start in seconds (omit to keep existing).
    std::optional<double> point_b{}; ///< Loop end in seconds (omit to keep existing).
    bool clear{false};               ///< When true, clears both A and B points.
};

/**
 * @struct SleepTimerSet
 * @brief Configure or cancel the daemon-side sleep timer.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "SleepTimerSet", "mode": "duration", "duration_sec": 900}
 */
struct SleepTimerSet final {
    std::string mode{"off"};  ///< "off", "duration", "tracks", or "end_of_track".
    int64_t duration_sec{0};  ///< Duration in seconds when mode == "duration".
    int32_t tracks_count{0};  ///< Number of tracks to finish when mode == "tracks".
    bool finish_track{false}; ///< When true with mode == "duration", finishes the active track after time expires.
    int32_t fade_out_sec{-1}; ///< -1 = use config default, 0 = off, >0 = fade-out seconds.
};

/**
 * @struct StatusReq
 * @brief Request the current playback status.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "StatusReq"}
 *
 * @return Status object with current playback state.
 */
struct StatusReq final {};

/**
 * @struct StatusWait
 * @brief Wait for playback status to change, then return current status.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "StatusWait", "timeout_ms": 5000}
 *
 * @return Status object with current playback state once it changes (or
 *         when timeout_ms elapses).
 *
 * @param timeout_ms Maximum time to wait for a status change (default 5000).
 *         When the timeout elapses without a change, the current status is
 *         returned anyway. Use a short timeout (e.g. 1000 ms) for polling.
 */
struct StatusWait final {
    int timeout_ms{5000};  ///< Max milliseconds to wait for status change.
    bool subscribe{false}; ///< When true, server keeps streaming Status replies on state changes.
};

// ---------------------------------------------------------------------------
// Volume Commands
// ---------------------------------------------------------------------------

/**
 * @struct VolumeSet
 * @brief Set volume level, mute state, or apply a relative delta.
 *
 * Any combination of level, mute, and deltaPct can be provided.
 * If multiple are given, they are applied in order: level, then deltaPct, then mute.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "VolumeSet", "level": 50.0, "mute": false, "deltaPct": 10}
 *
 * @param level Absolute volume level as a percentage (0-100). If omitted, current level is
 * preserved unless modified by deltaPct.
 * @param mute Mute state. If true, volume is set to 0. If false and volume was 0, restores to 50%
 * (or level if provided).
 * @param deltaPct Relative volume change in percentage points (-100 to +100). Applied on top of
 * current or specified level.
 */
struct VolumeSet final {
    /**
     * @brief Absolute volume level as a percentage (0-100).
     * If omitted, current level is preserved unless modified by deltaPct.
     */
    std::optional<float> level{};

    /**
     * @brief Mute state. If true, volume is set to 0.
     * If false and volume was 0, restores to 50% (or level if provided).
     */
    std::optional<bool> mute{};

    /**
     * @brief Relative volume change in percentage points (-100 to +100).
     * Applied on top of current or specified level.
     */
    std::optional<int> deltaPct{};
};

} // namespace kanariv::ipc

// ---- queue ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Queue Commands
// ---------------------------------------------------------------------------

/**
 * @struct QueueList
 * @brief List all tracks in the active queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueList", "order": "playback"}
 *
 * @param order TrackRow order: "playback" (shuffle order, default) or "added"
 * (insertion order).
 * @return QueueTracks object with vector of tracks.
 */
struct QueueList final {
    /**
     * @brief TrackRow order ("playback" or "added").
     */
    std::string order{"playback"};
    /**
     * @brief Optional target queue id (nullopt = active queue).
     */
    std::optional<int64_t> qid{};
};

/**
 * @struct QueueQueues
 * @brief List all available queues with their track counts.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueQueues"}
 *
 * @return Queues object with queue entries (id, name, track count, active).
 */
struct QueueQueues final {};

/**
 * @struct QueueCreate
 * @brief Create a new empty queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueCreate", "name": "mix"}
 *
 * @param name Display name for the new queue.
 * @return QueueCreated object with the new queue id and name.
 */
struct QueueCreate final {
    /**
     * @brief Display name for the new queue.
     */
    std::string name{};
};

/**
 * @struct QueueDelete
 * @brief Delete a queue by id (never the active queue).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueDelete", "qid": 2}
 *
 * @param qid Queue ID to delete.
 * @return Empty (success with no data).
 */
struct QueueDelete final {
    /**
     * @brief Queue ID to delete.
     */
    int64_t qid{1};
};

/**
 * @struct PlayFiles
 * @brief Play files now in a (temporary) queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlayFiles", "paths": ["/music/a.mp3"], "save": false}
 *
 * @param paths Absolute audio file paths.
 * @param save When false the queue is temporary (purged on daemon shutdown).
 * @return Status object with updated playback state.
 */
struct PlayFiles final {
    /**
     * @brief Absolute audio file paths.
     */
    std::vector<std::string> paths{};
    /**
     * @brief Keep the queue permanently (default: temporary).
     */
    bool save{false};
};

/**
 * @struct QueueSwitch
 * @brief Switch the active queue by ID.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueSwitch", "qid": 2}
 *
 * @param qid Queue ID to switch to (1-based).
 * @return Status object with updated playback state.
 */
struct QueueSwitch final {
    /**
     * @brief Queue ID to switch to (1-based).
     */
    int64_t qid{1};
};

/**
 * @struct QueueJump
 * @brief Jump to and play a specific track within the active queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueJump", "track_id": 42}
 *
 * @param track_id Track ID in the active queue.
 * @return Status object with updated playback state.
 */
struct QueueJump final {
    /**
     * @brief Track ID in the active queue.
     */
    int64_t track_id{0};
};

/**
 * @struct QueueAdd
 * @brief Add track(s) to the active queue.
 *
 * Can add a single file by path, search by query, or add by track ID.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueAdd", "query": "song.mp3", "search": false}
 *
 * @param query Search query, file path, or track ID string.
 * @param search If true, treat query as a search term; otherwise as a path or ID.
 * @return QueueTracks object with updated queue contents.
 */
struct QueueAdd final {
    /**
     * @brief Search query, file path, or track ID string.
     */
    std::string query{};
    /**
     * @brief If true, treat query as a search term; otherwise as a path or ID.
     */
    bool search{false};
    /**
     * @brief Optional target queue ID; defaults to the active queue when omitted.
     */
    std::optional<int64_t> qid{};
    /**
     * @brief If true, insert immediately after the currently playing entry instead of appending.
     */
    bool play_next{false};
};

/**
 * @struct QueueRemove
 * @brief Remove a track from the active queue by position or track ID.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueRemove", "idOrIndex": "#pos:5"}
 *
 * @param idOrIndex Explicit selector: `#pos:<n>` is a zero-based queue
 * position and `#id:<n>` is a track ID. The prefix is mandatory -- a bare
 * number is rejected, because guessing the space it belongs to silently
 * removes a different row when the client meant the other one.
 * @return QueueTracks object with updated queue contents.
 */
struct QueueRemove final {
    /**
     * @brief `#pos:<n>` (zero-based position) or `#id:<n>` (track ID).
     */
    std::string idOrIndex{};
};

/**
 * @struct QueueAddBatch
 * @brief Add several tracks to the active queue in one round-trip.
 * @ingroup kanariv_ipc
 *
 * Each query is resolved exactly like `QueueAdd` (search term, file path, or
 * track id) against one snapshot of the queue, so the caller gets per-item
 * status instead of racing one request per item.
 *
 * @json_example {"type": "QueueAddBatch", "queries": ["12", "13"], "search": false}
 *
 * @param queries Search query, file path, or track ID string per item.
 * @param search If true, every query is a search term.
 * @return QueueAddReport object with one entry per resolved track.
 */
struct QueueAddBatch final {
    /**
     * @brief Search query, file path, or track ID string per item.
     */
    std::vector<std::string> queries{};
    /**
     * @brief If true, every query is a search term.
     */
    bool search{false};
    /**
     * @brief Optional target queue ID; defaults to the active queue when omitted.
     */
    std::optional<int64_t> qid{};
    /**
     * @brief If true, insert immediately after the currently playing entry instead of appending.
     */
    bool play_next{false};
};

/**
 * @struct QueueRemoveBatch
 * @brief Remove several tracks from the active queue in one round-trip.
 * @ingroup kanariv_ipc
 *
 * Selectors use the same mandatory `#pos:<n>` / `#id:<n>` grammar as
 * `QueueRemove` and apply in request order, each against the queue as left by
 * the previous one, so a `#pos:<n>` refers to positions after earlier entries.
 * Ids are matched by track.
 *
 * @json_example {"type": "QueueRemoveBatch", "selectors": ["#pos:3", "#id:7"]}
 *
 * @param selectors `#pos:<n>` or `#id:<n>` per item.
 * @return QueueRemoveReport object with one entry per selector.
 */
struct QueueRemoveBatch final {
    /**
     * @brief `#pos:<n>` (zero-based position) or `#id:<n>` (track ID) per item.
     */
    std::vector<std::string> selectors{};
};

/**
 * @struct QueueMove
 * @brief Move a track within the queue from one position to another.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueMove", "from": 3, "to": 0}
 *
 * @param from Source position (0-based).
 * @param to Destination position (0-based).
 * @return QueueTracks object with updated queue contents.
 */
struct QueueMove final {
    /**
     * @brief Source position (0-based).
     */
    std::size_t from{0};
    /**
     * @brief Destination position (0-based).
     */
    std::size_t to{0};
};

/**
 * @struct QueueClear
 * @brief Remove all tracks from the active queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueClear"}
 *
 * @return QueueTracks object with empty queue.
 */
struct QueueClear final {};

/**
 * @struct QueueShuffle
 * @brief Enable, disable, or toggle shuffle mode for the active queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueShuffle", "on": true}
 *
 * @param on If set, explicitly enable (true) or disable (false). If omitted, toggles the current
 * state.
 * @return Status object with updated shuffle state.
 */
struct QueueShuffle final {
    /**
     * @brief If set, explicitly enable (true) or disable (false).
     * If omitted, toggles the current state.
     */
    std::optional<bool> on{};
};

/**
 * @struct QueueRepeat
 * @brief Set or query repeat mode for the active queue.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "QueueRepeat", "mode": "One"}
 *
 * @param mode Repeat mode to set. If omitted, returns current mode via status.
 * @return Status object with updated repeat mode.
 */
struct QueueRepeat final {
    /**
     * @brief Repeat mode to set. If omitted, returns current mode via status.
     */
    std::optional<kanariv::types::RepeatMode> mode{};
};

} // namespace kanariv::ipc

// ---- playlist ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Playlist Commands
// ---------------------------------------------------------------------------

/**
 * @struct PlaylistList
 * @brief List all playlists.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistList"}
 *
 * @return Playlists object with vector of playlists.
 */
struct PlaylistList final {};

/**
 * @struct PlaylistTracks
 * @brief List tracks in a specific playlist.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistTracks", "pid": 1}
 *
 * @param pid Playlist ID.
 * @return PlaylistData object with tracks and format info.
 */
struct PlaylistTracks final {
    /**
     * @brief Playlist ID.
     */
    int64_t pid{0};
};

/**
 * @struct PlaylistCreate
 * @brief Create an empty playlist, optionally a smart playlist.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistCreate", "name": "mix"}
 *
 * @param name Display name for the new playlist.
 * @param smart_query Smart-playlist filter expression (empty = manual playlist).
 * @return PlaylistCreated object with the new playlist id and name.
 */
struct PlaylistCreate final {
    /**
     * @brief Display name for the new playlist.
     */
    std::string name{};
    /**
     * @brief Smart-playlist filter expression (empty = manual playlist).
     * See the smart-query grammar in kanariv/db/smart.hpp.
     */
    std::string smart_query{};
};

/**
 * @struct PlaylistAdd
 * @brief Append a library track to a playlist.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistAdd", "pid": 1, "track_id": 7}
 *
 * @param pid Playlist ID.
 * @param track_id Library track ID.
 * @return Empty (success with no data).
 */
struct PlaylistAdd final {
    /**
     * @brief Playlist ID.
     */
    int64_t pid{0};
    /**
     * @brief Library track ID.
     */
    int64_t track_id{0};
};

/**
 * @struct PlaylistRemove
 * @brief Remove a track from a manual playlist.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistRemove", "pid": 1, "track_id": 7}
 *
 * @param pid Playlist ID.
 * @param track_id Library track ID to remove.
 * @return Empty (success with no data).
 */
struct PlaylistRemove final {
    /**
     * @brief Playlist ID.
     */
    int64_t pid{0};
    /**
     * @brief Library track ID.
     */
    int64_t track_id{0};
};

/**
 * @struct PlaylistReorder
 * @brief Move a track within a manual playlist from one zero-based index to another.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistReorder", "pid": 1, "from": 0, "to": 2}
 *
 * @param pid Playlist ID.
 * @param from Zero-based source index.
 * @param to Zero-based destination index.
 * @return Empty (success with no data).
 */
struct PlaylistReorder final {
    /**
     * @brief Playlist ID.
     */
    int64_t pid{0};
    /**
     * @brief Zero-based source index.
     */
    int64_t from{0};
    /**
     * @brief Zero-based destination index.
     */
    int64_t to{0};
};

/**
 * @struct PlaylistLoad
 * @brief Load a playlist into the active queue and optionally start playback.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistLoad", "pid": 1, "play": true}
 *
 * @param pid Playlist ID to load.
 * @param play If true, switch to the new queue and start playback.
 * @param replace If true, replace the active queue instead of a new queue.
 * @return PlaylistLoaded object with the target queue id and status.
 */
struct PlaylistLoad final {
    /**
     * @brief Playlist ID to load.
     */
    int64_t pid{0};
    /**
     * @brief If true, switch to the target queue and start playback.
     */
    bool play{false};
    /**
     * @brief If true, replace the active queue instead of a new queue.
     */
    bool replace{false};
};

/**
 * @struct PlaylistSave
 * @brief Save the active queue as a new playlist.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistSave", "name": "My Playlist", "queue_id": 1}
 *
 * @param name Name for the new playlist.
 * @param queue_id Queue ID to save. If omitted, saves the active queue.
 * @return Empty (success with no data).
 */
struct PlaylistSave final {
    /**
     * @brief Name for the new playlist.
     */
    std::string name{};
    /**
     * @brief Queue ID to save. If omitted, saves the active queue.
     */
    std::optional<int64_t> queue_id{};
};

/**
 * @struct PlaylistDelete
 * @brief Delete a playlist by ID.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistDelete", "pid": 1}
 *
 * @param pid Playlist ID to delete.
 * @return Empty (success with no data).
 */
struct PlaylistDelete final {
    /**
     * @brief Playlist ID to delete.
     */
    int64_t pid{0};
};

/**
 * @struct PlaylistRename
 * @brief Rename an existing playlist.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistRename", "pid": 1, "newName": "New Name"}
 *
 * @param pid Playlist ID to rename.
 * @param newName New name for the playlist.
 * @return Empty (success with no data).
 */
struct PlaylistRename final {
    /**
     * @brief Playlist ID to rename.
     */
    int64_t pid{0};
    /**
     * @brief New name for the playlist.
     */
    std::string newName{};
};

/**
 * @struct PlaylistExport
 * @brief Export a playlist to a file (M3U format).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistExport", "pid": 1, "path": "/tmp/playlist.m3u", "format": "m3u"}
 *
 * @param pid Playlist ID to export.
 * @param path Output file path.
 * @param format Export format (currently only "m3u" supported).
 * @return Empty (success with no data).
 */
struct PlaylistExport final {
    /**
     * @brief Playlist ID to export.
     */
    int64_t pid{0};
    /**
     * @brief Output file path.
     */
    std::string path{};
    /**
     * @brief Export format (currently only "m3u" supported).
     */
    std::string format{"m3u"};
};

/**
 * @struct PlaylistImport
 * @brief Import a playlist from an M3U file.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "PlaylistImport", "path": "/tmp/playlist.m3u", "name": "Imported"}
 *
 * @param path Path to the M3U file.
 * @param name Optional name for the imported playlist. If omitted, derived from the filename.
 * @return Empty (success with no data).
 */
struct PlaylistImport final {
    /**
     * @brief Path to the M3U file.
     */
    std::string path{};
    /**
     * @brief Optional name for the imported playlist.
     * If omitted, derived from the filename.
     */
    std::optional<std::string> name{};
};

} // namespace kanariv::ipc

// ---- library ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Library Commands
// ---------------------------------------------------------------------------

/**
 * @struct LibraryScan
 * @brief Scan a directory for audio files and add them to the library.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryScan", "path": "/music", "full_hash": false}
 *
 * @param path Root directory to scan. If omitted, uses the music directory adjacent to the
 * database.
 * @param full_hash Full-file BLAKE3 instead of the default sampled fingerprint.
 * @return ScanReport object with the added track count.
 */
struct LibraryScan final {
    /**
     * @brief Root directory to scan. If omitted, uses the music directory
     * adjacent to the database.
     */
    std::optional<std::string> path{};
    /**
     * @brief Full-file BLAKE3 instead of the default sampled fingerprint.
     */
    bool full_hash{false};
};

/**
 * @struct LibraryAnalyze
 * @brief Measure ReplayGain 2.0 gains for a library's tracks.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryAnalyze", "reanalyze": false, "library_id": 1}
 *
 * @param reanalyze Re-measure tracks that already carry gains (default false).
 * @param library_id Restrict to one library; omitted = every track.
 * @return AnalyzeReport object with the pass counters.
 * @details Decodes each track's audio, so the command carries the LongRunning
 * transport policy. The pass is explicit: scans and playback never trigger it.
 */
struct LibraryAnalyze final {
    /**
     * @brief Re-measure tracks that already carry gains.
     */
    bool reanalyze{false};
    /**
     * @brief Restrict to one library; omitted = every track.
     */
    std::optional<int64_t> library_id{};
};

/**
 * @struct LibrarySearch
 * @brief Search the library using full-text search.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibrarySearch", "query": "beatles", "limit": 50}
 *
 * @param query Search query string.
 * @param limit Maximum number of results to return.
 * @return Tracks object with vector of matching tracks.
 */
struct LibrarySearch final {
    /**
     * @brief Search query string.
     */
    std::string query{};
    /**
     * @brief Maximum number of results to return.
     */
    int limit{50};
};

/**
 * @struct LibraryStats
 * @brief Get library statistics, optionally with the top tracks.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryStats", "top_tracks": 10}
 *
 * @param top_tracks Omitted for the summary projection; a value (0 = totals only)
 * requests the detailed projection with that many top tracks.
 * @return `kanariv::types::LibraryStats` object with counts, totals, and
 * `top_tracks` engaged exactly when `top_tracks` was supplied.
 */
struct LibraryStats final {
    /**
     * @brief Number of top tracks by total plays; omitted or non-positive = totals only.
     */
    std::optional<int> top_tracks{};
    /**
     * @brief Number of top albums by total plays; omitted or non-positive = not requested.
     */
    std::optional<int> top_albums{};
    /**
     * @brief Number of top genres by total plays; omitted or non-positive = not requested.
     */
    std::optional<int> top_genres{};
    /**
     * @brief Number of top artists by total plays; omitted or non-positive = not requested.
     * @details Multi-artist tracks are split so each individual artist is counted separately.
     */
    std::optional<int> top_artists{};
    /**
     * @brief Optional Unix epoch milliseconds lower bound (`history.started_at >= since_ms`).
     * @details When set, top tracks/albums/genres/artists and total_play_time_ms are computed
     * over playback history within `[since_ms, now]` instead of all-time `tracks.play_count`.
     */
    std::optional<int64_t> since_ms{};
};

/**
 * @struct LibraryAdd
 * @brief Add a file or directory to the library with metadata extraction.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryAdd", "path": "/music/new.mp3", "recursive": false}
 *
 * @param path Path to audio file or directory.
 * @param recursive If true and path is a directory, scan recursively.
 * @return Empty (success with no data).
 */
struct LibraryAdd final {
    /**
     * @brief Path to audio file or directory.
     */
    std::string path{};
    /**
     * @brief If true and path is a directory, scan recursively.
     */
    bool recursive{false};
};

/**
 * @struct LibraryRemove
 * @brief Remove a track from the library by ID or path.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryRemove", "query": "123"}
 *
 * @param query TrackRow ID or path to remove.
 * @return Empty (success with no data).
 */
struct LibraryRemove final {
    /**
     * @brief TrackRow ID or path to remove.
     */
    std::string query{};
};

/**
 * @struct LibraryList
 * @brief List library tracks with optional filtering and pagination.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryList", "query": "rock", "limit": 20, "offset": 0, "sort":
 * "title", "order": "desc", "artist":
 * "Beatles", "album": "Abbey Road", "genre": "Rock"}
 *
 * @param query Optional search query.
 * @param limit Maximum results to return.
 * @param offset Offset for pagination.
 * @param artist Filter by artist.
 * @param album Filter by album.
 * @param genre Filter by genre.
 * @return Tracks object with vector of matching tracks.
 */
struct LibraryList final {
    /**
     * @brief Optional search query.
     */
    std::optional<std::string> query{};
    /**
     * @brief Maximum results to return.
     */
    int limit{50};
    /**
     * @brief Offset for pagination.
     */
    int offset{0};
    /**
     * @brief Sort field: id, title, artist, album, year, rating, play_count,
     * duration, date_added. Empty = default (id).
     */
    std::string sort{};
    /**
     * @brief Sort direction: "asc" or "desc". Default: asc.
     */
    std::string order{};
    /**
     * @brief Filter by artist.
     */
    std::optional<std::string> artist{};
    /**
     * @brief Filter by album.
     */
    std::optional<std::string> album{};
    /**
     * @brief Filter by genre.
     */
    std::optional<std::string> genre{};
    /**
     * @brief Filter by user rating (0..5).
     */
    std::optional<int32_t> rating{};
};

/**
 * @struct LibraryMaintenance
 * @brief Library reconciliation report or prune missing rows.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryMaintenance", "action": "report", "dry_run": true}
 *
 * @param action "report" (default) lists missing/duplicate tracks, "prune" deletes missing rows.
 * @param dry_run When true (default), report planned actions without changing the database.
 * @param library_id Library id to inspect (default: 1).
 * @return LibraryMaintenanceReport object or Empty on prune success.
 */
struct LibraryMaintenance final {
    /**
     * @brief Maintenance action: "report" or "prune".
     */
    std::string action{"report"};
    /**
     * @brief Report planned actions without changing the database (default true).
     */
    bool dry_run{true};
    /**
     * @brief Library id to inspect (default: 1).
     */
    int64_t library_id{kanariv::types::defaultLibraryId};
};

} // namespace kanariv::ipc

// ---- tag ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Tag Commands
// ---------------------------------------------------------------------------

/**
 * @struct TagEdit
 * @brief Edit a metadata tag for a track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TagEdit", "id": 123, "field": "artist", "value": "New Artist"}
 *
 * @param id TrackRow ID.
 * @param field Tag field name (e.g., "title", "artist", "album", "genre", "year", "track_number",
 * "disc_number", "album_artist").
 * @param value New value for the tag.
 * @return Empty (success with no data).
 */
struct TagEdit final {
    /**
     * @brief TrackRow ID.
     */
    int64_t id{0};
    /**
     * @brief Tag field name (e.g., "title", "artist", "album", "genre", "year",
     * "track_number", "disc_number", "album_artist").
     */
    std::string field{};
    /**
     * @brief New value for the tag.
     */
    std::string value{};
};

/**
 * @struct TagGet
 * @brief Get metadata for a track, optionally including cover art.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TagGet", "id": 123}
 *
 * @param id TrackRow ID.
 * @param cover When true, include base64-encoded cover art and MIME type.
 * @return SingleTrack object with full track metadata; cover_mime and
 *   cover_data populated when cover=true and cover art is available.
 */
struct TagGet final {
    /**
     * @brief TrackRow ID. Mutually exclusive with `path`.
     */
    std::optional<int64_t> id{};
    /**
     * @brief File path to look up the track by. Mutually exclusive with `id`.
     */
    std::optional<std::string> path{};
    /**
     * @brief When true, include cover art (base64-encoded) and MIME type.
     * Reads the file at track.cover_art_path.
     */
    bool cover{false};
    /**
     * @brief When true, daemon may return cover art in a binary frame instead of base64 JSON.
     */
    bool binary{false};
};

/**
 * @struct TagBatchEditEntry
 * @brief A single tag assignment within a batch edit.
 * @ingroup kanariv_ipc
 *
 * Either `id` or `path` must be set to identify the track.
 *
 * @json_example {"id": 123, "field": "artist", "value": "New Artist"}
 *
 * @param id TrackRow id (optional if path is given).
 * @param path File path to identify the track (optional if id is given).
 * @param field Tag field name (title, artist, album, album_artist, genre,
 *   year, track_number, disc_number).
 * @param value New value for the tag.
 */
struct TagBatchEditEntry final {
    /// Track ID to edit (optional if @p path is given).
    std::optional<int64_t> id{};
    /// File path to identify the track (optional if @p id is given).
    std::optional<std::string> path{};
    /// Tag field name (title, artist, album, album_artist, genre, year, track_number, disc_number).
    std::string field{};
    /// New value for the tag field.
    std::string value{};
};

/**
 * @struct TagBatchEdit
 * @brief Batch-edit multiple tag fields across one or more tracks.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TagBatchEdit", "entries": [{"id": 1, "field": "artist", "value": "A"}]}
 *
 * @param entries One or more tag assignments to apply.
 * @param dry_run When true, validate and report what would change without
 *   writing any file or DB row.
 * @return TagBatchEditResult with per-entry success/failure.
 */
struct TagBatchEdit final {
    /// One or more tag assignments to apply.
    std::vector<TagBatchEditEntry> entries{};
    /// When true, validate and report changes without writing files or DB rows.
    bool dry_run{false};
};

} // namespace kanariv::ipc

// ---- config ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Config Commands
// ---------------------------------------------------------------------------

/**
 * @struct ConfigGet
 * @brief Get a configuration value by key.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigGet", "key": "volume"}
 *
 * @param key Configuration key.
 * @return ConfigValue object with key and value.
 */
struct ConfigGet final {
    /**
     * @brief Configuration key.
     */
    std::string key{};
};

/**
 * @struct ConfigSet
 * @brief Set a configuration value.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigSet", "key": "volume", "value": "0.8"}
 *
 * @param key Configuration key.
 * @param value Configuration value (JSON-encoded if complex type).
 * @return Empty (success with no data).
 */
struct ConfigSet final {
    /**
     * @brief Configuration key.
     */
    std::string key{};
    /**
     * @brief Configuration value (JSON-encoded if complex type).
     */
    std::string value{};
};

/**
 * @struct ConfigList
 * @brief List all configuration values.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigList"}
 *
 * @return ConfigValues object with vector of key-value pairs.
 */
struct ConfigList final {};

/**
 * @struct ConfigExport
 * @brief Export configuration to a file.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigExport", "path": "/tmp/config.json"}
 *
 * @param path Output file path.
 * @return Empty (success with no data).
 */
struct ConfigExport final {
    /**
     * @brief Output file path.
     */
    std::string path{};
};

/**
 * @struct ConfigImport
 * @brief Import configuration from a file.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigImport", "path": "/tmp/config.json"}
 *
 * @param path Input file path.
 * @return Empty (success with no data).
 */
struct ConfigImport final {
    /**
     * @brief Input file path.
     */
    std::string path{};
};

/**
 * @struct ConfigReset
 * @brief Reset a specific config key or all configuration to defaults.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "ConfigReset", "key": "volume"}
 *
 * @param key Key to reset. If omitted, resets all configuration.
 * @return Empty (success with no data).
 */
struct ConfigReset final {
    /**
     * @brief Key to reset. If omitted, resets all configuration.
     */
    std::optional<std::string> key{};
};

} // namespace kanariv::ipc

// ---- history ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// History Commands
// ---------------------------------------------------------------------------

/**
 * @struct HistoryList
 * @brief List playback history entries.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "HistoryList", "limit": 50}
 *
 * @param limit Maximum number of entries to return. If omitted, returns 50.
 * @return History object with vector of history entries.
 */
struct HistoryList final {
    /**
     * @brief Maximum number of entries to return. If omitted, returns 50.
     */
    std::optional<int> limit{};
};

/**
 * @struct HistoryClear
 * @brief Clear all playback history.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "HistoryClear"}
 *
 * @return Empty (success with no data).
 */
struct HistoryClear final {};

} // namespace kanariv::ipc

// ---- bookmark ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Bookmark Commands
// ---------------------------------------------------------------------------

/**
 * @struct BookmarkList
 * @brief List bookmarks for a track (default: current track).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "BookmarkList", "track_id": 123}
 *
 * @param track_id TrackRow id. If omitted, uses the current/persisted track.
 * @return Bookmarks object.
 */
struct BookmarkList final {
    /**
     * @brief TrackRow id. If omitted, uses the current/persisted track.
     */
    std::optional<int64_t> track_id{};
};

/**
 * @struct BookmarkAdd
 * @brief Add a bookmark to a track (default: current track).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "BookmarkAdd", "position_ms": 1234, "note": "intro", "track_id": 123}
 *
 * @param position_ms Position in milliseconds.
 * @param note Optional note.
 * @param track_id TrackRow id. If omitted, uses the current/persisted track.
 * @return Empty (success with no data).
 */
struct BookmarkAdd final {
    /**
     * @brief Position in milliseconds.
     */
    int64_t position_ms{};
    /**
     * @brief Optional note.
     */
    std::string note{};
    /**
     * @brief TrackRow id. If omitted, uses the current/persisted track.
     */
    std::optional<int64_t> track_id{};
};

/**
 * @struct BookmarkRemove
 * @brief Remove a bookmark by id.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "BookmarkRemove", "id": 7}
 *
 * @param id Bookmark id.
 * @return Empty (success with no data).
 */
struct BookmarkRemove final {
    /**
     * @brief Bookmark id.
     */
    int64_t id{};
};

/**
 * @struct BookmarkGoto
 * @brief Play the bookmarked track and seek to its position.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "BookmarkGoto", "id": 7}
 *
 * @param id Bookmark id.
 * @return Status after the seek.
 */
struct BookmarkGoto final {
    /**
     * @brief Bookmark id.
     */
    int64_t id{};
};

} // namespace kanariv::ipc

// ---- lyrics ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Lyrics Commands
// ---------------------------------------------------------------------------

/**
 * @struct LyricsGet
 * @brief Get lyrics for a track (default: current track).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LyricsGet", "track_id": 123}
 *
 * @param track_id TrackRow id. If omitted, uses the current/persisted track.
 * @return Lyrics result.
 */
struct LyricsGet final {
    /**
     * @brief TrackRow id. If omitted, uses the current/persisted track.
     */
    std::optional<int64_t> track_id{};
};

/**
 * @struct LyricsSet
 * @brief Set (upsert) lyrics for a track (default: current track).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LyricsSet", "track_id": 123, "lrc_text": "[00:12.34]Hello world",
 * "is_synced": true, "source": "import"}
 *
 * @param lrc_text Lyrics text (LRC format when synced).
 * @param is_synced True when lrc_text contains time-coded lines.
 * @param source Provenance label (e.g. "local", "import").
 * @param track_id TrackRow id. If omitted, uses the current/persisted track.
 * @return Empty (success with no data).
 */
struct LyricsSet final {
    /**
     * @brief Lyrics text (LRC format when synced).
     */
    std::string lrc_text{};
    /**
     * @brief True when lrc_text contains time-coded lines.
     */
    bool is_synced{false};
    /**
     * @brief Provenance label (e.g. "local", "import").
     */
    std::string source{};
    /**
     * @brief TrackRow id. If omitted, uses the current/persisted track.
     */
    std::optional<int64_t> track_id{};
};

/**
 * @struct LyricsRemove
 * @brief Remove lyrics for a track (default: current track).
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LyricsRemove", "track_id": 123}
 *
 * @param track_id TrackRow id. If omitted, uses the current/persisted track.
 * @return Empty (success with no data).
 */
struct LyricsRemove final {
    /**
     * @brief TrackRow id. If omitted, uses the current/persisted track.
     */
    std::optional<int64_t> track_id{};
};

} // namespace kanariv::ipc

// ---- device ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Device Commands
// ---------------------------------------------------------------------------

/**
 * @struct DeviceList
 * @brief List available audio output devices.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "DeviceList"}
 *
 * @return Devices object with vector of device information.
 */
struct DeviceList final {};

/**
 * @struct DeviceSet
 * @brief Set the active audio output device.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "DeviceSet", "id": "alsa:68773a"}
 *
 * @param id Device reference: an opaque id from DeviceList, an exact device
 * name, or a legacy numeric enumeration index.
 * @return Empty (success with no data).
 * @details Persists the resolved stable id and its display name; loudspeaker
 * playback falls back to the system default when neither resolves.
 */
struct DeviceSet final {
    /**
     * @brief Device id (or name, or legacy index) to set as active.
     */
    std::string id{};
};

/**
 * @struct DeviceTest
 * @brief Check an audio output device is available.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "DeviceTest", "id": "alsa:68773a"}
 *
 * @param id Device reference to check. If omitted, checks the configured
 * device (or the default one when none is configured).
 * @return Empty (success with no data).
 * @details Enumeration-only: verifies the reference resolves against the
 * listed devices. Emits no sound.
 */
struct DeviceTest final {
    /**
     * @brief Device reference to check. If omitted, checks the configured device.
     */
    std::optional<std::string> id{};
    /**
     * @brief Play an audible test tone instead of enumeration-only check.
     */
    bool tone{false};
};

} // namespace kanariv::ipc

// ---- system ----

namespace kanariv::ipc {

// ---------------------------------------------------------------------------
// Info and Utility Commands
// ---------------------------------------------------------------------------

/**
 * @struct Info
 * @brief Get detailed information about the currently playing track.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Info"}
 *
 * @return TrackInfo object with track metadata and play statistics.
 */
struct Info final {};

/**
 * @struct Shutdown
 * @brief Request the service daemon to shut down.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Shutdown"}
 *
 * @return Empty (success with no data).
 */
struct Shutdown final {};

/**
 * @struct Preview
 * @brief Preview an audio file non-blockingly without adding it to a queue, or stop an active
 * preview.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "Preview", "file": "/music/song.mp3"}
 *
 * @param file Path to audio file (required unless @p stop is true).
 * @param stop If true, stop any active preview playback without starting a new one.
 * @return Empty (success with no data).
 */
struct Preview final {
    /**
     * @brief Path to audio file.
     */
    std::string file{};
    /**
     * @brief Stop active preview playback when true.
     */
    bool stop{false};
    /**
     * @brief Optional seek target in seconds for an active preview clip.
     */
    std::optional<double> seek_sec{};
};

/**
 * @struct TagSetCover
 * @brief Embed or clear front-cover artwork inside an audio file's metadata tags.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "TagSetCover", "id": 12, "image_path": "/tmp/cover.jpg"}
 */
struct TagSetCover final {
    /// Track ID (optional if @p path is provided).
    std::optional<int64_t> id{};
    /// Audio file path (optional if @p id is provided).
    std::optional<std::string> path{};
    /// Path to JPEG/PNG/WebP image file, or empty to remove embedded front cover.
    std::string image_path{};
};

/**
 * @struct LibraryExport
 * @brief Export the full library catalog (libraries, tracks, playlists) to a JSON file.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryExport", "path": "/backup/library.json"}
 */
struct LibraryExport final {
    std::string path{};
};

/**
 * @struct LibraryImport
 * @brief Import library catalog entries from a JSON export file.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "LibraryImport", "path": "/backup/library.json"}
 */
struct LibraryImport final {
    std::string path{};
};

/**
 * @struct SpectrumReq
 * @brief Request real-time frequency spectrum bands for the active playback stream.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "SpectrumReq", "bands": 32}
 *
 * @return Spectrum result containing `active` flag and normalized `0..255` band levels.
 */
struct SpectrumReq final {
    /// Requested number of frequency bands.
    std::uint16_t bands{32};
    /// Optional DSP backend override (e.g. `cava`, `smart`, or `fft`).
    std::optional<std::string> backend{};
    /// When true, return compact binary band levels instead of JSON array.
    bool binary{false};
};

/**
 * @struct VisualizerFrameReq
 * @brief Request a synchronized spectrum + raw-PCM reactivity frame.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "VisualizerFrameReq", "bands": 32, "backend": "cava", "reactivity": "balanced"}
 *
 * @return VisualizerFrame containing `bands` from the chosen backend plus
 * raw-PCM transient punch and slow-gain energy signals.
 */
struct VisualizerFrameReq final {
    /// Requested number of frequency bands.
    std::uint16_t bands{32};
    /// Optional bar backend override (`cava` default, `smart`, or `fft`).
    std::optional<std::string> backend{};
    /// Optional reactivity preset (`calm`, `balanced` default, or `punchy`).
    std::optional<std::string> reactivity{};
    /// When true, return compact binary VisualizerFrame instead of JSON.
    bool binary{false};
};

/**
 * @struct AudioFeaturesReq
 * @brief Request real-time multi-feature audio analysis snapshot for the active stream.
 * @ingroup kanariv_ipc
 *
 * @json_example {"type": "AudioFeaturesReq"}
 *
 * @return AudioFeatures result containing bands, envelopes, HPSS split, onsets,
 * spectral descriptors, and beat/BPM estimate.
 */
struct AudioFeaturesReq final {};

/**
 * @struct DspGet
 * @brief Fetch current inline DSP settings (EQ, limiter, balance, mono, crossfeed).
 * @ingroup kanariv_ipc
 */
struct DspGet final {};

/**
 * @struct BuildInfoReq
 * @brief Fetch the daemon's C++ library/build metadata JSON.
 * @ingroup kanariv_ipc
 */
struct BuildInfoReq final {};

/**
 * @struct ParametricBandSpec
 * @brief Wire descriptor for a single parametric EQ filter band.
 * @ingroup kanariv_ipc
 */
struct ParametricBandSpec final {
    std::string type{"peaking"};
    double frequency_hz{1000.0};
    double q{0.7071067811865476};
    double gain_db{0.0};
    bool enabled{true};
};

/**
 * @struct DspSet
 * @brief Update and persist inline DSP settings.
 * @ingroup kanariv_ipc
 */
struct DspSet final {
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
    std::vector<ParametricBandSpec> parametric_bands{};
};

/**
 * @struct WaveformGet
 * @brief Compute (or fetch cached) downsampled waveform overview peaks for a track path.
 * @ingroup kanariv_ipc
 */
struct WaveformGet final {
    std::optional<std::string> path{};
    int buckets{64};
};

/**
 * @struct EqPresetList
 * @brief List all saved named equalizer presets.
 * @ingroup kanariv_ipc
 */
struct EqPresetList final {};

/**
 * @struct EqPresetSave
 * @brief Save or overwrite a named equalizer preset in SQLite `eq_presets`.
 * @ingroup kanariv_ipc
 */
struct EqPresetSave final {
    std::string name;
    std::string bands_json;
};

/**
 * @struct EqImportAutoEq
 * @brief Parse an AutoEQ / Equalizer APO ParametricEQ.txt profile, save as a preset, and optionally apply it.
 * @ingroup kanariv_ipc
 */
struct EqImportAutoEq final {
    std::string name;
    std::string text;
    bool apply_now{true};
};

struct FolderPrefsSet final {
    std::string path;
    std::optional<bool> remember_position{};
    std::optional<bool> excluded{};
};

struct FolderPrefsList final {};

struct TrackResumeSet final {
    int64_t track_id{0};
    int64_t position_ms{0};
};

struct LibraryDuplicates final {};

struct StatsRecap final {
    int64_t from_ms{0};
    int64_t to_ms{0};
    int32_t top_n{10};
};

struct LibraryFolderTree final {
    std::string parent_path{};
};

struct DeviceProfileList final {};

struct DeviceProfileSave final {
    kanariv::types::DeviceAudioProfile profile{};
};

struct DeviceProfileDelete final {
    std::string device_key{};
};

struct TagsFromFilename final {
    std::vector<int64_t> track_ids{};
    std::string pattern{};
    bool dry_run{true};
};

struct RenameFromTags final {
    std::vector<int64_t> track_ids{};
    std::string pattern{};
    bool dry_run{true};
};

struct AudioExport final {
    int64_t track_id{0};
    std::string output_path{};
    std::string format{"wav"}; ///< "wav", "flac", "aac", or "opus".
    int32_t bitrate_kbps{192};
    int64_t start_ms{0};
    int64_t end_ms{0};
    int32_t fade_in_ms{0};
    int32_t fade_out_ms{0};
};

/**
 * @struct EqPresetLoad
 * @brief Load a saved preset by name, apply it live, and persist it.
 * @ingroup kanariv_ipc
 */
struct EqPresetLoad final {
    std::string name;
};

/**
 * @struct EqPresetDelete
 * @brief Delete a saved equalizer preset by name.
 * @ingroup kanariv_ipc
 */
struct EqPresetDelete final {
    std::string name;
};

} // namespace kanariv::ipc

// ---- variant ----

namespace kanariv::ipc {

/**
 * @brief Variant type representing any valid CLI command.
 *
 * Used for JSON serialization/deserialization and type-safe dispatch.
 * All command structs are empty or contain only data members (no behavior).
 * @ingroup kanariv_ipc
 *
 * @see toJson for serialization
 * @see commandFromJson for deserialization
 * @see protocol.cppm for IPC framing
 * @par Ownership
 * The variant owns its active command payload and is safe to move between
 * request-building and transport code.
 */
using Command = std::variant<
    Play, Pause, Resume, Restart, Stop, Next, Prev, Seek, SeekBy, StatusReq, VolumeSet, QueueList,
    QueueQueues, QueueCreate, QueueDelete, PlayFiles, QueueSwitch, QueueAdd, QueueAddBatch,
    QueueRemove, QueueRemoveBatch, QueueMove, QueueClear, QueueShuffle, QueueRepeat, PlaylistList,
    PlaylistCreate, PlaylistAdd, PlaylistRemove, PlaylistReorder, PlaylistTracks, PlaylistLoad,
    PlaylistSave, PlaylistDelete, PlaylistRename, PlaylistExport, PlaylistImport, LibraryScan,
    LibraryAnalyze, LibrarySearch, LibraryStats, LibraryAdd, LibraryRemove, LibraryList, TagEdit,
    TagGet, ConfigGet, ConfigSet, ConfigList, ConfigExport, ConfigImport, ConfigReset, HistoryList,
    HistoryClear, BookmarkList, BookmarkAdd, BookmarkRemove, BookmarkGoto, LyricsGet, LyricsSet,
    LyricsRemove, Shutdown, Preview, DeviceList, DeviceSet, DeviceTest, Info, TrackRate,
    LibraryMaintenance, StatusWait, TagBatchEdit, SpectrumReq, VisualizerFrameReq, QueueJump,
    AudioFeaturesReq, DspGet, DspSet, EqPresetList, EqPresetSave, EqPresetLoad, EqPresetDelete,
    EqImportAutoEq,
    BuildInfoReq, WaveformGet, TagSetCover, LibraryExport, LibraryImport, AbRepeatSet,
    SleepTimerSet, FolderPrefsSet, FolderPrefsList, TrackResumeSet, LibraryDuplicates,
    StatsRecap, LibraryFolderTree, DeviceProfileList, DeviceProfileSave, DeviceProfileDelete,
    TagsFromFilename, RenameFromTags, AudioExport>;

// helper concepts
namespace detail {

template <typename T, typename Variant>
struct is_alternative : std::false_type {};

template <typename T, typename... Ts>
struct is_alternative<T, std::variant<Ts...>> : std::disjunction<std::is_same<T, Ts>...> {};

template <typename T>
inline constexpr bool is_alternative_v = is_alternative<T, Command>::value;

template <typename T>
concept is_command_alternative = is_alternative_v<T>;

} // namespace detail

/**
 * @brief Concept matching any valid command alternative type.
 *
 * Constrains template parameters to types that are part of the Command variant.
 * @ingroup kanariv_ipc
 */
template <typename T>
concept CommandAlternative = detail::is_alternative_v<T>;

/**
 * @brief Concept matching any valid command type (including cvref-qualified).
 *
 * Convenience concept that strips cvref qualifiers before checking CommandAlternative.
 * @ingroup kanariv_ipc
 */
template <typename T>
concept CommandType = CommandAlternative<std::remove_cvref_t<T>>;

} // namespace kanariv::ipc

// ---- policy ----

namespace kanariv::ipc {

/**
 * @enum TransportPolicy
 * @brief How long a client may wait for one command.
 * @ingroup kanariv_ipc
 */
enum class TransportPolicy : std::uint8_t {
    Interactive, ///< User-facing commands answered promptly.
    Batch,       ///< One request carrying bulk payloads (files, tracks, tags).
    LongRunning  ///< Tree walks and bulk maintenance that outlive a batch.
};

/// Deadline for TransportPolicy::Interactive: 2 s.
inline constexpr std::chrono::milliseconds interactiveDeadline{2000};

/// Deadline for TransportPolicy::Batch: 5 min.
inline constexpr std::chrono::milliseconds batchDeadline{5 * 60 * 1000};

/// Deadline for TransportPolicy::LongRunning: 30 min.
inline constexpr std::chrono::milliseconds longRunningDeadline{30 * 60 * 1000};

/**
 * @brief Deadline for a policy class.
 * @ingroup kanariv_ipc
 */
[[nodiscard]] constexpr std::chrono::milliseconds
transportDeadline(TransportPolicy policy) noexcept {
    switch (policy) {
    case TransportPolicy::Interactive:
        return interactiveDeadline;
    case TransportPolicy::Batch:
        return batchDeadline;
    case TransportPolicy::LongRunning:
        return longRunningDeadline;
    }
    return interactiveDeadline;
}

/**
 * @brief Policy attached to the command's schema row.
 * @ingroup kanariv_ipc
 * @details Commands not named in the table are Interactive. The table lives
 * with the wire schema, so the classification cannot drift from the command
 * set.
 */
[[nodiscard]] KANARIV_API TransportPolicy transportPolicyFor(const Command& cmd) noexcept;

} // namespace kanariv::ipc
