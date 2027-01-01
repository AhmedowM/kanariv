//! The write half of `src/ipc/result_json.cpp`: a typed [`Reply`] to the exact
//! `result` object the C++ daemon puts on the wire.
//!
//! Key order is not cosmetic here. The C++ builds an ordered JSON object and
//! dumps it compact, so a client that compares reply bytes -- or a user who
//! diffs two transcripts -- sees insertion order. Every function below follows
//! one branch of `toJson(const Result&)` line for line, and the tests in
//! `tests/serialize.rs` assert the whole object as a single string so a
//! reordered key fails.
//!
//! Two spelling rules repeat throughout:
//! * An `f32` volume is widened to `f64` before it is stored, because that is
//!   what the C++ JSON number variant does to a `float`. `0.8f32` therefore
//!   dumps as `0.800000011920929`, not `0.8`.
//! * Empty companion strings are omitted (`transition`, `detail`,
//!   `cover_mime`, `cover_data`), while payload strings the client prints stay
//!   present as `""`.

use serde_json::{json, Map, Value};

use crate::model::{
    Bookmark, ConfigValue, DeviceInfo, HistoryEntry, LibraryStats, Lyrics, Playlist, QueueEntry,
    SourceRef, TagBatchEditEntryResult, TopEntity, Track,
};
use crate::reply::{QueueAddItem, QueueRemoveItem, Reply, Status};

fn object() -> Map<String, Value> {
    Map::new()
}

/// `toJson(const Result&)`.
///
/// [`Reply::Other`] has no typed content to rebuild, so it returns `None`: a
/// daemon must answer with a kind it actually produced rather than invent one.
// One arm per result kind, like `toJson`: splitting the match to satisfy the
// line budget would scatter the wire order across helpers, which is the one
// property this file has to keep legible.
#[allow(clippy::too_many_lines)]
#[must_use]
pub fn result(reply: &Reply) -> Option<Value> {
    match reply {
        Reply::Status(status) => Some(status_json(status)),
        Reply::QueueTracks(tracks) => Some(list("QueueTracks", "tracks", tracks, track_json)),
        Reply::QueueAddReport { items } => {
            let mut body = object();
            body.insert("type".to_string(), json!("QueueAddReport"));
            body.insert(
                "items".to_string(),
                Value::Array(items.iter().map(queue_add_json).collect()),
            );
            Some(Value::Object(body))
        }
        Reply::QueueRemoveReport { items } => {
            let mut body = object();
            body.insert("type".to_string(), json!("QueueRemoveReport"));
            body.insert(
                "items".to_string(),
                Value::Array(items.iter().map(queue_remove_json).collect()),
            );
            Some(Value::Object(body))
        }
        Reply::Queues(queues) => Some(list("Queues", "queues", queues, queue_entry_json)),
        Reply::QueueCreated { id, name } => {
            let mut body = object();
            body.insert("type".to_string(), json!("QueueCreated"));
            body.insert("id".to_string(), json!(id));
            body.insert("name".to_string(), json!(name));
            Some(Value::Object(body))
        }
        Reply::PlaylistLoaded { queue_id, status } => {
            let mut body = object();
            body.insert("type".to_string(), json!("PlaylistLoaded"));
            body.insert("queue_id".to_string(), json!(queue_id));
            // `toJson(Result{v.status})`, so the nested object keeps its own tag.
            body.insert("status".to_string(), status_json(status));
            Some(Value::Object(body))
        }
        Reply::VolumeInfo { vol, muted } => {
            let mut body = object();
            body.insert("type".to_string(), json!("VolumeInfo"));
            body.insert("vol".to_string(), json!(f64::from(*vol)));
            body.insert("muted".to_string(), json!(muted));
            Some(Value::Object(body))
        }
        Reply::LibraryStats(stats) => Some(library_stats_json(stats)),
        Reply::Tracks(tracks) => Some(list("Tracks", "tracks", tracks, track_json)),
        Reply::SearchResults { query, tracks } => {
            let mut body = object();
            body.insert("type".to_string(), json!("SearchResults"));
            body.insert("query".to_string(), json!(query));
            body.insert(
                "tracks".to_string(),
                Value::Array(tracks.iter().map(track_json).collect()),
            );
            Some(Value::Object(body))
        }
        Reply::ScanReport { added } => {
            let mut body = object();
            body.insert("type".to_string(), json!("ScanReport"));
            body.insert("added".to_string(), json!(added));
            Some(Value::Object(body))
        }
        Reply::AnalyzeReport {
            tracks,
            analyzed,
            failed,
            skipped,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("AnalyzeReport"));
            body.insert("tracks".to_string(), json!(tracks));
            body.insert("analyzed".to_string(), json!(analyzed));
            body.insert("failed".to_string(), json!(failed));
            body.insert("skipped".to_string(), json!(skipped));
            Some(Value::Object(body))
        }
        Reply::Playlists(playlists) => {
            Some(list("Playlists", "playlists", playlists, playlist_json))
        }
        Reply::PlaylistData { tracks, format } => {
            let mut body = object();
            body.insert("type".to_string(), json!("PlaylistData"));
            // Tracks before format, unlike every other two-key report.
            body.insert(
                "tracks".to_string(),
                Value::Array(tracks.iter().map(track_json).collect()),
            );
            body.insert("format".to_string(), json!(format));
            Some(Value::Object(body))
        }
        Reply::PlaylistCreated { id, name } => {
            let mut body = object();
            body.insert("type".to_string(), json!("PlaylistCreated"));
            body.insert("id".to_string(), json!(id));
            body.insert("name".to_string(), json!(name));
            Some(Value::Object(body))
        }
        Reply::PlaylistImportReport {
            pid,
            name,
            tracks,
            matched,
            skipped,
            duplicates,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("PlaylistImportReport"));
            body.insert("pid".to_string(), json!(pid));
            body.insert("name".to_string(), json!(name));
            body.insert(
                "tracks".to_string(),
                Value::Array(tracks.iter().map(track_json).collect()),
            );
            body.insert("matched".to_string(), json!(matched));
            body.insert("skipped".to_string(), json!(skipped));
            body.insert("duplicates".to_string(), json!(duplicates));
            Some(Value::Object(body))
        }
        Reply::LibraryMaintenanceReport {
            tracks_checked,
            missing_tracks,
            duplicate_groups,
            duplicate_tracks,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("LibraryMaintenanceReport"));
            body.insert("tracks_checked".to_string(), json!(tracks_checked));
            body.insert(
                "missing_tracks".to_string(),
                Value::Array(missing_tracks.iter().map(track_json).collect()),
            );
            body.insert("duplicate_groups".to_string(), json!(duplicate_groups));
            body.insert("duplicate_tracks".to_string(), json!(duplicate_tracks));
            Some(Value::Object(body))
        }
        Reply::ConfigValue(value) => Some(config_value_json("ConfigValue", value)),
        Reply::ConfigValues(values) => Some(list("ConfigValues", "values", values, |value| {
            config_json(value)
        })),
        Reply::SingleTrack {
            track,
            cover_mime,
            cover_data,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("SingleTrack"));
            body.insert("track".to_string(), track_json(track));
            if cover_mime.as_ref().is_some_and(|mime| !mime.is_empty()) {
                body.insert("cover_mime".to_string(), json!(cover_mime));
            }
            if cover_data.as_ref().is_some_and(|data| !data.is_empty()) {
                body.insert("cover_data".to_string(), json!(cover_data));
            }
            Some(Value::Object(body))
        }
        Reply::TrackInfo {
            track,
            play_count,
            last_played,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("TrackInfo"));
            body.insert("track".to_string(), track_json(track));
            body.insert("play_count".to_string(), json!(play_count));
            body.insert("last_played".to_string(), json!(last_played));
            Some(Value::Object(body))
        }
        Reply::HistoryEntry(entry) => {
            let mut body = object();
            body.insert("type".to_string(), json!("HistoryEntry"));
            for (key, value) in history_entry_json(entry) {
                body.insert(key, value);
            }
            Some(Value::Object(body))
        }
        Reply::History(entries) => Some(list("History", "entries", entries, |entry| {
            Value::Object(history_entry_json(entry))
        })),
        Reply::Bookmarks(entries) => Some(list("Bookmarks", "entries", entries, bookmark_json)),
        Reply::Lyrics(lyrics) => Some(lyrics_json(lyrics)),
        Reply::TagBatchEditResult {
            succeeded,
            failed,
            results,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("TagBatchEditResult"));
            body.insert("succeeded".to_string(), json!(succeeded));
            body.insert("failed".to_string(), json!(failed));
            body.insert(
                "results".to_string(),
                Value::Array(results.iter().map(tag_entry_json).collect()),
            );
            Some(Value::Object(body))
        }
        Reply::Devices(devices) => Some(list("Devices", "devices", devices, device_json)),
        Reply::Spectrum { active, bands } => {
            let mut body = object();
            body.insert("type".to_string(), json!("Spectrum"));
            body.insert("active".to_string(), json!(active));
            body.insert("bands".to_string(), json!(bands));
            Some(Value::Object(body))
        }
        Reply::VisualizerFrame {
            active,
            bands,
            bass_energy,
            bass_punch,
            mid_punch,
            high_energy,
            overall_energy,
            backend,
            reactivity,
        } => {
            let mut body = object();
            body.insert("type".to_string(), json!("VisualizerFrame"));
            body.insert("active".to_string(), json!(active));
            body.insert("bands".to_string(), json!(bands));
            body.insert("bass_energy".to_string(), json!(bass_energy));
            body.insert("bass_punch".to_string(), json!(bass_punch));
            body.insert("mid_punch".to_string(), json!(mid_punch));
            body.insert("high_energy".to_string(), json!(high_energy));
            body.insert("overall_energy".to_string(), json!(overall_energy));
            body.insert("backend".to_string(), json!(backend));
            body.insert("reactivity".to_string(), json!(reactivity));
            Some(Value::Object(body))
        }
        Reply::AudioFeatures(features) => {
            let mut value = serde_json::to_value(features).unwrap_or_else(|_| json!({}));
            if let Value::Object(ref mut map) = value {
                map.insert("type".to_string(), json!("AudioFeatures"));
            }
            Some(value)
        }
        Reply::DspSettings(settings) => {
            let mut value = serde_json::to_value(settings).unwrap_or_else(|_| json!({}));
            if let Value::Object(ref mut map) = value {
                map.insert("type".to_string(), json!("DspSettings"));
            }
            Some(value)
        }
        Reply::EqPresets(presets) => Some(json!({ "type": "EqPresets", "presets": presets })),
        Reply::BuildInfo(json) => Some(json!({ "type": "BuildInfo", "json": json })),
        Reply::WaveformData(wf) => {
            let mut value = serde_json::to_value(wf).unwrap_or_else(|_| json!({}));
            if let Value::Object(ref mut map) = value {
                map.insert("type".to_string(), json!("WaveformData"));
            }
            Some(value)
        }
        Reply::FolderPrefsResult(data) => {
            let mut value = serde_json::to_value(data).unwrap_or_else(|_| json!({}));
            if let Value::Object(ref mut map) = value {
                map.insert("type".to_string(), json!("FolderPrefsResult"));
            }
            Some(value)
        }
        Reply::DuplicatesResult(data) => {
            let mut value = serde_json::to_value(data).unwrap_or_else(|_| json!({}));
            if let Value::Object(ref mut map) = value {
                map.insert("type".to_string(), json!("DuplicatesResult"));
            }
            Some(value)
        }
        Reply::ListeningRecapResult(data) => {
            let mut value = serde_json::to_value(data).unwrap_or_else(|_| json!({}));
            if let Value::Object(ref mut map) = value {
                map.insert("type".to_string(), json!("ListeningRecapResult"));
            }
            Some(value)
        }
        Reply::Empty => Some(json!({"type": "Empty"})),
        Reply::Other => None,
    }
}

/// `ipc::toJson(const Status&)`.
#[must_use]
pub fn status_json(status: &Status) -> Value {
    let mut body = object();
    body.insert("type".to_string(), json!("Status"));
    body.insert("state".to_string(), json!(status.state.as_str()));
    body.insert("state_value".to_string(), json!(status.state.as_value()));
    body.insert("pos".to_string(), json!(status.pos));
    body.insert("dur".to_string(), json!(status.dur));
    body.insert("vol".to_string(), json!(f64::from(status.vol)));
    body.insert("muted".to_string(), json!(status.muted));
    body.insert("shuffle".to_string(), json!(status.shuffle));
    body.insert("repeat".to_string(), json!(status.repeat.as_str()));
    body.insert("repeat_value".to_string(), json!(status.repeat.as_value()));
    body.insert("track_id".to_string(), json!(status.track_id));
    body.insert("title".to_string(), json!(&status.title));
    body.insert("artist".to_string(), json!(&status.artist));
    body.insert("path".to_string(), json!(&status.path));
    body.insert("q_size".to_string(), json!(status.q_size));
    body.insert("q_idx".to_string(), json!(status.q_idx));
    body.insert("version".to_string(), json!(&status.version));
    if !status.transition.is_empty() {
        body.insert("transition".to_string(), json!(&status.transition));
    }
    if status.preview_active {
        body.insert("preview_active".to_string(), json!(true));
        body.insert("preview_pos".to_string(), json!(status.preview_pos));
        body.insert("preview_dur".to_string(), json!(status.preview_dur));
        if !status.preview_file.is_empty() {
            body.insert("preview_file".to_string(), json!(&status.preview_file));
        }
    }
    Value::Object(body)
}

/// `utils::trackToJson`, reused by every kind that carries a track.
#[must_use]
pub fn track_json(track: &Track) -> Value {
    let mut body = object();
    body.insert("id".to_string(), json!(track.id));
    body.insert("size".to_string(), json!(track.size));
    body.insert("mtime".to_string(), json!(track.mtime));
    body.insert("duration".to_string(), json!(track.duration));
    body.insert(
        "replay_gain_track".to_string(),
        json!(track.replay_gain_track),
    );
    body.insert(
        "replay_gain_album".to_string(),
        json!(track.replay_gain_album),
    );
    body.insert("sample_rate".to_string(), json!(track.sample_rate));
    body.insert("channels".to_string(), json!(track.channels));
    body.insert("bitrate".to_string(), json!(track.bitrate));
    body.insert("year".to_string(), json!(track.year));
    body.insert("track_num".to_string(), json!(track.track_num));
    body.insert("disc_num".to_string(), json!(track.disc_num));
    body.insert("rating".to_string(), json!(track.rating));
    body.insert("play_count".to_string(), json!(track.play_count));
    body.insert("last_played".to_string(), json!(track.last_played));
    body.insert("date_added".to_string(), json!(track.date_added));
    body.insert("last_scanned".to_string(), json!(track.last_scanned));
    body.insert("dirty".to_string(), json!(track.dirty));
    body.insert("library_id".to_string(), json!(track.library_id));
    body.insert("fingerprint".to_string(), json!(&track.fingerprint));
    body.insert("path".to_string(), json!(&track.path));
    body.insert("source".to_string(), source_json(&track.source));
    body.insert("title".to_string(), json!(&track.title));
    body.insert("artist".to_string(), json!(&track.artist));
    body.insert("album".to_string(), json!(&track.album));
    body.insert("album_artist".to_string(), json!(&track.album_artist));
    body.insert("genre".to_string(), json!(&track.genre));
    body.insert("cover_art_path".to_string(), json!(&track.cover_art_path));
    Value::Object(body)
}

fn source_json(source: &SourceRef) -> Value {
    json!({
        "kind": source.kind,
        "key": source.key,
        "display_name": source.display_name,
        "available": source.available,
    })
}

fn playlist_json(playlist: &Playlist) -> Value {
    // The nested "type" is the playlist kind, not a discriminator.
    json!({
        "id": playlist.id,
        "name": playlist.name,
        "type": playlist.kind,
        "smart_query": playlist.smart_query,
        "created": playlist.created,
        "modified": playlist.modified,
        "library_id": playlist.library_id,
    })
}

fn queue_entry_json(entry: &QueueEntry) -> Value {
    json!({
        "id": entry.id,
        "name": entry.name,
        "tracks": entry.tracks,
        "active": entry.active,
        "temp": entry.temp,
    })
}

fn top_json(entity: &TopEntity) -> Value {
    json!({
        "name": entity.name,
        // `static_cast<int64_t>` on the way out, so it is never a uint64.
        "track_count": i64::try_from(entity.track_count).unwrap_or(i64::MAX),
        "total_plays": entity.total_plays,
    })
}

fn history_entry_json(entry: &HistoryEntry) -> Map<String, Value> {
    let mut body = object();
    body.insert("id".to_string(), json!(entry.id));
    body.insert("track_id".to_string(), json!(entry.track_id));
    body.insert("started_at".to_string(), json!(entry.started_at));
    body.insert("completed_at".to_string(), json!(entry.completed_at));
    body.insert("position_ms".to_string(), json!(entry.position_ms));
    body.insert("completion_pct".to_string(), json!(entry.completion_pct));
    body.insert("queue_id".to_string(), json!(entry.queue_id));
    body.insert("title".to_string(), json!(&entry.title));
    body.insert("artist".to_string(), json!(&entry.artist));
    body.insert("path".to_string(), json!(&entry.path));
    body.insert("duration".to_string(), json!(entry.duration));
    body
}

fn bookmark_json(entry: &Bookmark) -> Value {
    json!({
        "id": entry.id,
        "track_id": entry.track_id,
        "position_ms": entry.position_ms,
        "note": entry.note,
        "created": entry.created,
    })
}

fn lyrics_json(lyrics: &Lyrics) -> Value {
    let mut body = object();
    body.insert("type".to_string(), json!("Lyrics"));
    body.insert("id".to_string(), json!(lyrics.id));
    body.insert("track_id".to_string(), json!(lyrics.track_id));
    body.insert("lrc_text".to_string(), json!(&lyrics.lrc_text));
    body.insert("is_synced".to_string(), json!(lyrics.is_synced));
    body.insert("source".to_string(), json!(&lyrics.source));
    body.insert("fetched_at".to_string(), json!(lyrics.fetched_at));
    Value::Object(body)
}

fn device_json(device: &DeviceInfo) -> Value {
    json!({
        "id": device.id,
        "name": device.name,
        "isDefault": device.is_default,
    })
}

fn config_value_json(kind: &str, value: &ConfigValue) -> Value {
    let mut body = object();
    body.insert("type".to_string(), json!(kind));
    body.insert("key".to_string(), json!(&value.key));
    body.insert("value".to_string(), json!(&value.value));
    Value::Object(body)
}

fn config_json(value: &ConfigValue) -> Value {
    json!({"key": value.key, "value": value.value})
}

fn tag_entry_json(entry: &TagBatchEditEntryResult) -> Value {
    let mut body = object();
    if let Some(id) = entry.id {
        body.insert("id".to_string(), json!(id));
    }
    if let Some(path) = entry.path.as_ref().filter(|path| !path.is_empty()) {
        body.insert("path".to_string(), json!(path));
    }
    body.insert("field".to_string(), json!(&entry.field));
    body.insert("ok".to_string(), json!(entry.ok));
    // Present even when empty: the CLI prints it unconditionally.
    body.insert("error".to_string(), json!(&entry.error));
    Value::Object(body)
}

fn queue_add_json(item: &QueueAddItem) -> Value {
    let mut body = object();
    body.insert("query".to_string(), json!(&item.query));
    // The C++ test is `track.id != 0`, not whether the option is engaged.
    if item.track.as_ref().is_some_and(|track| track.id != 0) {
        body.insert(
            "track".to_string(),
            track_json(item.track.as_ref().expect("checked")),
        );
    }
    body.insert("status".to_string(), json!(&item.status));
    if item
        .detail
        .as_ref()
        .is_some_and(|detail| !detail.is_empty())
    {
        body.insert("detail".to_string(), json!(item.detail));
    }
    Value::Object(body)
}

fn queue_remove_json(item: &QueueRemoveItem) -> Value {
    let mut body = object();
    body.insert("selector".to_string(), json!(&item.selector));
    if item.track.as_ref().is_some_and(|track| track.id != 0) {
        body.insert(
            "track".to_string(),
            track_json(item.track.as_ref().expect("checked")),
        );
    }
    body.insert("status".to_string(), json!(&item.status));
    if item
        .detail
        .as_ref()
        .is_some_and(|detail| !detail.is_empty())
    {
        body.insert("detail".to_string(), json!(item.detail));
    }
    Value::Object(body)
}

/// `types::LibraryStats`: the four `top_*` arrays appear only when the optional
/// is engaged, and an engaged-but-empty one still emits `[]`.
fn library_stats_json(stats: &LibraryStats) -> Value {
    let mut body = object();
    body.insert("type".to_string(), json!("LibraryStats"));
    body.insert("tracks".to_string(), json!(stats.tracks));
    body.insert("queues".to_string(), json!(stats.queues));
    body.insert("playlists".to_string(), json!(stats.playlists));
    body.insert(
        "total_duration_ms".to_string(),
        json!(stats.total_duration_ms),
    );
    body.insert(
        "total_play_time_ms".to_string(),
        json!(stats.total_play_time_ms),
    );
    if let Some(tracks) = stats.top_tracks.as_ref() {
        body.insert(
            "top_tracks".to_string(),
            Value::Array(tracks.iter().map(track_json).collect()),
        );
    }
    for (key, rows) in [
        ("top_albums", stats.top_albums.as_ref()),
        ("top_genres", stats.top_genres.as_ref()),
        ("top_artists", stats.top_artists.as_ref()),
    ] {
        if let Some(rows) = rows {
            body.insert(
                key.to_string(),
                Value::Array(rows.iter().map(top_json).collect()),
            );
        }
    }
    Value::Object(body)
}

fn list<T, F>(kind: &str, key: &str, items: &[T], map: F) -> Value
where
    F: Fn(&T) -> Value,
{
    let mut body = object();
    body.insert("type".to_string(), json!(kind));
    body.insert(
        key.to_string(),
        Value::Array(items.iter().map(map).collect()),
    );
    Value::Object(body)
}
