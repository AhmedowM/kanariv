#pragma once

/**
 * @file record.hpp
 * @brief Plain-data record types for the dependency-free `kanariv.types` layer.
 * @ingroup kanariv_types
 * @details Value structs shared across the db, engine, ipc and app layers:
 * TrackRow, Playlist, QueueItem, HistoryEntry, Bookmark, DeviceInfo, DeviceList,
 * TrackMetadata and LibraryStats. All are default-initialised aggregates; no
 * invariants beyond those documented per-field.
 */

#include <array>
#include <cstddef>
#include <cstdint>
#include <kanariv/types/wire.hpp>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::types {

/**
 * @brief Library created by the initial schema; owner of every default row.
 * @ingroup kanariv_types
 */
inline constexpr std::int64_t defaultLibraryId = 1;

/**
 * @brief Queue created by the initial schema; target of `queue_id == 0`.
 * @ingroup kanariv_types
 */
inline constexpr std::int64_t defaultQueueId = 1;

/**
 * @enum SourceKind
 * @brief Durable identity category for a track's bytes.
 * @ingroup kanariv_types
 *
 * This is deliberately separate from `kanariv::media::Transport`, which
 * describes a read transport (path or descriptor). A persisted source may be
 * an ordinary path, a host-issued stable identifier (for example an Android
 * document URI or MediaStore id), an app-private imported copy, or a source
 * whose permission was revoked. A host reopens external identities and hands
 * the media layer a descriptor; descriptors themselves are never persisted.
 */
enum class SourceKind : std::uint8_t {
    Path = 0,       ///< Ordinary filesystem path (legacy default).
    External = 1,   ///< Stable host-issued identifier, not a filesystem path.
    Imported = 2,   ///< App-private copy created by the host.
    Unavailable = 3 ///< Source is known but cannot currently be reopened.
};

/**
 * @struct SourceRef
 * @brief Persisted source identity and availability for a track.
 * @ingroup kanariv_types
 *
 * `key` is the stable identity used for deduplication:
 * - `path`: the filesystem path (normalized from TrackRow::path when empty).
 * - `external`: the host-issued document/media identifier.
 * - `imported`: the app-private path or host key for the imported copy.
 * - `unavailable`: the last known key, retained so the host can retry.
 *
 * Deduplication rule: `(kind, key)` identifies a source. `TrackRow::path` remains
 * the display/legacy path and must not be used to fake a content URI. Hosts
 * should call `normalizedSource()` before persistence or lookup so path rows
 * always carry an explicit key.
 */
struct SourceRef {
    SourceKind kind{SourceKind::Path}; ///< Durable identity category.
    std::string key;                   ///< Stable identity; empty only before normalization.
    std::string display_name;          ///< Optional user-facing name.
    bool available{true};              ///< False when the host cannot reopen the source.
};

/**
 * @brief Returns the stable serialized name of a source kind.
 * @ingroup kanariv_types
 * @param kind Source kind.
 * @return `"path"`, `"external"`, `"imported"`, or `"unavailable"`.
 */
[[nodiscard]] inline constexpr std::string_view sourceKindName(SourceKind kind) noexcept {
    switch (kind) {
    case SourceKind::Path:
        return "path";
    case SourceKind::External:
        return "external";
    case SourceKind::Imported:
        return "imported";
    case SourceKind::Unavailable:
        return "unavailable";
    }
    return "path";
}

/**
 * @brief Parses a source kind from its serialized name.
 * @ingroup kanariv_types
 * @param name Case-sensitive name produced by sourceKindName().
 * @return Parsed kind, or nullopt for an unknown name.
 */
[[nodiscard]] inline constexpr std::optional<SourceKind>
sourceKindFromName(std::string_view name) noexcept {
    if (name == "path")
        return SourceKind::Path;
    if (name == "external")
        return SourceKind::External;
    if (name == "imported")
        return SourceKind::Imported;
    if (name == "unavailable")
        return SourceKind::Unavailable;
    return std::nullopt;
}

/**
 * @brief Represents a single audio track row.
 * @ingroup kanariv_types
 * @details Maps 1:1 to the `tracks` table. `fingerprint` is a 32-byte
 * BLAKE3 digest; `library_id` defaults to 1 (the built-in default library).
 * Deletion is remove-and-forget: there is no soft-delete state.
 */
struct TrackRow {
    int64_t id{};                          ///< Row id (PK, 0 = not yet persisted).
    int64_t size{};                        ///< File size in bytes.
    int64_t mtime{};                       ///< Last write time (filesystem epoch).
    double duration{};                     ///< Duration in seconds.
    int64_t play_count{};                  ///< Number of plays.
    UnixMillis last_played{};              ///< Epoch milliseconds of the last play.
    UnixMillis date_added{};               ///< Epoch milliseconds when the row was inserted.
    UnixMillis last_scanned{};             ///< Epoch milliseconds of the last scan.
    int64_t library_id{defaultLibraryId};  ///< Owning library id (FK -> libraries.id).
    std::string path;                      ///< Absolute filesystem path (NOT NULL).
    std::string title;                     ///< Title tag.
    std::string artist;                    ///< Artist tag.
    std::string album;                     ///< Album tag.
    std::string album_artist;              ///< Album-artist tag.
    std::string genre;                     ///< Genre tag.
    std::string cover_art_path;            ///< Path to cover art file.
    uint32_t sample_rate{};                ///< Sample rate in Hz.
    uint32_t channels{};                   ///< Channel count.
    int32_t bitrate{};                     ///< Bitrate in bps.
    int32_t year{};                        ///< Year tag.
    int32_t track_num{};                   ///< TrackRow number within disc.
    int32_t disc_num{};                    ///< Disc number.
    int32_t rating{};                      ///< User rating (0..5).
    std::array<uint8_t, 32> fingerprint{}; ///< BLAKE3-256 content fingerprint (UNIQUE).
    bool dirty{false};                     ///< True if metadata needs re-scan.
    SourceRef source{};                    ///< Durable source identity (path by default).
    double replayGainTrack{};              ///< ReplayGain track gain in dB.
    double replayGainAlbum{};              ///< ReplayGain album gain in dB.
    int64_t resume_position_ms{0};         ///< Saved resume position in milliseconds.
    std::string cue_sheet_path{};          ///< Backing .cue sheet path (empty = regular file).
    int64_t cue_start_ms{0};               ///< Virtual CUE track start offset in ms.
    int64_t cue_end_ms{0};                 ///< Virtual CUE track end offset in ms (0 = EOF).
};

struct FolderPrefs {
    std::string path;
    bool remember_position{false};
    bool excluded{false};
};

struct DuplicateGroup {
    std::string key;
    std::vector<TrackRow> tracks;
    /// ReplayGain 2.0 track gain (dB); written by the library's analysis pass.
    /// 0 means "not analyzed" (a legitimate exactly-0 dB gain is re-measured).
    double replayGainTrack{};
    /// ReplayGain 2.0 album gain (dB); written by the library's analysis pass.
    /// 0 means "no album measurement"; playback falls back to `replayGainTrack`.
    double replayGainAlbum{};
};

/**
 * @brief Returns a persistence-ready source reference for a track.
 * @ingroup kanariv_types
 * @param t TrackRow whose `source` may leave the key empty.
 * @return Copy of `t.source`; for `SourceKind::Path` an empty key is filled
 *         from `t.path`. Other kinds are returned unchanged so callers can
 *         detect a missing host identifier.
 */
[[nodiscard]] inline SourceRef normalizedSource(const TrackRow& t) {
    SourceRef source = t.source;
    if (source.kind == SourceKind::Path && source.key.empty())
        source.key = t.path;
    if (source.display_name.empty() && source.kind == SourceKind::Path)
        source.display_name = t.path;
    return source;
}

/**
 * @brief Playlist row.
 * @ingroup kanariv_types
 * @details Maps to `playlists`. `type == 0` is a manual playlist,
 * non-zero values denote smart playlists whose `smart_query` holds
 * the filter expression.
 */
struct Playlist {
    int64_t id{};                         ///< Row id (PK).
    std::string name;                     ///< Display name (NOT NULL).
    int32_t type{};                       ///< Playlist type (0 = manual).
    std::string smart_query;              ///< Smart-playlist filter (empty for manual).
    UnixMillis created{};                 ///< Epoch milliseconds when created.
    UnixMillis modified{};                ///< Epoch milliseconds of the last modification.
    int64_t library_id{defaultLibraryId}; ///< Owning library id.
};

/**
 * @brief Single entry in a playback queue.
 * @ingroup kanariv_types
 * @details Maps to `queue`. The table enforces `UNIQUE(queue_id, position)`
 * as a safety net; the single-writer invariant is maintained by
 * `Database::dbMutex_`.
 */
struct QueueItem {
    int64_t id{};                     ///< Row id (PK).
    int64_t queue_id{defaultQueueId}; ///< Owning queue id (FK -> queues.id).
    int64_t track_id{};               ///< Referenced track id (FK -> tracks.id).
    /// Stored gap-based ordering value (UNIQUE per queue_id). Not a zero-based
    /// index: use the item's index in listQueueItems() for public APIs.
    int64_t position{};
    UnixMillis added{}; ///< Epoch milliseconds when enqueued.
};

/**
 * @brief Playback history entry.
 * @ingroup kanariv_types
 * @details First 7 fields map 1:1 to the `history` table row. The trailing
 * `title`/`artist`/`path`/`duration` are track snapshots populated only by
 * JOIN queries (`history` + `tracks`); they are empty on freshly marked
 * rows and ignored on insert. Single definition shared by db, engine
 * and service layers (the former `engine::HistoryEntry` duplicate is deleted).
 */
struct HistoryEntry {
    int64_t id{};                     ///< Row id (PK).
    int64_t track_id{};               ///< Played track id.
    UnixMillis started_at{};          ///< Epoch milliseconds when playback started.
    UnixMillis completed_at{};        ///< Epoch milliseconds at completion (0 if unfinished).
    int64_t position_ms{};            ///< Position reached in milliseconds.
    double completion_pct{};          ///< Completion percentage [0,100].
    int64_t queue_id{defaultQueueId}; ///< Queue context.
    std::string title{};              ///< TrackRow title snapshot (JOIN queries only).
    std::string artist{};             ///< TrackRow artist snapshot (JOIN queries only).
    std::string path{};               ///< TrackRow path snapshot (JOIN queries only).
    double duration{};                ///< TrackRow duration snapshot (JOIN queries only).
};

/**
 * @brief Bookmark / saved position.
 * @ingroup kanariv_types
 * @details Maps to `bookmarks`.
 */
struct Bookmark {
    int64_t id{};          ///< Row id (PK).
    int64_t track_id{};    ///< Bookmarked track id.
    int64_t position_ms{}; ///< Saved position in milliseconds.
    std::string note;      ///< Optional user note.
    UnixMillis created{};  ///< Epoch milliseconds when created.
};

/**
 * @brief Audio playback device information.
 * @ingroup kanariv_types
 * @details Canonical definition shared by the player enumeration and the IPC
 * `Devices` result.
 */
struct DeviceInfo {
    /**
     * @brief Opaque backend-qualified device id.
     * @details Stable across runs when the backend exposes a stable device
     * id, but may change after a backend or system change. Persist it
     * together with `name` so callers can fall back when it stops resolving.
     */
    std::string id;
    std::string name;      ///< Human-readable device name.
    bool isDefault{false}; ///< True if this is the system default device.
};

/**
 * @brief Container for enumerated audio devices.
 * @ingroup kanariv_types
 */
struct DeviceList {
    std::vector<DeviceInfo> devices; ///< Available playback devices.
};

/**
 * @brief Audio file metadata tags.
 * @ingroup kanariv_types
 * @details Canonical definition shared by metadata extraction, scanning and
 * the db layer. Values mirror the decoded stream/tag data.
 */
struct TrackMetadata {
    std::string title;        ///< Title tag.
    std::string artist;       ///< Artist tag.
    std::string album;        ///< Album tag.
    std::string album_artist; ///< Album-artist tag.
    std::string genre;        ///< Genre tag.
    int year = 0;             ///< Year tag.
    int track_num = 0;        ///< TrackRow number within disc.
    int disc_num = 0;         ///< Disc number.
    double duration = 0;      ///< Duration in seconds.
    int sample_rate = 0;      ///< Sample rate in Hz.
    int channels = 0;         ///< Channel count.
    int bitrate = 0;          ///< Bitrate in bps.
};

/**
 * @brief Top entity entry for listening reports (artist/album/genre).
 * @ingroup kanariv_types
 * @details `name` is the entity name; `track_count` is how many distinct
 * tracks reference it; `total_plays` is the sum of play_count across those
 * tracks. For artists, multi-artist tracks are split so each individual
 * artist gets credited with the full play_count.
 */
struct TopEntity {
    std::string name{};          ///< Entity name (artist / album / genre).
    std::size_t track_count{0};  ///< Number of distinct tracks referencing it.
    std::int64_t total_plays{0}; ///< Sum of play_count across those tracks.
};

/**
 * @brief Library statistics with always-computed totals and optional top-N history.
 * @ingroup kanariv_types
 * @details Canonical stats shape for `Database::libraryStats()` and the IPC
 * `LibraryStats` result. Totals are always populated; `top_tracks` is engaged
 * only when the caller asked for the top-N list, and an engaged empty vector
 * means "totals only" (top_tracks == 0). `queues` counts queue items.
 */
struct LibraryStats {
    std::size_t tracks{0};              ///< Total live tracks.
    std::size_t queues{0};              ///< Total queue items.
    std::size_t playlists{0};           ///< Total playlists.
    std::int64_t total_duration_ms{0};  ///< Sum of durations (ms).
    std::int64_t total_play_time_ms{0}; ///< Sum of play_count * duration (ms).
    /// Top tracks by total plays (play_count DESC); nullopt when not requested.
    std::optional<std::vector<TrackRow>> top_tracks{};
    /// Top albums by total plays; nullopt when not requested.
    std::optional<std::vector<TopEntity>> top_albums{};
    /// Top genres by total plays; nullopt when not requested.
    std::optional<std::vector<TopEntity>> top_genres{};
    /// Top artists by total plays; nullopt when not requested.
    /// Multi-artist tracks are split so each individual artist is counted.
    std::optional<std::vector<TopEntity>> top_artists{};
};

/**
 * @brief Synced or plain-text lyrics for a track.
 * @ingroup kanariv_types
 * @details Maps 1:1 to the `lyrics` table. `lrc_text` holds the raw
 *  `.lrc` content (timed lines when `is_synced` is true, plain text when
 *  false). `source` names where the lyrics came from (e.g. "local",
 *  "musixmatch", "manual").
 */
struct Lyrics {
    int64_t id{};            ///< Row id (PK).
    int64_t track_id{};      ///< Owning track id.
    std::string lrc_text;    ///< Lyrics text (LRC format when synced).
    bool is_synced{false};   ///< True when lrc_text contains time-coded lines.
    std::string source;      ///< Provenance: "local", "import", etc.
    UnixMillis fetched_at{}; ///< Epoch milliseconds when the lyrics were stored.
};

/**
 * @brief Daily listening time bucket for on-device calendar heatmaps.
 * @ingroup kanariv_types
 */
struct DailyListeningBucket {
    int64_t day_epoch_ms{0}; ///< UTC midnight epoch milliseconds for the day.
    int64_t listen_ms{0};    ///< Total milliseconds listened on this day.
    int32_t play_count{0};   ///< Number of history play entries on this day.
};

/**
 * @brief On-device listening recap summary (daily heatmap, streaks, top entities).
 * @ingroup kanariv_types
 */
struct ListeningRecap {
    int64_t from_ms{0};
    int64_t to_ms{0};
    int64_t total_listen_ms{0};
    int32_t total_plays{0};
    int32_t unique_tracks{0};
    int32_t unique_artists{0};
    int32_t current_streak_days{0};
    int32_t longest_streak_days{0};
    int32_t peak_hour{0}; ///< 0..23 UTC hour with highest play count.
    std::vector<DailyListeningBucket> daily{};
    std::vector<TopEntity> top_artists{};
    std::vector<TopEntity> top_albums{};
    std::vector<TopEntity> top_genres{};
    std::vector<TrackRow> top_tracks{};
};

/**
 * @brief Hierarchical folder node returned by `Storage::listFolderTree()`.
 * @ingroup kanariv_types
 */
struct FolderEntry {
    std::string path{};
    std::string name{};
    int32_t track_count{0};
    int32_t subfolder_count{0};
    bool excluded{false};
    bool remember_position{false};
};

/**
 * @brief Folder tree view: child folders + direct child tracks under a parent directory.
 * @ingroup kanariv_types
 */
struct FolderTree {
    std::string parent_path{};
    std::vector<FolderEntry> folders{};
    std::vector<TrackRow> tracks{};
};

/**
 * @brief Saved per-output-device audio & EQ auto-profile (`device_profiles` table).
 * @ingroup kanariv_types
 */
struct DeviceAudioProfile {
    std::string device_key{};
    std::string display_name{};
    std::string eq_preset{};
    double preamp_db{0.0};
    int32_t crossfeed_preset{0};
    float volume{-1.0f}; ///< -1.0 = do not override volume; [0.0..1.0] = apply on connect.
    bool auto_apply{true};
};

} // namespace kanariv::types
