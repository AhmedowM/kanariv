//! Phase C8 milestones 1 and 2: what the `cxx` handshake has to prove.
//!
//! Each test stands for one constraint in plan §15.1 — a value round-tripping
//! through a shared struct, an error code surviving the crossing, the realtime
//! thread refusal, and a symbol that only resolves if the `CMake` component
//! library links and loads.

use kanariv_core_bridge::{current_thread_id, Code, CoreHost, PlaybackState};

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
    assert!(status.track.is_empty());
    assert_eq!(status.audio_thread_id, 0, "no engine is attached yet");
}

#[test]
fn a_control_string_survives_the_crossing() {
    let mut host = CoreHost::create();
    // An empty path is the argument check the engine will inherit; it proves
    // the `rust::Str` parameter arrives intact and the code channel carries.
    let error = host
        .play("")
        .expect_err("an empty path is nothing to queue");
    assert_eq!(error.code, Code::InvalidArg);
    assert_eq!(error.message, "play: an empty path cannot be queued");
}

#[test]
fn an_unattached_engine_says_so_with_the_wire_code() {
    let mut host = CoreHost::create();
    let error = host
        .play("C:/music/one.wav")
        .expect_err("milestone 3 is what attaches the engine");
    assert_eq!(error.code, Code::Unsupported);
    assert_eq!(
        error.message,
        "the C++ engine is not attached to the bridge yet"
    );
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
    // setThreadName is exported from the CMake-built kanariv::utils module, so
    // this passing means the import, the CRT pairing and the C++ ABI line up.
    let mut host = CoreHost::create();
    host.name_control_thread("kanariv-bridge-test")
        .expect("kanariv::utils::setThreadName must resolve and succeed");
}
