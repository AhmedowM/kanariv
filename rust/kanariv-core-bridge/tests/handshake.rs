//! Phase C8: what the `cxx` handshake and the attached core have to prove.
//!
//! Each test stands for one constraint in plan §15.1 — a value round-tripping
//! through a shared struct, an error code surviving the crossing, the realtime
//! thread refusal, a symbol that only resolves if the `CMake` archive links, and
//! an engine that answers with its own verdict rather than the bridge's.

use std::path::PathBuf;

use kanariv_core_bridge::{current_thread_id, Code, CoreHost, PlaybackState};

/// A database file this test owns, removed afterwards.
fn scratch_db(name: &str) -> PathBuf {
    std::env::temp_dir().join(format!("kanariv-bridge-{name}.sqlite"))
}

#[test]
// The point of the assertion is that the f32 field arrives bit-exactly, so an
// approximate comparison would prove nothing.
#[allow(clippy::float_cmp)]
fn a_host_round_trips_a_status_snapshot() {
    let host = CoreHost::create();
    let status = host
        .status()
        .expect("the control thread may always poll the core");
    assert_eq!(status.state, PlaybackState::Stopped);
    assert_eq!(status.position_ms, 0);
    assert_eq!(status.volume, 1.0);
    assert_eq!(status.track_id, 0);
    assert_eq!(
        status.audio_thread_id, 0,
        "the core reports no audio thread yet"
    );
}

#[test]
fn an_unattached_engine_names_its_milestone() {
    let mut host = CoreHost::create();
    let error = host
        .play(1)
        .expect_err("nothing renders audio until attach runs");
    assert_eq!(error.code, Code::State);
    assert_eq!(
        error.message,
        "the C++ engine is not attached to the bridge yet"
    );
}

#[test]
fn a_control_string_survives_the_crossing() {
    let mut host = CoreHost::create();
    // attach is the entry that takes text over the boundary; an empty path is
    // the argument check, and its code proves the channel carries the wire one.
    let error = host
        .attach("", false)
        .expect_err("there is no database to open");
    assert_eq!(error.code, Code::InvalidArg);
    assert_eq!(error.message, "attach: a database path is required");
}

#[test]
fn an_attached_core_answers_with_its_own_verdict() {
    let path = scratch_db("attached");
    let mut host = CoreHost::create();
    host.attach(path.to_str().expect("utf-8 temp path"), true)
        .expect("the core opens its database and attaches an engine");

    let again = host
        .attach(path.to_str().expect("utf-8 temp path"), true)
        .expect_err("one host holds one core");
    assert_eq!(again.code, Code::AlreadyExists);

    // An empty library is the engine's answer, not the bridge's: it reports the
    // queue as having nothing to play.
    let played = host.play(1).expect_err("the queue is empty");
    assert_eq!(played.code, Code::NotFound);
    assert!(!played.message.is_empty(), "the engine supplies the text");

    let status = host.status().expect("the attached core always answers");
    assert_eq!(status.state, PlaybackState::Stopped);

    host.shutdown();
    let _ = std::fs::remove_file(&path);
}

#[test]
fn the_core_reads_the_queue_the_rust_store_wrote() {
    // The point of the whole experiment in one assertion: `kanariv-db::Store`
    // writes the file, `kanariv::engine::Engine` reads it through the bridge,
    // and the engine's state comes back as the daemon's own record.
    let path = scratch_db("seeded");
    let _ = std::fs::remove_file(&path);
    seed_one_track(&path);

    let mut host = CoreHost::create();
    host.attach(path.to_str().expect("utf-8 temp path"), true)
        .expect("the core opens the seeded database");
    host.play(1)
        .expect("a seeded queue plays under simulated output");

    let status = host.status().expect("the attached core always answers");
    assert_eq!(status.state, PlaybackState::Playing);
    assert!(status.track_id > 0, "the engine resolved a track");

    // The core's own threads are running inside this process: a position clock
    // that advances is the engine, not the bridge, reporting.
    let first = status.position_ms;
    std::thread::sleep(std::time::Duration::from_millis(400));
    let later = host
        .status()
        .expect("the attached core always answers")
        .position_ms;
    assert!(later > first, "the core reports a moving position");

    host.stop().expect("stop is always allowed while playing");
    host.shutdown();
    let _ = std::fs::remove_file(&path);
}

/// Writes one track and queues it with the Rust store the daemon runs on, then
/// closes it so the engine is the only connection left.
fn seed_one_track(path: &std::path::Path) {
    use kanariv_db::TrackRow;

    let store = kanariv_db::Store::open(path).expect("open the seeded store");
    let file = "C:/kanariv-bridge-seed.wav";
    let mut fingerprint = [0_u8; 32];
    for (slot, byte) in fingerprint.iter_mut().zip(file.bytes()) {
        *slot = byte;
    }
    let id = store
        .insert_track(&TrackRow {
            path: file.to_string(),
            title: "Bridge seed".to_string(),
            artist: "kanariv".to_string(),
            album: "spike".to_string(),
            duration: 10.0,
            fingerprint,
            ..TrackRow::default()
        })
        .expect("seed track");
    store.enqueue(1, id, 0).expect("queue the seed");
    drop(store);
}

#[test]
fn a_realtime_thread_is_refused_at_the_boundary() {
    // The facade decides, not the caller: registration happens on the offending
    // thread because that is how the engine records its audio and decode ids.
    let joined = std::thread::spawn(|| {
        let mut host = CoreHost::create();
        host.forbid_current_thread();
        host.status().expect_err("this thread is marked realtime")
    })
    .join();
    let error = joined.expect("the bridge must report refusals, never panic");
    assert_eq!(error.code, Code::State);
    assert_eq!(
        error.message,
        "status: realtime threads must not enter the bridge"
    );
}

#[test]
fn thread_ids_are_stable_per_thread_and_distinct_between_them() {
    let here = current_thread_id();
    assert_eq!(here, current_thread_id());
    let there = std::thread::spawn(current_thread_id)
        .join()
        .expect("thread ran");
    assert_ne!(here, there);
}

#[test]
fn a_call_into_a_cpp_component_resolves() {
    // setThreadName is defined in the CMake-built kanariv::utils archive, so
    // this passing means the static link, the CRT pairing and the C++ ABI work.
    let mut host = CoreHost::create();
    host.name_control_thread("kanariv-bridge-test")
        .expect("kanariv::utils::setThreadName must resolve and succeed");
}
