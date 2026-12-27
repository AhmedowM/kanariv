//! Byte-parity for `serialize` against a live C++ daemon, which is the only
//! ground truth for key order. `tests/serialize.rs` asserts samples I wrote from
//! reading `result_json.cpp`; this one asserts the same reconstruction against
//! bytes the C++ itself produced, so a misread branch fails here.
//!
//! Run it through `build/parity-serialize.sh`, which starts a daemon in a private
//! `LOCALAPPDATA` root and passes its pipe in `KANARIV_TEST_PIPE`.

use serde_json::Value;

use kanariv_ipc::{encode_request, frame, serialize, Command, Connection, Payload};

// A list rather than a table macro: the point is that every entry is a typed
// `Command`, so a wire change breaks this test at compile time.
#[allow(clippy::too_many_lines)]
fn command_list() -> Vec<(&'static str, Command)> {
    vec![
        ("status", Command::StatusReq),
        (
            "queue-tracks",
            Command::QueueList {
                order: String::new(),
                qid: None,
            },
        ),
        ("queues", Command::QueueQueues),
        ("playlists", Command::PlaylistList),
        (
            "search",
            Command::LibrarySearch {
                query: "a".to_string(),
                limit: 5,
            },
        ),
        (
            "list",
            Command::LibraryList {
                query: None,
                limit: 5,
                offset: 0,
                sort: "title".to_string(),
                order: "asc".to_string(),
                artist: None,
                album: None,
                genre: None,
                rating: None,
            },
        ),
        (
            "stats",
            Command::LibraryStats {
                top_tracks: Some(3),
                top_albums: Some(3),
                top_genres: Some(3),
                top_artists: Some(3),
                since_ms: None,
            },
        ),
        (
            "config-get",
            Command::ConfigGet {
                key: "volume".to_string(),
            },
        ),
        ("config-list", Command::ConfigList),
        ("devices", Command::DeviceList),
        ("history", Command::HistoryList { limit: Some(5) }),
        // The harness seeds track 1 with a bookmark and synced lyrics; a current
        // track would be the default, and nothing is playing.
        ("bookmarks", Command::BookmarkList { track_id: Some(1) }),
        ("lyrics", Command::LyricsGet { track_id: Some(1) }),
        ("info", Command::Info),
        (
            "maintenance",
            Command::LibraryMaintenance {
                action: "orphaned".to_string(),
                dry_run: true,
                library_id: 1,
            },
        ),
        // Writes that answer with a report shape; they run against the harness's
        // private library copy, so mutating them costs nothing.
        (
            "config-set",
            Command::ConfigSet {
                key: "volume".to_string(),
                value: "0.8".to_string(),
            },
        ),
        (
            "volume",
            Command::VolumeSet {
                level: Some(0.8),
                mute: Some(false),
                delta_pct: None,
            },
        ),
        (
            "queue-add",
            Command::QueueAddBatch {
                queries: vec!["Z:/definitely/missing.flac".to_string()],
                search: false,
            },
        ),
        (
            "queue-remove",
            Command::QueueRemoveBatch {
                selectors: vec!["9999".to_string()],
            },
        ),
        (
            "tag-batch",
            Command::TagBatchEdit {
                dry_run: true,
                entries: vec![kanariv_ipc::TagBatchEditEntry {
                    id: Some(1),
                    path: None,
                    field: "genre".to_string(),
                    value: "Ambient".to_string(),
                }],
            },
        ),
        (
            "tag-get",
            Command::TagGet {
                id: Some(1),
                path: None,
                cover: true,
            },
        ),
        (
            "bookmark-add",
            Command::BookmarkAdd {
                position_ms: 1000,
                note: String::new(),
                track_id: Some(1),
            },
        ),
        (
            "lyrics-set",
            Command::LyricsSet {
                lrc_text: "[00:01.00]line\n".to_string(),
                is_synced: true,
                source: "local".to_string(),
                track_id: Some(1),
            },
        ),
        (
            "playlist-create",
            Command::PlaylistCreate {
                name: "wire-probe".to_string(),
                smart_query: String::new(),
            },
        ),
        (
            "playlist-load",
            Command::PlaylistLoad {
                pid: 1,
                play: false,
                replace: true,
            },
        ),
        ("playlist-tracks", Command::PlaylistTracks { pid: 1 }),
        (
            "analyze",
            Command::LibraryAnalyze {
                reanalyze: false,
                library_id: None,
            },
        ),
        (
            "scan",
            Command::LibraryAdd {
                path: "Z:/definitely-missing".to_string(),
                recursive: false,
            },
        ),
    ]
}

#[test]
#[ignore = "needs a live daemon; build/parity-serialize.sh starts one"]
fn a_live_reply_rebuilds_byte_for_byte() {
    let path = std::env::var("KANARIV_TEST_PIPE").expect("KANARIV_TEST_PIPE");
    let mut connection = Connection::connect(&path).expect("connect to the daemon");
    let mut matched = 0usize;
    let mut kinds = Vec::new();
    let mut drift = Vec::new();
    let mut skipped = Vec::new();

    for (label, command) in command_list() {
        let envelope = encode_request(1, &command).expect("encode");
        let payload = serde_json::to_vec(&envelope).expect("dump");
        if connection
            .send_bytes(&frame::encode(&payload).expect("frame"))
            .is_err()
        {
            skipped.push(format!("{label}: connection lost"));
            break;
        }
        let Ok(reply) = connection.recv_bytes() else {
            skipped.push(format!("{label}: no reply"));
            break;
        };
        let Ok(json) = serde_json::from_slice::<Value>(&reply) else {
            skipped.push(format!("{label}: reply is not JSON"));
            continue;
        };
        let Some(result) = json.get("result") else {
            // An `ok:false` answer has no result object to rebuild.
            let code = json
                .pointer("/error/code")
                .and_then(Value::as_str)
                .unwrap_or("?");
            skipped.push(format!("{label}: {code}"));
            continue;
        };
        let Ok(payload) = Payload::from_json(result) else {
            drift.push(format!("{label}: the read half rejects a live reply"));
            continue;
        };
        let Some(built) = serialize::result(&payload.reply) else {
            skipped.push(format!("{label}: unmodelled"));
            continue;
        };
        let expected = serde_json::to_string(result).expect("dump");
        let actual = serde_json::to_string(&built).expect("dump");
        let kind = result
            .get("type")
            .and_then(Value::as_str)
            .unwrap_or("(untagged)")
            .to_string();
        kinds.push(kind.clone());
        if actual == expected {
            matched += 1;
        } else {
            drift.push(format!(
                "{label} ({kind})\n  daemon: {expected}\n  rust:   {actual}"
            ));
        }
    }

    println!("kinds rebuilt exactly: {matched}");
    println!("kinds seen: {}", kinds.join(", "));
    println!("skipped: {}", skipped.join(" | "));
    for line in &drift {
        println!("DRIFT {line}");
    }
    let drifted = drift.len();
    assert!(drift.is_empty(), "{drifted} reply shapes drifted");
    // A run that checked nothing would pass the loop above vacuously.
    assert!(matched >= 12, "only {matched} kinds were comparable");
}
