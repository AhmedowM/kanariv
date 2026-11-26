//! Byte-exact checks for the state sidecar. Every expected text here was captured from
//! a live `kanariv.exe`: the default snapshot and the widened volume from two C++
//! daemon runs, the permutation-shaped one from `queue shuffle on` before shutdown.

use std::fs;
use std::path::{Path, PathBuf};

use kanariv_db::{EngineState, StateStore};

fn sidecar(tag: &str) -> PathBuf {
    let root = std::env::temp_dir().join(format!("kanariv-state-{tag}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&root);
    fs::create_dir_all(&root).expect("root");
    root.join("library.db")
}

fn read(path: &Path) -> String {
    fs::read_to_string(path).expect("sidecar")
}

/// A C++ daemon that served a few reads and shut down without touching anything.
#[test]
fn a_default_snapshot_is_the_bytes_the_cpp_writes() {
    let state = EngineState::default();
    assert_eq!(
        kanariv_db::state_payload(&state),
        "{\n  \"version\": 1,\n  \"queue_name\": \"default\",\n  \"cursor\": 0,\n  \
         \"current_path\": \"\",\n  \"shuffle\": false,\n  \"repeat\": \"off\",\n  \
         \"shuffle_perm\": [],\n  \"volume\": 1.0,\n  \"pre_mute_volume\": 0.5,\n  \
         \"position_ms\": 0\n}\n"
    );
}

/// `volume` is an `f32` in the engine and a `double` on disk, so 40% prints as the
/// widened value rather than `0.4`.
#[test]
fn a_volume_survives_as_the_widened_double() {
    let state = EngineState {
        volume: 0.4_f32,
        pre_mute_volume: 0.4_f32,
        ..EngineState::default()
    };
    let text = kanariv_db::state_payload(&state);
    assert!(
        text.contains("\"volume\": 0.4000000059604645,")
            && text.contains("\"pre_mute_volume\": 0.4000000059604645,"),
        "{text}"
    );
}

/// `queue shuffle on` with three queued tracks, then `shutdown`: the permutation is
/// random, so what is pinned is where its entries sit and how the array is laid out.
#[test]
fn a_permutation_lands_where_the_cpp_puts_it() {
    let state = EngineState {
        shuffle_enabled: true,
        repeat_mode: 2,
        shuffle_perm: vec![1, 2, 0],
        ..EngineState::default()
    };
    assert_eq!(
        kanariv_db::state_payload(&state),
        "{\n  \"version\": 1,\n  \"queue_name\": \"default\",\n  \"cursor\": 0,\n  \
         \"current_path\": \"\",\n  \"shuffle\": true,\n  \"repeat\": \"one\",\n  \
         \"shuffle_perm\": [\n    1,\n    2,\n    0\n  ],\n  \"volume\": 1.0,\n  \
         \"pre_mute_volume\": 0.5,\n  \"position_ms\": 0\n}\n"
    );
}

/// The id hint is the one optional key: absent by default, present when the engine knew
/// a track.
#[test]
fn the_track_id_hint_appears_only_when_set() {
    let without = kanariv_db::state_payload(&EngineState::default());
    let with = kanariv_db::state_payload(&EngineState {
        current_track_id: Some(7),
        current_path: "music/a.flac".to_string(),
        ..EngineState::default()
    });
    assert!(!without.contains("current_track_id"));
    assert!(
        with.contains("\"current_path\": \"music/a.flac\","),
        "{with}"
    );
    assert!(
        with.contains("\"current_track_id\": 7,\n  \"shuffle\": false"),
        "{with}"
    );
}

#[test]
fn a_save_writes_the_file_and_rotates_one_previous_generation() {
    let db = sidecar("rotate");
    let store = StateStore::for_db(&db);
    let first = EngineState {
        volume: 0.25,
        ..EngineState::default()
    };
    store.save(&first).expect("first save");
    let path = store.path().expect("path").to_path_buf();
    assert_eq!(read(&path), kanariv_db::state_payload(&first));

    let second = EngineState {
        volume: 0.75,
        ..EngineState::default()
    };
    store.save(&second).expect("second save");
    assert_eq!(read(&path), kanariv_db::state_payload(&second));
    assert_eq!(
        read(&store.previous_path().expect("prev")),
        kanariv_db::state_payload(&first),
        "the rotation keeps exactly one earlier generation"
    );
    assert!(
        !Path::new(&format!("{}.tmp", path.display())).exists(),
        "the temp file is renamed, never left behind"
    );
    let _ = fs::remove_dir_all(db.parent().expect("root"));
}

#[test]
fn a_corrupt_primary_recovers_from_the_previous_generation() {
    let db = sidecar("recover");
    let store = StateStore::for_db(&db);
    let good = EngineState {
        volume: 0.5,
        ..EngineState::default()
    };
    store.save(&good).expect("save");
    let path = store.path().expect("path").to_path_buf();
    // Half a document: not this format, so the reader must go to `.prev`.
    fs::write(&path, "{\n  \"version\": 1,\n  \"cursor\": ").expect("corrupt");
    store
        .save(&good)
        .expect("second save rotates the corrupt file");
    assert_eq!(
        store.load(),
        good,
        "the second save moved the corrupt primary aside, so the prior good one loads"
    );

    // With no previous generation the same corrupt primary falls back to defaults.
    let fresh = StateStore::for_db(&db);
    fs::write(store.path().expect("path"), "not json at all").expect("garbage");
    let _ = fs::remove_file(store.previous_path().expect("prev"));
    assert_eq!(fresh.load(), EngineState::default());
    let _ = fs::remove_dir_all(db.parent().expect("root"));
}

#[test]
fn an_absent_sidecar_is_a_default_snapshot_not_an_error() {
    let store = StateStore::for_db(&sidecar("absent"));
    assert_eq!(store.load(), EngineState::default());
}

/// The in-memory store (no database path) keeps the same load/save contract.
#[test]
fn a_store_without_a_path_keeps_the_state_in_memory() {
    let store = StateStore::default();
    assert!(store.path().is_none());
    assert_eq!(store.load(), EngineState::default());
    let state = EngineState {
        queue_name: "mix".to_string(),
        cursor_pos: 3,
        ..EngineState::default()
    };
    store.save(&state).expect("save");
    assert_eq!(store.load(), state);
}

#[test]
fn a_payload_parses_back_to_the_state_that_produced_it() {
    let state = EngineState {
        queue_name: "road".to_string(),
        cursor_pos: 4,
        current_path: "music/b.flac".to_string(),
        current_track_id: Some(11),
        shuffle_perm: vec![2, 0, 1],
        repeat_mode: 1,
        shuffle_enabled: true,
        volume: 0.3,
        pre_mute_volume: 0.9,
        position_ms: 12_345,
    };
    let text = kanariv_db::state_payload(&state);
    let doc: serde_json::Value = serde_json::from_str(&text).expect("json");
    assert_eq!(kanariv_db::parse_state(&doc), Some(state.clone()));
    assert_eq!(kanariv_db::parse_text(&text), Some(state));
}

/// `parseState` rejects a whole document on a version or a mistyped structural field,
/// and clamps the scalars it does accept.
/// The exact comparisons here are the point: 1.0 is the clamp bound and 0.5 is the
/// default that survives a rejected restore level, and both are exact in `f32`.
#[test]
#[allow(clippy::float_cmp)]
fn unusable_documents_are_rejected_and_scalars_are_clamped() {
    let parse = |text: &str| {
        serde_json::from_str::<serde_json::Value>(text)
            .ok()
            .and_then(|doc| kanariv_db::parse_state(&doc))
    };
    assert_eq!(parse(r#"{"version":2,"cursor":1}"#), None);
    assert_eq!(parse(r#"{"version":1.0,"cursor":1}"#), None);
    assert_eq!(parse(r#"{"cursor":1}"#), None);
    assert_eq!(parse(r#"{"version":1,"shuffle":"yes"}"#), None);
    assert_eq!(parse(r#"{"version":1,"shuffle_perm":[1,"two"]}"#), None);
    assert_eq!(parse(r#"{"version":1,"shuffle_perm":{}}"#), None);

    let clamped =
        parse(r#"{"version":1,"cursor":-3,"volume":2.5,"pre_mute_volume":0,"position_ms":-9}"#)
            .expect("parses");
    assert_eq!(clamped.cursor_pos, 0);
    // These two are exact by construction: 1.0 is the clamp bound and 0.5 is the
    // default that survives a rejected restore level.
    assert!(clamped.volume == 1.0, "clamped to the top of the range");
    assert!(
        clamped.pre_mute_volume == 0.5,
        "a restore level outside (0,1] keeps the default"
    );
    assert_eq!(clamped.position_ms, 0);
    assert_eq!(clamped.queue_name, "default");

    let named = parse(r#"{"version":1,"queue_name":"","repeat":"all"}"#).expect("parses");
    assert_eq!(named.queue_name, "default");
    assert_eq!(named.repeat_mode, 1);
    let unknown_repeat = parse(r#"{"version":1,"repeat":"sometimes"}"#).expect("parses");
    assert_eq!(unknown_repeat.repeat_mode, 0);
}
