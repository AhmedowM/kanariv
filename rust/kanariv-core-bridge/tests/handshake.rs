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
        .attach("")
        .expect_err("there is no database to open");
    assert_eq!(error.code, Code::InvalidArg);
    assert_eq!(error.message, "attach: a database path is required");
}

#[test]
fn an_attached_core_answers_with_its_own_verdict() {
    let path = scratch_db("attached");
    let mut host = CoreHost::create();
    host.attach(path.to_str().expect("utf-8 temp path"))
        .expect("the core opens its database and attaches an engine");

    let again = host
        .attach(path.to_str().expect("utf-8 temp path"))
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
    host.attach(path.to_str().expect("utf-8 temp path"))
        .expect("the core opens the seeded database");
    host.play(1)
        .expect("a seeded queue plays");

    let status = host.status().expect("the attached core always answers");
    assert_eq!(status.state, PlaybackState::Playing);
    assert!(status.track_id > 0, "the engine resolved a track");

    // The core's own threads are running inside this process: a position clock
    // that advances is the engine, not the bridge, reporting.
    let first = status.position_ms;
    let deadline = std::time::Instant::now() + std::time::Duration::from_millis(1500);
    let mut later = first;
    while later <= first && std::time::Instant::now() < deadline {
        std::thread::sleep(std::time::Duration::from_millis(50));
        later = host
            .status()
            .expect("the attached core always answers")
            .position_ms;
    }
    assert!(later > first, "the core reports a moving position");

    host.stop().expect("stop is always allowed while playing");
    host.shutdown();
    let _ = std::fs::remove_file(&path);
}

fn write_silent_wav(path: &std::path::Path) {
    let sample_rate: u32 = 8000;
    let num_samples: u32 = sample_rate * 5;
    let data_bytes: u32 = num_samples * 2;
    let mut wav = Vec::with_capacity(44 + data_bytes as usize);
    wav.extend_from_slice(b"RIFF");
    wav.extend_from_slice(&(36 + data_bytes).to_le_bytes());
    wav.extend_from_slice(b"WAVEfmt ");
    wav.extend_from_slice(&16_u32.to_le_bytes());
    wav.extend_from_slice(&1_u16.to_le_bytes());
    wav.extend_from_slice(&1_u16.to_le_bytes());
    wav.extend_from_slice(&sample_rate.to_le_bytes());
    wav.extend_from_slice(&(sample_rate * 2).to_le_bytes());
    wav.extend_from_slice(&2_u16.to_le_bytes());
    wav.extend_from_slice(&16_u16.to_le_bytes());
    wav.extend_from_slice(b"data");
    wav.extend_from_slice(&data_bytes.to_le_bytes());
    wav.resize(44 + data_bytes as usize, 0);
    std::fs::write(path, wav).expect("write silent wav");
}

/// Writes one track and queues it with the Rust store the daemon runs on, then
/// closes it so the engine is the only connection left.
fn seed_one_track(path: &std::path::Path) {
    use kanariv_db::TrackRow;

    let store = kanariv_db::Store::open(path).expect("open the seeded store");
    let wav_path = std::env::temp_dir().join("kanariv-bridge-seed.wav");
    write_silent_wav(&wav_path);
    let file = wav_path.to_string_lossy().replace('\\', "/");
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

/// The three queue-state entries the daemon calls after it edits rows through storage:
/// `shufflePermFor` is what its playback listing orders by, and the two note calls are the
/// only thing that keeps that permutation the same length as the queue. A void call has no
/// reply to assert on, so the permutation itself is the assertion.
#[test]
fn the_engine_permutation_follows_the_queue() {
    let path = scratch_db("perm");
    let _ = std::fs::remove_file(&path);
    add_tracks(&path, 0, 3);

    let mut host = CoreHost::create();
    host.attach(path.to_str().expect("utf-8 temp path"))
        .expect("attach the seeded database");
    assert!(
        host.shuffle_perm(1).is_empty(),
        "with shuffle off no permutation applies"
    );

    host.set_shuffle(true).expect("set_shuffle");
    let perm = host.shuffle_perm(1);
    assert_eq!(perm.len(), 3, "one entry per queued row");
    assert_eq!(covered(&perm), vec![0, 1, 2], "a permutation, not a sample");
    assert!(
        host.status().expect("status").shuffle,
        "the mode is the engine's own, not a mirror of the caller's"
    );

    // Rows appended behind the engine's back, which is what the daemon's `queue add` does
    // to a queue it owns through storage; the note is what grows the permutation to match.
    add_tracks(&path, 3, 2);
    host.note_enqueued(1, 2);
    let perm = host.shuffle_perm(1);
    assert_eq!(perm.len(), 5, "the append reached the engine");
    assert_eq!(covered(&perm), vec![0, 1, 2, 3, 4]);

    host.note_queue_moved(1, 0, 4);
    let perm = host.shuffle_perm(1);
    assert_eq!(perm.len(), 5, "a move remaps, it never grows");
    assert_eq!(
        covered(&perm),
        vec![0, 1, 2, 3, 4],
        "and stays a permutation"
    );

    host.set_shuffle(false).expect("set_shuffle off");
    assert!(
        host.shuffle_perm(1).is_empty(),
        "shuffle off stops the permutation applying, which is how the daemon knows to list
         tracks in insertion order"
    );
    host.shutdown();
    let _ = std::fs::remove_file(&path);
}

/// Sorted, deduplicated copy: what matters about a permutation here is its coverage, not
/// the order `std::random_device` gave it.
fn covered(perm: &[i64]) -> Vec<i64> {
    let mut out = perm.to_vec();
    out.sort_unstable();
    out.dedup();
    out
}

/// Queues `count` tracks starting at `first`, on a second connection to the same file, and
/// closes it again. The engine reads the queue through its own storage port, so this is the
/// shape of a daemon-side mutation.
fn add_tracks(path: &std::path::Path, first: u32, count: u32) {
    use kanariv_db::{Store, TrackRow};

    let store = Store::open(path).expect("open the store");
    for index in first..first + count {
        let file = format!("C:/kanariv-bridge-{index}.wav");
        let mut fingerprint = [0_u8; 32];
        for (slot, byte) in fingerprint.iter_mut().zip(file.bytes()) {
            *slot = byte;
        }
        let id = store
            .insert_track(&TrackRow {
                path: file,
                title: format!("Bridge seed {index}"),
                artist: "kanariv".to_string(),
                album: "spike".to_string(),
                duration: 10.0,
                fingerprint,
                ..TrackRow::default()
            })
            .expect("seed track");
        store.enqueue(1, id, -1).expect("queue the seed");
    }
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
