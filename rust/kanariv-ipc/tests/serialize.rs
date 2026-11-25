//! Byte-exactness for `serialize`, the write half of `src/ipc/result_json.cpp`.
//!
//! Each sample below is a `result` object written in the order the C++ inserts
//! its keys. The test parses it with the read half and re-emits it with the
//! write half, then compares the two strings: an added key, a reordered key, a
//! companion that should have been omitted, or a float that lost the C++'s
//! `float`-to-`double` widening all fail here rather than in a user's transcript
//! diff.

use serde_json::Value;

use kanariv_ipc::{serialize, Payload, Reply};

fn parsed(sample: &str) -> Reply {
    let value: Value = serde_json::from_str(sample).expect("sample is JSON");
    Payload::from_json(&value)
        .expect("sample is a known result kind")
        .reply
}

fn round_trip(sample: &str) -> String {
    let reply = parsed(sample);
    let rebuilt = serialize::result(&reply).expect("a typed kind always serializes");
    serde_json::to_string(&rebuilt).expect("dump")
}

const TRACK: &str = r#"{"id":7,"size":4096,"mtime":1700000000,"duration":240.5,"replay_gain_track":-9.7,"replay_gain_album":-8.2,"sample_rate":44100,"channels":2,"bitrate":320,"year":1998,"track_num":3,"disc_num":1,"rating":4,"play_count":12,"last_played":1700000600000,"date_added":1690000000000,"last_scanned":1700000700000,"dirty":false,"library_id":1,"fingerprint":"000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f","path":"music/a.flac","source":{"kind":"path","key":"music/a.flac","display_name":"a.flac","available":true},"title":"Alpha","artist":"Artist","album":"Album","album_artist":"Album Artist","genre":"Ambient","cover_art_path":"cover.jpg"}"#;

const STATUS: &str = r#"{"type":"Status","state":"Playing","state_value":2,"pos":12.5,"dur":240.0,"vol":0.800000011920929,"muted":false,"shuffle":true,"repeat":"One","repeat_value":2,"track_id":7,"title":"Alpha","artist":"Artist","path":"music/a.flac","q_size":3,"q_idx":1,"version":"2.0.0"}"#;

#[test]
fn status_keeps_both_enum_spellings_and_omits_an_empty_transition() {
    assert_eq!(round_trip(STATUS), STATUS);
    let with_transition = format!(
        r#"{},"transition":"started"}}"#,
        STATUS.trim_end_matches('}')
    );
    assert_eq!(round_trip(&with_transition), with_transition);
}

#[test]
fn track_carries_every_written_key() {
    let sample = format!(r#"{{"type":"SingleTrack","track":{TRACK}}}"#);
    assert_eq!(round_trip(&sample), sample);
}

#[test]
fn a_cover_only_pair_appears_when_non_empty() {
    let bare = format!(r#"{{"type":"SingleTrack","track":{TRACK}}}"#);
    let mut reply: Value = serde_json::from_str(&bare).expect("json");
    // An empty `cover_mime` that survived a lenient parse must not be written.
    reply["cover_mime"] = Value::String(String::new());
    reply["cover_data"] = Value::String(String::new());
    let typed = Payload::from_json(&reply).expect("SingleTrack").reply;
    assert_eq!(
        serde_json::to_string(&serialize::result(&typed).expect("serialize")).expect("dump"),
        bare
    );
}

#[test]
fn queue_reports_apply_the_id_and_empty_detail_rules() {
    let sample = r#"{"type":"QueueAddReport","items":[{"query":"a.flac","track":{"id":7,"size":4096,"mtime":1700000000,"duration":240.5,"replay_gain_track":-9.7,"replay_gain_album":-8.2,"sample_rate":44100,"channels":2,"bitrate":320,"year":1998,"track_num":3,"disc_num":1,"rating":4,"play_count":12,"last_played":1700000600000,"date_added":1690000000000,"last_scanned":1700000700000,"dirty":false,"library_id":1,"fingerprint":"000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f","path":"music/a.flac","source":{"kind":"path","key":"music/a.flac","display_name":"a.flac","available":true},"title":"Alpha","artist":"Artist","album":"Album","album_artist":"Album Artist","genre":"Ambient","cover_art_path":"cover.jpg"},"status":"added","detail":"queued"},{"query":"gone.flac","status":"failed","detail":"no such file"}]}"#;
    assert_eq!(round_trip(sample), sample);

    let removed = r#"{"type":"QueueRemoveReport","items":[{"selector":"3","track":{"id":7,"size":4096,"mtime":1700000000,"duration":240.5,"replay_gain_track":-9.7,"replay_gain_album":-8.2,"sample_rate":44100,"channels":2,"bitrate":320,"year":1998,"track_num":3,"disc_num":1,"rating":4,"play_count":12,"last_played":1700000600000,"date_added":1690000000000,"last_scanned":1700000700000,"dirty":false,"library_id":1,"fingerprint":"000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f","path":"music/a.flac","source":{"kind":"path","key":"music/a.flac","display_name":"a.flac","available":true},"title":"Alpha","artist":"Artist","album":"Album","album_artist":"Album Artist","genre":"Ambient","cover_art_path":"cover.jpg"},"status":"removed"},{"selector":"9","status":"missing"}]}"#;
    assert_eq!(round_trip(removed), removed);
}

#[test]
fn library_stats_writes_a_top_group_only_when_it_was_requested() {
    let plain = r#"{"type":"LibraryStats","tracks":12,"queues":3,"playlists":2,"total_duration_ms":3600000,"total_play_time_ms":600000}"#;
    assert_eq!(round_trip(plain), plain);

    let head = r#"{"type":"LibraryStats","tracks":12,"queues":3,"playlists":2,"total_duration_ms":3600000,"total_play_time_ms":600000"#;
    let tail = r#","top_albums":[{"name":"Album","track_count":2,"total_plays":5}],"top_genres":[],"top_artists":[]}"#;
    // An engaged-but-empty optional still emits `[]`, and `top_tracks` holds
    // full track objects.
    let detailed = format!(r#"{head},"top_tracks":[{TRACK}]{tail}"#);
    assert_eq!(round_trip(&detailed), detailed);

    let no_tracks = format!("{head}{tail}");
    assert_eq!(round_trip(&no_tracks), no_tracks);
}

#[test]
fn every_flat_kind_keeps_its_written_order() {
    let samples = [
        r#"{"type":"QueueTracks","tracks":[]}"#,
        r#"{"type":"Tracks","tracks":[]}"#,
        r#"{"type":"Queues","queues":[{"id":1,"name":"Default","tracks":4,"active":true,"temp":false}]}"#,
        r#"{"type":"QueueCreated","id":9,"name":"Night"}"#,
        r#"{"type":"VolumeInfo","vol":0.5,"muted":true}"#,
        r#"{"type":"SearchResults","query":"al","tracks":[]}"#,
        r#"{"type":"ScanReport","added":3}"#,
        r#"{"type":"AnalyzeReport","tracks":8,"analyzed":6,"failed":1,"skipped":1}"#,
        r#"{"type":"Playlists","playlists":[{"id":2,"name":"Road","type":1,"smart_query":"genre:ambient","created":1690000000000,"modified":1700000000000,"library_id":1}]}"#,
        r#"{"type":"PlaylistData","tracks":[],"format":"m3u"}"#,
        r#"{"type":"PlaylistCreated","id":4,"name":"New"}"#,
        r#"{"type":"PlaylistImportReport","pid":4,"name":"New","tracks":[],"matched":2,"skipped":1,"duplicates":0}"#,
        r#"{"type":"LibraryMaintenanceReport","tracks_checked":10,"missing_tracks":[],"duplicate_groups":0,"duplicate_tracks":0}"#,
        r#"{"type":"ConfigValue","key":"volume","value":"0.8"}"#,
        r#"{"type":"ConfigValues","values":[{"key":"volume","value":"0.8"},{"key":"output","value":"default"}]}"#,
        r#"{"type":"HistoryEntry","id":3,"track_id":7,"started_at":1700000000000,"completed_at":1700000600000,"position_ms":150000,"completion_pct":62.5,"queue_id":1,"title":"Alpha","artist":"Artist","path":"music/a.flac","duration":240.5}"#,
        r#"{"type":"History","entries":[{"id":3,"track_id":7,"started_at":1700000000000,"completed_at":1700000600000,"position_ms":150000,"completion_pct":62.5,"queue_id":1,"title":"Alpha","artist":"Artist","path":"music/a.flac","duration":240.5}]}"#,
        r#"{"type":"Bookmarks","entries":[{"id":2,"track_id":7,"position_ms":42000,"note":"","created":1700000000000}]}"#,
        r#"{"type":"Lyrics","id":1,"track_id":7,"lrc_text":"[00:01.00]hi","is_synced":true,"source":"local","fetched_at":1700000000000}"#,
        r#"{"type":"TagBatchEditResult","succeeded":2,"failed":1,"results":[{"id":7,"path":"music/a.flac","field":"artist","ok":true,"error":""},{"field":"genre","ok":false,"error":"taglib refused"}]}"#,
        r#"{"type":"Devices","devices":[{"id":"wasapi:{0}","name":"Speakers","isDefault":true}]}"#,
        r#"{"type":"Empty"}"#,
        r#"{"type":"PlaylistLoaded","queue_id":1,"status":{"type":"Status","state":"Ready","state_value":1,"pos":0.0,"dur":0.0,"vol":1.0,"muted":false,"shuffle":false,"repeat":"Off","repeat_value":0,"track_id":0,"title":"","artist":"","path":"","q_size":0,"q_idx":0,"version":"2.0.0"}}"#,
    ];
    for sample in samples {
        assert_eq!(round_trip(sample), sample, "kind drift for {sample}");
    }
}

#[test]
fn track_info_writes_the_track_before_its_counters() {
    let sample = format!(
        r#"{{"type":"TrackInfo","track":{TRACK},"play_count":12,"last_played":1700000600000}}"#
    );
    assert_eq!(round_trip(&sample), sample);
}

#[test]
fn an_unmodelled_reply_has_nothing_to_write() {
    let value: Value = serde_json::from_str(r#"{"type":"Frobnicated","keep":1}"#).expect("json");
    let reply = Payload::from_json(&value)
        .expect("unknown kinds stay readable")
        .reply;
    assert!(matches!(reply, Reply::Other));
    assert!(serialize::result(&reply).is_none());
}
