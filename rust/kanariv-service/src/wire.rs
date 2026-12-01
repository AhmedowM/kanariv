//! Row-to-wire conversions: `kanariv-db` value types into the reply models the
//! daemon serializes.
//!
//! The two crates model the same rows differently on purpose: `kanariv-db` keeps
//! database shapes (fixed-size fingerprint bytes, enum source kinds, `0` for
//! absent), while `kanariv-ipc` keeps the wire shapes the C++ emits (hex
//! fingerprint, source kind as text, per-field strings). Every function here is
//! where one of those representations is turned into the other, so a parity
//! difference shows up in one file rather than spread across dispatch.

use kanariv_db as db;
use kanariv_ipc::model as wire;

/// `types::sourceKindName`, which is text on the wire and an enum in the row.
#[must_use]
pub fn source_kind_name(kind: db::SourceKind) -> &'static str {
    match kind {
        db::SourceKind::Path => "path",
        db::SourceKind::External => "external",
        db::SourceKind::Imported => "imported",
        db::SourceKind::Unavailable => "unavailable",
    }
}

/// `toHex(fingerprint)`: always 64 lowercase characters, never empty.
#[must_use]
pub fn fingerprint_hex(bytes: &[u8; 32]) -> String {
    const DIGITS: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(64);
    for byte in bytes {
        out.push(DIGITS[usize::from(byte >> 4)] as char);
        out.push(DIGITS[usize::from(byte & 0x0f)] as char);
    }
    out
}

/// The wire source object, with the write-side normalization the C++ applies: a
/// `path` source fills an empty key or display name from the track path.
#[must_use]
pub fn source(row: &db::TrackRow) -> wire::SourceRef {
    let normalized = row.source.normalized(&row.path);
    wire::SourceRef {
        kind: source_kind_name(normalized.kind).to_string(),
        key: normalized.key,
        display_name: normalized.display_name,
        available: normalized.available,
    }
}

/// `utils::trackToJson`'s input, in field order.
#[must_use]
pub fn track(row: &db::TrackRow) -> wire::Track {
    wire::Track {
        id: row.id,
        size: row.size,
        mtime: row.mtime,
        duration: row.duration,
        replay_gain_track: row.replay_gain_track,
        replay_gain_album: row.replay_gain_album,
        sample_rate: row.sample_rate,
        channels: row.channels,
        bitrate: row.bitrate,
        year: row.year,
        track_num: row.track_num,
        disc_num: row.disc_num,
        rating: row.rating,
        play_count: row.play_count,
        last_played: row.last_played,
        date_added: row.date_added,
        last_scanned: row.last_scanned,
        dirty: row.dirty,
        library_id: row.normalized_library_id(),
        fingerprint: fingerprint_hex(&row.fingerprint),
        path: row.path.clone(),
        source: source(row),
        title: row.title.clone(),
        artist: row.artist.clone(),
        album: row.album.clone(),
        album_artist: row.album_artist.clone(),
        genre: row.genre.clone(),
        cover_art_path: row.cover_art_path.clone(),
    }
}

/// Converts a slice of database [`db::TrackRow`]s into wire [`wire::Track`] records.
#[must_use]
pub fn tracks(rows: &[db::TrackRow]) -> Vec<wire::Track> {
    rows.iter().map(track).collect()
}

/// `ipc::toJson(const LibraryStats&)`'s `top_*` rows.
#[must_use]
pub fn tops(rows: &[db::TopRow]) -> Vec<wire::TopEntity> {
    rows.iter()
        .map(|row| wire::TopEntity {
            name: row.name.clone(),
            track_count: row.track_count,
            total_plays: row.total_plays,
        })
        .collect()
}

/// `ipc::toJson(const Queues&)`'s entry: the row plus the two facts the daemon
/// knows and the queue table does not.
#[must_use]
pub fn queue(row: &db::Queue, tracks: u64, active: bool) -> wire::QueueEntry {
    wire::QueueEntry {
        id: row.id,
        name: row.name.clone(),
        tracks,
        active,
        temp: row.temp,
    }
}

/// Converts a database [`db::Playlist`] row into a wire [`wire::Playlist`].
#[must_use]
pub fn playlist(row: &db::Playlist) -> wire::Playlist {
    wire::Playlist {
        id: row.id,
        name: row.name.clone(),
        kind: row.playlist_type,
        smart_query: row.smart_query.clone(),
        created: row.created,
        modified: row.modified,
        library_id: row.library_id,
    }
}

/// Converts a database [`db::HistoryEntry`] row into a wire [`wire::HistoryEntry`].
#[must_use]
pub fn history_entry(row: &db::HistoryEntry) -> wire::HistoryEntry {
    wire::HistoryEntry {
        id: row.id,
        track_id: row.track_id,
        started_at: row.started_at,
        completed_at: row.completed_at,
        position_ms: row.position_ms,
        completion_pct: row.completion_pct,
        queue_id: row.queue_id,
        title: row.title.clone(),
        artist: row.artist.clone(),
        path: row.path.clone(),
        duration: row.duration,
    }
}

/// Converts a database [`db::Bookmark`] row into a wire [`wire::Bookmark`].
#[must_use]
pub fn bookmark(row: &db::Bookmark) -> wire::Bookmark {
    wire::Bookmark {
        id: row.id,
        track_id: row.track_id,
        position_ms: row.position_ms,
        note: row.note.clone(),
        created: row.created,
    }
}

/// Converts a database [`db::Lyrics`] row into a wire [`wire::Lyrics`].
#[must_use]
pub fn lyrics(row: &db::Lyrics) -> wire::Lyrics {
    wire::Lyrics {
        id: row.id,
        track_id: row.track_id,
        lrc_text: row.lrc_text.clone(),
        is_synced: row.is_synced,
        source: row.source.clone(),
        fetched_at: row.fetched_at,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fingerprint_is_always_sixty_four_lowercase_hex() {
        let zero = [0u8; 32];
        let hex = fingerprint_hex(&zero);
        assert_eq!(hex.len(), 64);
        assert!(hex
            .chars()
            .all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
        assert_eq!(&hex[..8], "00000000");

        let mut mixed = [0u8; 32];
        mixed[0] = 0xAB;
        mixed[31] = 0xFF;
        let hex = fingerprint_hex(&mixed);
        assert!(hex.starts_with("ab"));
        assert!(hex.ends_with("ff"));
    }

    #[test]
    fn a_path_source_fills_itself_from_the_path() {
        let row = db::TrackRow {
            path: "music/a.flac".to_string(),
            ..Default::default()
        };
        let from_path = source(&row);
        assert_eq!(from_path.kind, "path");
        assert_eq!(from_path.key, "music/a.flac");
        assert_eq!(from_path.display_name, "music/a.flac");

        let external_row = db::TrackRow {
            path: "music/a.flac".to_string(),
            source: db::SourceRef {
                kind: db::SourceKind::External,
                key: "svc:1234".to_string(),
                ..Default::default()
            },
            ..Default::default()
        };
        let external = source(&external_row);
        assert_eq!(external.kind, "external");
        // Normalization is path-only: an external key stays as stored.
        assert_eq!(external.key, "svc:1234");
        assert_eq!(external.display_name, "");
    }

    #[test]
    fn a_zero_library_id_renders_as_the_default_library() {
        let zero = db::TrackRow {
            library_id: 0,
            ..Default::default()
        };
        assert_eq!(track(&zero).library_id, 1);
        let four = db::TrackRow {
            library_id: 4,
            ..Default::default()
        };
        assert_eq!(track(&four).library_id, 4);
    }
}
