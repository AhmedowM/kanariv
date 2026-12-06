//! The daemon with a real C++ engine attached through `kanariv-core-bridge`.
//!
//! Built only with `--features core` (see `Cargo.toml`): the bridge links a release-CRT
//! C++ tree, so every other gate keeps running against the state-only mirror. What these
//! tests are for is the ownership rule the bridge introduces -- the engine decides state,
//! position, duration, track and volume, and the daemon's replies report its answer rather
//! than its own clock -- so each one asserts on a `status` field the mirror cannot fake.
//!
//! Playback runs in the engine's `allowSimulatedPlayback` mode: a wall-clock position and a
//! silent backend, which is how a device-less host exercises the whole transport path. The
//! tracks are real silent WAV files, because the engine's duration and seek come from the
//! decoder rather than from the library row.

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;

use kanariv_db::{Store, TrackRow};
use kanariv_ipc::model::RepeatMode;
use kanariv_ipc::{Command, Connection, Payload, PlaybackState, Reply, Service, StatusCode};
use kanariv_service::{CoreMode, Daemon, Options};

/// A third of a second of silence at 8 kHz mono: enough length for a seek to land inside
/// the track and a clamp to bite.
const TRACK_SECONDS: f64 = 3.0;

/// While playing, the simulated clock keeps advancing across OS scheduling
/// jitter between `pipeline_->seek()` and `sync_playback()` reading the clock.
fn near_running(actual: f64, want: f64) -> bool {
    actual >= want - 0.1 && actual < want + 0.75
}

/// Position and duration cross a millisecond boundary, and a simulated clock keeps running
/// while the reply is built, so a tenth of a second is the tightest honest comparison.
fn near(actual: f64, want: f64) -> bool {
    (actual - want).abs() < 0.1
}

fn root_for(tag: &str) -> PathBuf {
    static SERIAL: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
    let serial = SERIAL.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    let root = std::env::temp_dir().join(format!(
        "kanariv-core-{tag}-{}-{serial}",
        std::process::id()
    ));
    // Windows recycles pids, so this name can already hold a previous run's
    // database, engine record, or `.state.json`.
    let _ = fs::remove_dir_all(&root);
    root
}

fn options(root: &Path, core: CoreMode) -> Options {
    let _ = fs::create_dir_all(root);
    Options {
        db_path: root.join("library.db"),
        socket_path: String::new(),
        pid_path: root.join("kanariv.pid"),
        lock_path: root.join("kanariv.lock"),
        config_path: root.join("config.json"),
        version: "2.0.0".to_string(),
        repeat_default: RepeatMode::Off,
        core,
        log_level: 2,
    }
}

/// `writeSilentWav` from `tests/test_engine_gapless.cpp`: a real PCM16 file the decoder
/// opens, so the engine's duration is its own measurement and not the row's claim.
fn write_silent_wav(path: &Path, seconds: f64) {
    let rate = 8000.0;
    write_silent_wav_frames(path, (rate * seconds) as u32);
}

fn write_silent_wav_frames(path: &Path, frames: u32) {
    let rate: u32 = 8000;
    let data = frames * 2;
    let mut file = fs::File::create(path).expect("wav");
    let put16 = |file: &mut fs::File, value: u16| {
        file.write_all(&(value.to_le_bytes())).expect("wav");
    };
    let put32 = |file: &mut fs::File, value: u32| {
        file.write_all(&value.to_le_bytes()).expect("wav");
    };
    file.write_all(b"RIFF").expect("wav");
    put32(&mut file, 36 + data);
    file.write_all(b"WAVE").expect("wav");
    file.write_all(b"fmt ").expect("wav");
    put32(&mut file, 16);
    put16(&mut file, 1); // PCM
    put16(&mut file, 1); // mono
    put32(&mut file, rate);
    put32(&mut file, rate * 2); // byte rate
    put16(&mut file, 2); // block align
    put16(&mut file, 16); // bits
    file.write_all(b"data").expect("wav");
    put32(&mut file, data);
    // Zero samples: silence, and a writer that cannot be mistaken for a codec.
    let mut remaining = data;
    let chunk = [0_u8; 4096];
    while remaining > 0 {
        let take = usize::try_from(remaining.min(chunk.len() as u32)).expect("chunk");
        file.write_all(&chunk[..take]).expect("wav");
        remaining -= take as u32;
    }
}

/// A daemon over a library of three silent tracks, queued in order in queue 1.
fn world(tag: &str, core: CoreMode) -> (PathBuf, Daemon, Vec<i64>) {
    world_n(tag, core, 3)
}

/// The same with `count` tracks. The listing test wants six so that an identity
/// permutation is a coincidence rather than the likely answer.
fn world_n(tag: &str, core: CoreMode, count: u32) -> (PathBuf, Daemon, Vec<i64>) {
    let root = root_for(tag);
    let _ = fs::create_dir_all(&root);
    let db = root.join("library.db");
    let ids = {
        let store = Store::open(&db).expect("store");
        let mut ids = Vec::new();
        for index in 0..count {
            let file = root.join(format!("track{index}.wav"));
            write_silent_wav(&file, TRACK_SECONDS);
            let path = file.to_string_lossy().replace('\\', "/");
            let mut fingerprint = [0_u8; 32];
            // Folded, not truncated: a temp root is longer than the key, so the first
            // 32 bytes of every path here are identical.
            for (index, byte) in path.bytes().enumerate() {
                fingerprint[index % 32] ^= byte;
            }
            let id = store
                .insert_track(&TrackRow {
                    path,
                    title: format!("Track {index}"),
                    artist: "Ann".to_string(),
                    album: "Album".to_string(),
                    duration: TRACK_SECONDS,
                    fingerprint,
                    ..TrackRow::default()
                })
                .expect("seed track");
            store.enqueue(1, id, -1).expect("enqueue");
            ids.push(id);
        }
        ids
    };
    let daemon = Daemon::new(
        options(&root, core),
        Some(Store::open(&db).expect("daemon store")),
    );
    (root, daemon, ids)
}

fn device_world(tag: &str, core: CoreMode) -> (PathBuf, Daemon) {
    let root = root_for(tag);
    let daemon = Daemon::new(options(&root, core), None);
    (root, daemon)
}

fn ask(daemon: &Daemon, command: &Command) -> Reply {
    for attempt in 0..6 {
        match daemon.dispatch(command) {
            Ok(value) => return Payload::from_json(&value).expect("payload").reply,
            Err(err) if err.code == StatusCode::Busy && attempt < 5 => {
                std::thread::sleep(Duration::from_millis(50));
            }
            Err(err) => panic!("reply: {err:?}"),
        }
    }
    unreachable!()
}

fn fail(daemon: &Daemon, command: &Command) -> (StatusCode, String) {
    let err = daemon.dispatch(command).expect_err("error");
    (err.code, err.message)
}

fn status(daemon: &Daemon) -> kanariv_ipc::Status {
    let Reply::Status(status) = ask(daemon, &Command::StatusReq) else {
        panic!("status reply");
    };
    status
}

/// The `transition` word is part of the reply contract, so the helpers read it back rather
/// than trusting the handler's call site.
fn play(daemon: &Daemon) -> kanariv_ipc::Status {
    let Reply::Status(status) = ask(daemon, &Command::Play) else {
        panic!("play answers with a status");
    };
    status
}

/// The default mode, in a binary that *can* attach an engine: nothing about the mirror's
/// old answers changes, and the transport stays with the phase that owns it.
#[test]
fn a_core_capable_daemon_still_runs_without_a_core() {
    let (_root, daemon, _ids) = world("off", CoreMode::Off);
    let (code, message) = fail(&daemon, &Command::Play);
    assert_eq!(code, StatusCode::Unsupported);
    assert!(
        message.contains("without the engine"),
        "the off mode keeps the pre-bridge wording: {message}"
    );
    assert_eq!(status(&daemon).state, PlaybackState::Stopped);
    // The bridge is compiled in, but Off still has no facade host for device calls.
    let (code, message) = fail(&daemon, &Command::DeviceList);
    assert_eq!(code, StatusCode::Unsupported);
    assert!(message.contains("core bridge"), "{message}");

    let (code, message) = fail(
        &daemon,
        &Command::LibraryScan {
            path: Some(String::new()),
            full_hash: false,
        },
    );
    assert_eq!(code, StatusCode::Unsupported);
    assert!(message.contains("file probe"), "{message}");
}

#[test]
fn device_list_and_set_use_the_cpp_enumeration_and_persist_the_match() {
    let (root, daemon) = device_world("devices", CoreMode::Simulated);
    let Reply::Devices(devices) = ask(&daemon, &Command::DeviceList) else {
        panic!("device list reply");
    };
    let value = |key: &str| {
        kanariv_service::config::get(&root.join("config.json"), key).expect("config value")
    };

    if let Some(device) = devices.first() {
        assert!(matches!(
            ask(
                &daemon,
                &Command::DeviceSet {
                    id: device.id.clone()
                }
            ),
            Reply::Empty
        ));
        assert_eq!(value("device"), device.id);
        assert_eq!(value("deviceName"), device.name);

        assert!(matches!(
            ask(
                &daemon,
                &Command::DeviceSet {
                    id: device.name.clone()
                }
            ),
            Reply::Empty
        ));
        assert_eq!(value("device"), device.id);
        assert_eq!(value("deviceName"), device.name);

        assert!(matches!(
            ask(
                &daemon,
                &Command::DeviceSet {
                    id: "0".to_string()
                }
            ),
            Reply::Empty
        ));
        assert_eq!(value("device"), devices[0].id);
        assert_eq!(value("deviceName"), devices[0].name);
    }

    let (code, message) = fail(
        &daemon,
        &Command::DeviceSet {
            id: "definitely-not-a-device".to_string(),
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "device not found: definitely-not-a-device");
}

#[test]
fn device_test_uses_config_but_a_bad_read_falls_back_to_auto() {
    let (root, daemon) = device_world("device-test", CoreMode::Simulated);
    let Reply::Devices(devices) = ask(&daemon, &Command::DeviceList) else {
        panic!("device list reply");
    };
    if let Some(device) = devices.first() {
        assert!(matches!(
            ask(
                &daemon,
                &Command::DeviceSet {
                    id: device.id.clone()
                }
            ),
            Reply::Empty
        ));
        assert!(matches!(
            ask(
                &daemon,
                &Command::DeviceTest {
                    id: None,
                    tone: false
                }
            ),
            Reply::Empty
        ));
    }

    fs::write(root.join("config.json"), "{oops").expect("corrupt config");
    assert!(matches!(
        ask(
            &daemon,
            &Command::DeviceTest {
                id: None,
                tone: false
            }
        ),
        Reply::Empty
    ));
    assert!(matches!(
        ask(
            &daemon,
            &Command::DeviceTest {
                id: Some("auto".to_string()),
                tone: false
            }
        ),
        Reply::Empty
    ));

    let (code, message) = fail(
        &daemon,
        &Command::DeviceTest {
            id: Some("definitely-not-a-device".to_string()),
            tone: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "device not found: definitely-not-a-device");
}

/// The headline of milestone 4: the queue the Rust store wrote plays through the C++
/// engine, and the daemon reports the engine's state, track and duration.
#[test]
fn an_attached_engine_answers_play_and_stop() {
    let (_root, daemon, ids) = world("play", CoreMode::Simulated);
    let started = play(&daemon);
    assert_eq!(started.state, PlaybackState::Playing, "play starts");
    assert_eq!(started.transition, "started");
    assert!(
        ids.contains(&started.track_id),
        "the engine picked a track from the queue the Rust store wrote: {}",
        started.track_id
    );
    assert!(
        near(started.dur, TRACK_SECONDS),
        "the duration comes from the decoder: {}",
        started.dur
    );
    std::thread::sleep(Duration::from_millis(300));
    assert!(
        status(&daemon).pos > 0.0,
        "the engine's clock, not the daemon's, is what a client reads"
    );

    let Reply::Status(stopped) = ask(&daemon, &Command::Stop) else {
        panic!("stop answers with a status");
    };
    assert_eq!(stopped.state, PlaybackState::Stopped);
    assert!(
        stopped.pos < 0.05,
        "stop rewinds the clock: {}",
        stopped.pos
    );
    // `buildStatus` publishes `engine.currentTrackId()` with no stop-time clear, so the
    // stopped session still names the track it just released -- which is what makes the
    // next `play` a resume of that track rather than a fresh start.
    assert_eq!(stopped.track_id, started.track_id);

    // A mutating command bumps the status sequence, which is what a parked `StatusWait`
    // waits for (S5); a read does not.
    let before = daemon.state().sequence.load(Ordering::Acquire);
    ask(&daemon, &Command::StatusReq);
    assert_eq!(
        daemon.state().sequence.load(Ordering::Acquire),
        before,
        "a pure read must not wake the watch"
    );
}

/// `handle(Resume)`'s forgiving form, resolved by the engine's own state: pause resumes,
/// and a resume while already playing is a success the reply labels.
#[test]
fn pause_and_resume_follow_the_engine() {
    let (_root, daemon, _ids) = world("pause", CoreMode::Simulated);
    play(&daemon);
    let Reply::Status(paused) = ask(&daemon, &Command::Pause) else {
        panic!("pause answers with a status");
    };
    assert_eq!(paused.state, PlaybackState::Paused);
    let held = paused.pos;

    std::thread::sleep(Duration::from_millis(200));
    assert!(
        near(status(&daemon).pos, held),
        "a paused engine does not advance the playhead a client reads"
    );

    let Reply::Status(resumed) = ask(&daemon, &Command::Resume) else {
        panic!("resume answers with a status");
    };
    assert_eq!(resumed.state, PlaybackState::Playing);
    assert_eq!(resumed.transition, "resumed");

    let Reply::Status(again) = ask(&daemon, &Command::Resume) else {
        panic!("resume answers with a status");
    };
    assert_eq!(again.transition, "already_playing");
    assert_eq!(again.state, PlaybackState::Playing);
}

/// Seek, its relative form, and the two invalid arguments, all of which the C++ answers
/// before the engine ever sees them.
#[test]
fn the_engine_clamps_what_the_daemon_reports() {
    let (_root, daemon, _ids) = world("seek", CoreMode::Simulated);
    play(&daemon);

    let Reply::Status(seeked) = ask(&daemon, &Command::Seek { seconds: 1.0 }) else {
        panic!("seek answers with a status");
    };
    assert!(near_running(seeked.pos, 1.0), "seek lands: {}", seeked.pos);

    // Back further than the head: the C++ resolves the base and clamps under the dispatch
    // lock, so the reply is 0 rather than a negative position.
    let Reply::Status(clamped) = ask(&daemon, &Command::SeekBy { delta: -60.0 }) else {
        panic!("seek --by answers with a status");
    };
    assert!(
        clamped.pos < 0.75,
        "a relative seek cannot pass the head: {}",
        clamped.pos
    );

    // A relative seek is not a claim about direction: only a delta that is not a number is
    // an argument error, and a negative one is the whole point of the form -- resolve
    // against the live position, then clamp at the head.
    let Reply::Status(back) = ask(&daemon, &Command::Seek { seconds: 2.0 }) else {
        panic!("seek answers with a status");
    };
    assert!(near_running(back.pos, 2.0), "seek lands: {}", back.pos);
    let Reply::Status(back) = ask(&daemon, &Command::SeekBy { delta: -1.0 }) else {
        panic!("a negative delta is a seek, not an error");
    };
    assert!(near_running(back.pos, 1.0), "relative seek: {}", back.pos);

    for (command, message) in [
        (Command::Seek { seconds: -1.0 }, "seek: invalid seconds"),
        (Command::Seek { seconds: f64::NAN }, "seek: invalid seconds"),
        (Command::SeekBy { delta: f64::NAN }, "seek: invalid delta"),
    ] {
        let (code, text) = fail(&daemon, &command);
        assert_eq!(code, StatusCode::InvalidArg, "{command:?}");
        assert_eq!(text, message, "{command:?}");
    }
}

/// The engine walks the queue the daemon owns, so `next` and `prev` change the track the
/// client reads without the daemon touching its mirror.
#[test]
fn next_and_prev_walk_the_rust_queue() {
    let (_root, daemon, ids) = world("walk", CoreMode::Simulated);
    let first = play(&daemon).track_id;
    let Reply::Status(nexted) = ask(&daemon, &Command::Next) else {
        panic!("next answers with a status");
    };
    assert_eq!(nexted.state, PlaybackState::Playing);
    assert_ne!(nexted.track_id, first, "next advances");
    let Reply::Status(preved) = ask(&daemon, &Command::Prev) else {
        panic!("prev answers with a status");
    };
    assert!(
        ids.contains(&preved.track_id),
        "prev returns to a queued track: {}",
        preved.track_id
    );
}

/// `handle(Restart)`: the head of the current track while loaded, and the active queue when
/// stopped -- which is the one case the C++ treats as a start rather than a seek.
#[test]
fn restart_returns_to_the_head_or_starts_the_queue() {
    let (_root, daemon, ids) = world("restart", CoreMode::Simulated);
    play(&daemon);
    ask(&daemon, &Command::Seek { seconds: 2.0 });
    let Reply::Status(restarted) = ask(&daemon, &Command::Restart) else {
        panic!("restart answers with a status");
    };
    assert_eq!(restarted.state, PlaybackState::Playing);
    assert!(restarted.pos < 0.3, "restart begins at the head");
    assert!(ids.contains(&restarted.track_id));

    ask(&daemon, &Command::Stop);
    let Reply::Status(again) = ask(&daemon, &Command::Restart) else {
        panic!("restart answers with a status");
    };
    assert_eq!(
        again.state,
        PlaybackState::Playing,
        "stopped restart starts"
    );
    assert!(again.track_id > 0);
}

/// `handle(BookmarkGoto)`: the storage half resolves the bookmark in Rust, the engine half
/// plays that track and moves to the saved position.
#[test]
fn a_bookmark_goto_lands_where_the_engine_put_it() {
    let (_root, daemon, ids) = world("bookmark", CoreMode::Simulated);
    let target = ids[2];
    let bookmark = {
        let store = Store::open(daemon.options().db_path.clone()).expect("probe");
        store
            .bookmark_add(target, 1500, "middle")
            .expect("bookmark");
        store.list_bookmarks(target).expect("list")[0].id
    };
    let Reply::Status(gone) = ask(&daemon, &Command::BookmarkGoto { id: bookmark }) else {
        panic!("bookmark goto answers with a status");
    };
    assert_eq!(gone.state, PlaybackState::Playing);
    assert_eq!(gone.track_id, target, "goto loads the bookmarked track");
    assert!(
        gone.pos >= 1.4 && gone.pos < 3.0,
        "and moves to the mark: {}",
        gone.pos
    );

    let (code, message) = fail(&daemon, &Command::BookmarkGoto { id: 9999 });
    assert_eq!(code, StatusCode::NotFound);
    assert!(
        !message.contains("without the engine"),
        "a missing bookmark is the storage's answer, not the missing-core one: {message}"
    );
}

/// With an engine attached the level is the engine's, and the reply and the following
/// `status` agree because the daemon adopts rather than guesses.
#[test]
fn a_volume_change_lands_on_the_engine() {
    let (_root, daemon, _ids) = world("volume", CoreMode::Simulated);
    let Reply::VolumeInfo { vol, muted } = ask(
        &daemon,
        &Command::VolumeSet {
            level: Some(40.0),
            mute: None,
            delta_pct: None,
        },
    ) else {
        panic!("volume answers with its own record");
    };
    assert!(!muted);
    assert!(near(f64::from(vol), 0.4), "engine level: {vol}");
    assert!(
        near(f64::from(status(&daemon).vol), 0.4),
        "the mirror reports the engine's level"
    );

    let Reply::VolumeInfo { vol, muted } = ask(
        &daemon,
        &Command::VolumeSet {
            level: None,
            mute: Some(true),
            delta_pct: None,
        },
    ) else {
        panic!("volume answers with its own record");
    };
    assert!(muted, "zero is mute");
    assert!(vol.abs() < f32::EPSILON);
    let Reply::VolumeInfo { vol, .. } = ask(
        &daemon,
        &Command::VolumeSet {
            level: None,
            mute: Some(false),
            delta_pct: None,
        },
    ) else {
        panic!("volume answers with its own record");
    };
    assert!(
        near(f64::from(vol), 0.4),
        "an unmute restores the engine's pre-mute level: {vol}"
    );
}

/// The ownership rule, end to end: a daemon started with a core does not write the engine
/// record itself, so what survives a shutdown is what the C++ `Engine::shutdown` persisted
/// through the storage port.
#[test]
fn the_engine_owns_the_record_the_daemon_restarts_from() {
    let root = root_for("sidecar");
    let _ = fs::create_dir_all(&root);
    let db = root.join("library.db");
    let socket = test_endpoint("sidecar");
    let opts = Options {
        db_path: db.clone(),
        socket_path: socket.clone(),
        pid_path: root.join("kanariv.pid"),
        lock_path: root.join("kanariv.lock"),
        config_path: root.join("config.json"),
        version: "2.0.0".to_string(),
        repeat_default: RepeatMode::Off,
        core: CoreMode::Simulated,
        log_level: 2,
    };
    let seed = Store::open(&db).expect("seed store");
    let file = root.join("track.wav");
    write_silent_wav(&file, TRACK_SECONDS);
    let path = file.to_string_lossy().replace('\\', "/");
    let mut fingerprint = [0_u8; 32];
    for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
        *slot = byte;
    }
    let track = seed
        .insert_track(&TrackRow {
            path,
            duration: TRACK_SECONDS,
            fingerprint,
            ..TrackRow::default()
        })
        .expect("seed");
    seed.enqueue(1, track, -1).expect("enqueue");
    drop(seed);

    let stop = Arc::new(AtomicBool::new(false));
    let runner_stop = Arc::clone(&stop);
    let runner = std::thread::spawn(move || {
        kanariv_service::run(opts, Some(Store::open(&db).expect("store")), &runner_stop)
    });
    let mut reachable = false;
    for _ in 0..100 {
        if Connection::connect(&socket).is_ok() {
            reachable = true;
            break;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    assert!(reachable, "the listener must come up");

    ask_over(&socket, &Command::Play);
    ask_over(
        &socket,
        &Command::VolumeSet {
            level: Some(40.0),
            mute: None,
            delta_pct: None,
        },
    );
    ask_over(&socket, &Command::Shutdown);
    runner.join().expect("run returns").expect("clean exit");

    let text = fs::read_to_string(root.join("library.db.state.json"))
        .expect("the engine wrote its record");
    let record: serde_json::Value = serde_json::from_str(&text).expect("parses");
    assert!(
        near(record["volume"].as_f64().expect("a volume"), 0.4),
        "the shutdown write came from the engine: {text}"
    );
}

/// `handle(QueueShuffle)` and `handle(QueueRepeat)` are engine calls in the C++ service, so
/// a core-backed daemon hands them over rather than only mirroring them. The witness is a
/// later transport command: `play` adopts the engine's settings, so a mode the engine never
/// heard about reads back as the engine's value, not as the mirror's.
#[test]
fn the_engine_owns_the_queue_settings() {
    let (_root, daemon, _ids) = world("settings", CoreMode::Simulated);
    ask(&daemon, &Command::QueueShuffle { on: Some(true) });
    ask(
        &daemon,
        &Command::QueueRepeat {
            mode: Some(RepeatMode::One),
        },
    );
    let started = play(&daemon);
    assert!(started.shuffle, "setShuffle reached the engine");
    assert_eq!(
        started.repeat,
        RepeatMode::One,
        "setRepeat reached the engine"
    );

    // `next` is the user's skip, so it advances even with repeat-one loaded -- the engine's
    // one keeps a track at its natural end, not under a client that asked for the next one.
    // The mode is therefore asserted on the reply the engine answered, not through it.
    let first = started.track_id;
    let Reply::Status(nexted) = ask(&daemon, &Command::Next) else {
        panic!("next answers with a status");
    };
    assert_ne!(nexted.track_id, first, "an explicit next advances");
    assert!(nexted.shuffle);
    assert_eq!(nexted.repeat, RepeatMode::One);
    ask(
        &daemon,
        &Command::QueueRepeat {
            mode: Some(RepeatMode::Off),
        },
    );
    let Reply::Status(off) = ask(&daemon, &Command::Pause) else {
        panic!("pause answers with a status");
    };
    assert_eq!(
        off.repeat,
        RepeatMode::Off,
        "clearing the mode reaches the engine too"
    );
    assert!(off.shuffle, "and leaves the other one alone");
}

/// `handle(QueueSwitch)`: the active queue is engine state, and it is what the next `play`
/// reads -- a switch that only moved the mirror would still play queue one.
#[test]
fn switching_a_queue_switches_what_plays() {
    let (root, daemon, ids) = world("switch", CoreMode::Simulated);
    let (other, solo) = {
        let store = Store::open(root.join("library.db")).expect("probe");
        let file = root.join("track9.wav");
        write_silent_wav(&file, TRACK_SECONDS);
        let path = file.to_string_lossy().replace('\\', "/");
        let mut fingerprint = [0_u8; 32];
        for (index, byte) in path.bytes().enumerate() {
            fingerprint[index % 32] ^= byte;
        }
        let track = store
            .insert_track(&TrackRow {
                path,
                title: "Alone".to_string(),
                duration: TRACK_SECONDS,
                fingerprint,
                ..TrackRow::default()
            })
            .expect("solo track");
        let qid = store.create_queue("other", 1).expect("queue");
        store.enqueue(qid, track, -1).expect("enqueue");
        (qid, track)
    };
    assert!(
        !ids.contains(&solo),
        "the other queue holds a track of its own"
    );
    ask(&daemon, &Command::QueueSwitch { qid: other });
    let started = play(&daemon);
    assert_eq!(
        started.track_id, solo,
        "the engine switched its active queue, so `play` starts that one"
    );
}

/// The listing a client reads has to be the order the engine will play, which in core mode
/// means it comes from `shufflePermFor` rather than the mirror's own permutation. A
/// ten-row queue makes an identity permutation a one-in-3.6M coincidence, so the assertion
/// below is a real one: with shuffle on, the listing is reordered, and every row still
/// appears exactly once.
#[test]
fn the_playback_listing_follows_the_engine() {
    let (_root, daemon, ids) = world_n("listing", CoreMode::Simulated, 10);
    let plain = listed(&daemon, &ids);
    assert_eq!(
        plain, ids,
        "with shuffle off the listing is insertion order"
    );

    ask(&daemon, &Command::QueueShuffle { on: Some(true) });
    let shuffled = listed(&daemon, &ids);
    assert_eq!(
        {
            let mut sorted = shuffled.clone();
            sorted.sort_unstable();
            sorted
        },
        ids,
        "a shuffle reorders, it never drops or duplicates"
    );
    assert_ne!(shuffled, ids, "the engine built a permutation");
}

/// `queue list --order playback` as a list of track ids.
fn listed(daemon: &Daemon, ids: &[i64]) -> Vec<i64> {
    let Reply::QueueTracks(rows) = ask(
        daemon,
        &Command::QueueList {
            order: "playback".to_string(),
        },
    ) else {
        panic!("queue list answers with tracks");
    };
    assert_eq!(rows.len(), ids.len(), "every queued row is listed");
    rows.iter().map(|row| row.id).collect()
}

/// The writer is Rust `lofty` and the re-registration is the core's `FFmpeg` probe, so the
/// proof of the split is a row whose file bytes and measured columns moved together --
/// which neither half alone could do.
#[test]
fn a_tag_edit_writes_the_file_and_persists_what_it_measured() {
    let (root, daemon, ids) = world("tagedit", CoreMode::Simulated);
    let store = Store::open(root.join("library.db")).expect("probe");
    let before = store.get_track(ids[0]).expect("row");

    let Reply::Empty = ask(
        &daemon,
        &Command::TagEdit {
            id: ids[0],
            field: "title".to_string(),
            value: "Rewritten".to_string(),
        },
    ) else {
        panic!("tag edit answers empty, as the C++ does");
    };

    let after = store.get_track(ids[0]).expect("reread");
    assert_eq!(after.title, "Rewritten", "the merged field persists");
    assert!(
        after.size > before.size,
        "the tag chunk grew the file: {} over {}",
        after.size,
        before.size
    );
    assert_ne!(after.fingerprint, before.fingerprint, "it was re-hashed");
    assert!(near(after.duration, TRACK_SECONDS), "{after:?}");
    assert_eq!(after.sample_rate, 8000);
    assert_eq!(after.channels, 1);

    // Writing the same tags again is a no-op on the bytes, so the second measurement has
    // to agree with the first. A writer that appended instead of replaced would not.
    ask(
        &daemon,
        &Command::TagEdit {
            id: ids[0],
            field: "title".to_string(),
            value: "Rewritten".to_string(),
        },
    );
    let again = store.get_track(ids[0]).expect("third read");
    assert_eq!(again.fingerprint, after.fingerprint);
    assert_eq!(again.size, after.size);
}

/// The format gate runs before anything is released or written, and its text is the C++'s:
/// `tag edit` names only the extension, and both file and row are left as they were.
#[test]
fn a_tag_edit_refuses_a_format_the_writer_does_not_take() {
    let root = root_for("tagtxt");
    let _ = fs::create_dir_all(&root);
    let db = root.join("library.db");
    let file = root.join("note.txt");
    fs::write(&file, b"not audio at all").expect("txt");
    let path = file.to_string_lossy().replace('\\', "/");
    let id = {
        let store = Store::open(&db).expect("store");
        store
            .insert_track(&TrackRow {
                path,
                title: "Note".to_string(),
                duration: 1.0,
                ..TrackRow::default()
            })
            .expect("seed")
    };
    let daemon = Daemon::new(
        options(&root, CoreMode::Simulated),
        Some(Store::open(&db).expect("daemon store")),
    );

    let (code, message) = fail(
        &daemon,
        &Command::TagEdit {
            id,
            field: "title".to_string(),
            value: "Nope".to_string(),
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "tag write not supported for this format: .txt");
    assert_eq!(
        fs::read(&file).expect("reread"),
        b"not audio at all",
        "the file is untouched"
    );
    assert_eq!(
        Store::open(&db)
            .expect("probe")
            .get_track(id)
            .expect("row")
            .title,
        "Note",
        "and so is the row: the file is the source of truth"
    );
}

/// `tag batch` never throws: one bad entry is one line of the report, and the counts are
/// the reply. The entry texts are the C++'s, path included in the format refusal.
#[test]
fn a_tag_batch_reports_every_entry_on_its_own() {
    let (root, daemon, ids) = world("tagbatch", CoreMode::Simulated);
    let Reply::TagBatchEditResult {
        succeeded,
        failed,
        results,
    } = ask(
        &daemon,
        &Command::TagBatchEdit {
            dry_run: false,
            entries: vec![
                entry(Some(ids[0]), None, "artist", "Bob"),
                entry(Some(ids[1]), None, "mood", "x"),
                entry(None, Some("C:/nowhere.wav"), "title", "x"),
                entry(None, None, "title", "x"),
            ],
        },
    )
    else {
        panic!("tag batch answers with its own report");
    };
    assert_eq!((succeeded, failed), (1, 3));
    assert_eq!(results[0].id, Some(ids[0]));
    assert!(results[0].ok);
    assert_eq!(results[1].error, "invalid field: mood");
    assert_eq!(
        results[2].error,
        "track not found for path 'C:/nowhere.wav'"
    );
    assert_eq!(results[3].error, "no id or path specified");
    assert_eq!(results[3].field, "title");

    // A dry run validates exactly as far as it writes: the unknown field still fails, and
    // a good entry is reported ok without touching the row.
    let Reply::TagBatchEditResult {
        succeeded,
        failed,
        results,
    } = ask(
        &daemon,
        &Command::TagBatchEdit {
            dry_run: true,
            entries: vec![
                entry(Some(ids[2]), None, "genre", "Ambient"),
                entry(Some(ids[2]), None, "cover", "x"),
            ],
        },
    )
    else {
        panic!("a dry run answers with its report too");
    };
    assert_eq!((succeeded, failed), (1, 1));
    assert_eq!(results[1].error, "invalid field: cover");
    assert_eq!(
        Store::open(root.join("library.db"))
            .expect("probe")
            .get_track(ids[2])
            .expect("row")
            .genre,
        "",
        "a dry run writes nothing"
    );
}

/// The dance the C++ handler exists for: a playing track's file is held by the decoder, so
/// the write releases it, reopens it at the same position, and playback goes on.
#[test]
fn a_tag_edit_on_a_playing_track_leaves_it_playing() {
    let (_root, daemon, ids) = world("tagplay", CoreMode::Simulated);
    play(&daemon);
    let before = status(&daemon);
    assert_eq!(before.track_id, ids[0]);
    assert_eq!(before.state, PlaybackState::Playing);

    ask(
        &daemon,
        &Command::TagEdit {
            id: ids[0],
            field: "title".to_string(),
            value: "While playing".to_string(),
        },
    );

    let after = status(&daemon);
    assert_eq!(after.state, PlaybackState::Playing, "it was never stopped");
    assert_eq!(after.track_id, ids[0], "and never moved off the track");
    assert!(
        after.pos >= 0.0,
        "the reopen landed inside the track: {}",
        after.pos
    );
}

/// One `TagBatchEdit` assignment, spelled out because the wire carries both selectors.
fn entry(
    id: Option<i64>,
    path: Option<&str>,
    field: &str,
    value: &str,
) -> kanariv_ipc::TagBatchEditEntry {
    kanariv_ipc::TagBatchEditEntry {
        id,
        path: path.map(str::to_string),
        field: field.to_string(),
        value: value.to_string(),
    }
}

/// `playlist load --play` is the engine's switch plus its start. The C++ answers it with an
/// unclassified status -- `buildStatus`, not `statusAfterChange("started")` -- so that is
/// what this asserts too, alongside the queue id the new playlist landed on.
#[test]
fn playlist_load_play_starts_the_loaded_queue() {
    let (root, daemon, ids) = world("loadplay", CoreMode::Simulated);
    let pid = {
        let store = Store::open(root.join("library.db")).expect("probe");
        store
            .create_playlist_from_tracks("mix", &[ids[2]])
            .expect("playlist")
    };
    let Reply::PlaylistLoaded { queue_id, status } = ask(
        &daemon,
        &Command::PlaylistLoad {
            pid,
            play: true,
            replace: false,
        },
    ) else {
        panic!("playlist load answers with its own record");
    };
    assert!(
        queue_id > 1,
        "the non-replacing form creates a queue: {queue_id}"
    );
    assert_eq!(status.state, PlaybackState::Playing);
    assert_eq!(
        status.track_id, ids[2],
        "the engine switched to the queue the daemon just loaded"
    );
    assert_eq!(status.transition, "", "and the reply is unclassified");
    assert_eq!(status.q_size, 1);
}

/// `ensureLibraryTrack`, which is what `queue add <path>` and `playlist add <path>` send for a
/// file the library has never seen: the row is built, enqueued, and reported in one command.
/// The same command on a core-less daemon refuses with the probe's name, which
/// `a_path_already_in_the_library_adds_the_row_the_cpp_would_return` pins.
#[test]
fn with_a_core_a_new_file_joins_the_library_and_the_queue() {
    let (root, daemon, ids) = world("queue-add", CoreMode::Simulated);
    let file = root.join("unseen.wav");
    // 4 seconds, because a fingerprint is content plus size: equal to a seeded track would
    // dedupe onto that row and the command would report a duplicate rather than a new file.
    write_silent_wav(&file, 4.0);
    let generic = file.to_string_lossy().replace('\\', "/");
    let Reply::QueueAddReport { items } = ask(
        &daemon,
        &Command::QueueAdd {
            query: generic.clone(),
            search: false,
        },
    ) else {
        panic!("report");
    };
    assert_eq!(items.len(), 1);
    assert_eq!(items[0].status, "added", "{:?}", items[0].detail);
    let track = items[0].track.as_ref().expect("the new row");
    assert_eq!(
        track.id,
        ids.len() as i64 + 1,
        "the next id in a fresh library"
    );
    assert_eq!(track.path, generic);
    assert!(near(track.duration, 4.0), "duration {}", track.duration);
    assert!(
        !near(track.duration, TRACK_SECONDS),
        "the report is the new file, not a seeded one"
    );

    // And it is queued, which is the point of the command.
    let store = Store::open(root.join("library.db")).expect("reopen");
    let queued: Vec<i64> = store
        .queue_tracks(1)
        .expect("queue")
        .iter()
        .map(|row| row.id)
        .collect();
    assert!(queued.contains(&track.id), "queued ids: {queued:?}");
}

/// `Reply::Empty` carries no `PartialEq`, so the reply is matched rather than compared.
fn is_empty(reply: &Reply) -> bool {
    matches!(reply, Reply::Empty)
}

/// `handle(LibraryAdd)` of a file the library has never seen: the row's measured half comes
/// from the core's probe -- the BLAKE3 fingerprint, the stat, the decoder's duration -- and its
/// text half from `lofty`, which is the split the tag writes established.
#[test]
fn library_add_records_what_the_core_measured_and_lofty_read() {
    let (root, daemon, _ids) = world("add", CoreMode::Simulated);
    let file = root.join("fresh.wav");
    write_silent_wav(&file, 2.0);
    // The native spelling, so the reply proves the row is stored generic.
    let native = file.to_string_lossy().into_owned();
    let generic = native.replace('\\', "/");
    assert!(is_empty(&ask(
        &daemon,
        &Command::LibraryAdd {
            path: native.clone(),
            recursive: false
        }
    )));

    let store = Store::open(root.join("library.db")).expect("reopen");
    let row = store.find_by_path(&generic).expect("added row");
    assert_eq!(
        row.size,
        i64::try_from(fs::metadata(&file).expect("stat").len()).expect("size")
    );
    // Linux libstdc++ file_time_type uses a 2174-01-01 epoch, so current files have negative mtime.
    assert_ne!(
        row.mtime, 0,
        "the stat's write time, not a clock the daemon made up"
    );
    assert!(near(row.duration, 2.0), "duration {}", row.duration);
    assert_eq!((row.sample_rate, row.channels), (8000, 1));
    assert_ne!(
        row.fingerprint, [0_u8; 32],
        "an added row carries a real fingerprint"
    );
    assert_eq!(row.title, "", "a silent WAV has no tag text to read");

    // A second add of the same file is the row the library already had, not a failure.
    assert!(is_empty(&ask(
        &daemon,
        &Command::LibraryAdd {
            path: native,
            recursive: false
        }
    )));
    let again = Store::open(root.join("library.db")).expect("reopen again");
    assert_eq!(
        again.find_by_path(&generic).expect("still one row").id,
        row.id
    );
}

/// The three refusals `handle(LibraryAdd)` produces before it opens a file, in its order.
#[test]
fn library_add_refuses_before_it_probes() {
    let (root, daemon, _ids) = world("add-refuse", CoreMode::Simulated);
    let (code, message) = fail(
        &daemon,
        &Command::LibraryAdd {
            path: String::new(),
            recursive: false,
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "library add: missing path");

    let (code, message) = fail(
        &daemon,
        &Command::LibraryAdd {
            path: (root.join("nowhere.wav")).to_string_lossy().into_owned(),
            recursive: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert!(message.starts_with("path not found: "), "{message}");

    // An extension the media layer does not take is `Unsupported` with the generic path, and
    // it is refused before the probe runs: the C++ gates on `hasAudioExt` first.
    let text = root.join("notes.txt");
    fs::write(&text, b"not audio").expect("fixture");
    let (code, message) = fail(
        &daemon,
        &Command::LibraryAdd {
            path: text.to_string_lossy().into_owned(),
            recursive: false,
        },
    );
    assert_eq!(code, StatusCode::Unsupported);
    assert_eq!(
        message,
        format!(
            "unsupported file type: {}",
            text.to_string_lossy().replace('\\', "/")
        )
    );
}

/// A directory walk: audio files in and under it become rows, a non-audio file is skipped
/// rather than ending the walk, and `recursive: false` stays at one level.
#[test]
fn library_add_walks_a_directory_the_way_the_iterator_does() {
    let (root, daemon, _ids) = world("add-dir", CoreMode::Simulated);
    let dir = root.join("music");
    let deep = dir.join("deeper");
    fs::create_dir_all(&deep).expect("dirs");
    // Distinct lengths, because a fingerprint is content and size: two identical silent
    // WAVs are the same track to the library, and the walk would dedupe one away.
    write_silent_wav(&dir.join("one.wav"), 1.0);
    fs::write(dir.join("notes.txt"), b"skipped").expect("fixture");
    write_silent_wav(&deep.join("two.wav"), 2.0);

    assert!(is_empty(&ask(
        &daemon,
        &Command::LibraryAdd {
            path: dir.to_string_lossy().into_owned(),
            recursive: true
        }
    )));
    let store = Store::open(root.join("library.db")).expect("reopen");
    let count = |name: &str| {
        store
            .find_by_path(&dir.join(name).to_string_lossy().replace('\\', "/"))
            .is_ok()
    };
    assert!(
        count("one.wav") && count("deeper/two.wav"),
        "a recursive walk reaches both"
    );
    // The flat walk sees only the top level.
    let dir2 = root.join("flat");
    fs::create_dir_all(dir2.join("sub")).expect("dirs");
    write_silent_wav(&dir2.join("a.wav"), 3.0);
    write_silent_wav(&dir2.join("sub/b.wav"), 4.0);
    assert!(is_empty(&ask(
        &daemon,
        &Command::LibraryAdd {
            path: dir2.to_string_lossy().into_owned(),
            recursive: false
        }
    )));
    let store = Store::open(root.join("library.db")).expect("reopen again");
    assert!(store
        .find_by_path(&dir2.join("a.wav").to_string_lossy().replace('\\', "/"))
        .is_ok());
    assert!(
        store
            .find_by_path(&dir2.join("sub/b.wav").to_string_lossy().replace('\\', "/"))
            .is_err(),
        "a non-recursive walk does not descend"
    );
}

fn scan_reply(daemon: &Daemon, path: Option<String>, full_hash: bool) -> Reply {
    ask(daemon, &Command::LibraryScan { path, full_hash })
}

fn scan_added(reply: &Reply) -> u64 {
    let Reply::ScanReport { added } = reply else {
        panic!("scan report");
    };
    *added
}

/// The unmatched-root fallback inserts real measured rows, skips unchanged files on a repeat,
/// and reports a missing directory as an empty successful scan.
#[test]
fn library_scan_direct_inserts_and_repeats_without_duplicates() {
    let (root, daemon, _ids) = world("scan-direct", CoreMode::Simulated);
    let dir = root.join("direct");
    fs::create_dir_all(dir.join("nested")).expect("scan dirs");
    write_silent_wav(&dir.join("one.wav"), 1.0);
    write_silent_wav(&dir.join("nested/two.wav"), 2.0);
    fs::write(dir.join("notes.txt"), b"not audio").expect("fixture");
    let native = dir.to_string_lossy().into_owned();

    assert_eq!(
        scan_added(&scan_reply(&daemon, Some(native.clone()), false)),
        2
    );
    let store = Store::open(root.join("library.db")).expect("reopen");
    let one = store
        .find_by_path(&dir.join("one.wav").to_string_lossy().replace('\\', "/"))
        .expect("top-level row");
    assert!(near(one.duration, 1.0), "duration {}", one.duration);
    assert_eq!((one.sample_rate, one.channels), (8000, 1));
    assert_ne!(one.fingerprint, [0; 32]);
    assert!(store
        .find_by_path(
            &dir.join("nested/two.wav")
                .to_string_lossy()
                .replace('\\', "/")
        )
        .is_ok());

    assert_eq!(scan_added(&scan_reply(&daemon, Some(native), false)), 0);
    assert_eq!(
        Store::open(root.join("library.db"))
            .expect("reopen again")
            .count_tracks()
            .expect("count"),
        5,
        "three seeded tracks plus the two scanned rows"
    );

    assert_eq!(
        scan_added(&scan_reply(
            &daemon,
            Some(root.join("missing").to_string_lossy().into_owned()),
            false,
        )),
        0
    );
}

/// A configured root follows the upsert path: it preserves user-owned columns, remeasures a
/// rewritten file, and advances the library's `last_scanned` marker even on a no-op scan.
#[test]
fn library_scan_configured_updates_the_existing_row_and_touches_the_library() {
    let (root, daemon, _ids) = world("scan-configured", CoreMode::Simulated);
    let dir = root.join("configured");
    fs::create_dir_all(&dir).expect("scan dir");
    let file = dir.join("one.wav");
    write_silent_wav(&file, 1.0);
    let native = dir.to_string_lossy().into_owned();
    let generic = file.to_string_lossy().replace('\\', "/");
    let scan = |full_hash| {
        ask(
            &daemon,
            &Command::LibraryScan {
                path: Some(native.clone()),
                full_hash,
            },
        )
    };

    {
        let store = Store::open(root.join("library.db")).expect("configure store");
        store
            .connection()
            .execute(
                "UPDATE libraries SET path=?, name=? WHERE id=1",
                [native.replace('\\', "/"), "configured".to_string()],
            )
            .expect("configure root");
    }
    assert_eq!(scan_added(&scan(false)), 1, "configured insert");
    assert_eq!(scan_added(&scan(false)), 0, "unchanged skip after probe");
    let id = {
        let store = Store::open(root.join("library.db")).expect("read inserted row");
        let row = store.find_by_path(&generic).expect("scanned row");
        store.set_rating(row.id, 5).expect("user-owned rating");
        store
            .connection()
            .execute(
                "UPDATE tracks SET play_count=7, date_added=99 WHERE id=?",
                [row.id],
            )
            .expect("user-owned columns");
        row.id
    };

    assert_eq!(scan_added(&scan(false)), 0, "after user-owned columns");
    let old = fs::metadata(&file).expect("old stat");
    write_silent_wav(&file, 2.0);
    let fresh = fs::metadata(&file).expect("new stat");
    assert_ne!(old.len(), fresh.len(), "the rewrite changed the file");
    assert_eq!(scan_added(&scan(false)), 0, "unchanged row was updated");
    let store = Store::open(root.join("library.db")).expect("read updated row");
    let row = store.get_track(id).expect("same row");
    assert!(near(row.duration, 2.0), "duration {}", row.duration);
    assert_eq!(row.size, i64::try_from(fresh.len()).expect("size"));
    assert_eq!(row.rating, 5);
    assert_eq!(row.play_count, 7);
    assert_eq!(row.date_added, 99);
    let library = store
        .list_libraries()
        .expect("libraries")
        .into_iter()
        .find(|library| library.id == 1)
        .expect("default library");
    assert!(library.last_scanned >= 1_000_000_000_000);
}

/// The configured scanner flushes at 500 rows without losing the tail of a larger library.
#[test]
fn library_scan_flushes_five_hundred_row_batches() {
    let (root, daemon, _ids) = world("scan-batches", CoreMode::Simulated);
    let dir = root.join("batches");
    fs::create_dir_all(&dir).expect("scan dir");
    for index in 0..501_u32 {
        write_silent_wav_frames(&dir.join(format!("{index:03}.wav")), 80 + index);
    }
    let native = dir.to_string_lossy().into_owned();
    {
        let store = Store::open(root.join("library.db")).expect("configure store");
        store
            .connection()
            .execute(
                "UPDATE libraries SET path=? WHERE id=1",
                [native.replace('\\', "/")],
            )
            .expect("configure root");
    }

    assert_eq!(scan_added(&scan_reply(&daemon, Some(native), false)), 501);
    assert_eq!(
        Store::open(root.join("library.db"))
            .expect("reopen")
            .count_tracks()
            .expect("count"),
        504,
        "three seeded tracks plus both scan batches"
    );
}

/// A failed C++ metadata probe clears scan-owned fields while preserving user-owned columns.
#[test]
fn library_scan_clears_stale_tags_when_the_audio_probe_fails() {
    let (root, daemon, _ids) = world("scan-metadata-failure", CoreMode::Simulated);
    let dir = root.join("metadata-failure");
    fs::create_dir_all(&dir).expect("scan dir");
    let file = dir.join("broken.wav");
    fs::write(&file, b"not audio").expect("broken audio fixture");
    let native = dir.to_string_lossy().into_owned();
    let generic = file.to_string_lossy().replace('\\', "/");
    let id = {
        let store = Store::open(root.join("library.db")).expect("seed store");
        store
            .connection()
            .execute(
                "UPDATE libraries SET path=? WHERE id=1",
                [native.replace('\\', "/")],
            )
            .expect("configure root");
        store
            .insert_track(&TrackRow {
                path: generic.clone(),
                fingerprint: [0x5a; 32],
                size: 1,
                mtime: 1,
                library_id: 1,
                title: "Stale".to_string(),
                artist: "Stale Artist".to_string(),
                album: "Stale Album".to_string(),
                album_artist: "Stale Group".to_string(),
                genre: "Stale Genre".to_string(),
                cover_art_path: "stale.jpg".to_string(),
                duration: 9.0,
                sample_rate: 44_100,
                channels: 2,
                bitrate: 320_000,
                year: 1999,
                track_num: 9,
                disc_num: 4,
                rating: 5,
                play_count: 7,
                ..TrackRow::default()
            })
            .expect("seed stale row")
    };

    assert_eq!(scan_added(&scan_reply(&daemon, Some(native), false)), 0);
    let store = Store::open(root.join("library.db")).expect("read updated row");
    let row = store.get_track(id).expect("same row");
    assert_eq!(row.title, "");
    assert_eq!(row.artist, "");
    assert_eq!(row.album, "");
    assert_eq!(row.album_artist, "");
    assert_eq!(row.genre, "");
    assert_eq!(row.cover_art_path, "");
    assert_eq!(row.year, 0);
    assert_eq!(row.track_num, 0);
    assert_eq!(row.disc_num, 0);
    assert!(row.duration.abs() < f64::EPSILON);
    assert_eq!(row.sample_rate, 0);
    assert_eq!(row.channels, 0);
    assert_eq!(row.bitrate, 0);
    assert_eq!(row.rating, 5);
    assert_eq!(row.play_count, 7);
}

/// A missing configured root reports `NotFound`, while an unmatched root returns an empty
/// successful report; both come from the C++ handler's two branches.
#[test]
fn library_scan_distinguishes_missing_configured_and_direct_roots() {
    let (root, daemon, _ids) = world("scan-missing", CoreMode::Simulated);
    let configured = root.join("configured-missing");
    let native = configured.to_string_lossy().into_owned();
    let store = Store::open(root.join("library.db")).expect("configure store");
    store
        .connection()
        .execute(
            "UPDATE libraries SET path=? WHERE id=1",
            [native.replace('\\', "/")],
        )
        .expect("configure root");
    drop(store);

    let (code, message) = fail(
        &daemon,
        &Command::LibraryScan {
            path: Some(native),
            full_hash: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert_eq!(message, "path not found");
    assert_eq!(
        scan_added(&scan_reply(
            &daemon,
            Some(root.join("direct-missing").to_string_lossy().into_owned()),
            false,
        )),
        0
    );
}

/// Full-file hashing must reach the shared C++ implementation rather than silently reusing
/// the sampled head/tail fingerprint used by `library add`.
#[test]
fn library_scan_full_hash_records_the_full_file_digest() {
    let (root, daemon, _ids) = world("scan-full", CoreMode::Simulated);
    let dir = root.join("full");
    fs::create_dir_all(&dir).expect("scan dir");
    let file = dir.join("one.wav");
    write_silent_wav(&file, 1.0);
    let native = dir.to_string_lossy().into_owned();
    assert_eq!(
        scan_added(&scan_reply(&daemon, Some(native.clone()), false)),
        1
    );
    let generic = file.to_string_lossy().replace('\\', "/");
    let sampled = Store::open(root.join("library.db"))
        .expect("reopen")
        .find_by_path(&generic)
        .expect("sampled row")
        .fingerprint;

    let host = kanariv_core_bridge::CoreHost::create();
    let full = host
        .probe_row(&kanariv_core_bridge::RowMeasure {
            path: generic,
            full_hash: true,
            ..kanariv_core_bridge::RowMeasure::default()
        })
        .expect("full probe");
    assert_ne!(sampled, full.fingerprint);

    // A full scan of the same bytes skips the unchanged row, so compare a fresh direct root.
    let second = root.join("full-second");
    fs::create_dir_all(&second).expect("second scan dir");
    fs::copy(&file, second.join("one.wav")).expect("copy fixture");
    assert_eq!(
        scan_added(&scan_reply(
            &daemon,
            Some(second.to_string_lossy().into_owned()),
            true,
        )),
        1
    );
    let stored = Store::open(root.join("library.db"))
        .expect("reopen again")
        .find_by_path(&second.join("one.wav").to_string_lossy().replace('\\', "/"))
        .expect("full row");
    assert_eq!(stored.fingerprint, full.fingerprint);
}

fn write_tone_wav(path: &Path, amplitude: f64, seconds: f64) {
    let rate: u32 = 48_000;
    let frames = (f64::from(rate) * seconds) as usize;
    let data = u32::try_from(frames * 2).expect("data bytes");
    let mut bytes: Vec<u8> = Vec::with_capacity(44 + frames * 2);
    bytes.extend_from_slice(b"RIFF");
    bytes.extend_from_slice(&(36 + data).to_le_bytes());
    bytes.extend_from_slice(b"WAVE");
    bytes.extend_from_slice(b"fmt ");
    bytes.extend_from_slice(&16_u32.to_le_bytes());
    bytes.extend_from_slice(&1_u16.to_le_bytes());
    bytes.extend_from_slice(&1_u16.to_le_bytes());
    bytes.extend_from_slice(&rate.to_le_bytes());
    bytes.extend_from_slice(&(rate * 2).to_le_bytes());
    bytes.extend_from_slice(&2_u16.to_le_bytes());
    bytes.extend_from_slice(&16_u16.to_le_bytes());
    bytes.extend_from_slice(b"data");
    bytes.extend_from_slice(&data.to_le_bytes());
    let freq = 997.0;
    for i in 0..frames {
        let t = i as f64 / f64::from(rate);
        let sample = (amplitude * (2.0 * std::f64::consts::PI * freq * t).sin() * 32767.0)
            .round()
            .clamp(-32768.0, 32767.0) as i16;
        bytes.extend_from_slice(&sample.to_le_bytes());
    }
    fs::write(path, bytes).expect("tone wav");
}

fn analyze_reply(
    daemon: &Daemon,
    library_id: Option<i64>,
    reanalyze: bool,
) -> (i64, i64, i64, i64) {
    let Reply::AnalyzeReport {
        tracks,
        analyzed,
        failed,
        skipped,
    } = ask(
        daemon,
        &Command::LibraryAnalyze {
            library_id,
            reanalyze,
        },
    )
    else {
        panic!("expected AnalyzeReport");
    };
    (tracks, analyzed, failed, skipped)
}

#[test]
fn library_analyze_measures_album_groups_skips_analyzed_and_reanalyzes() {
    let (root, daemon, ids) = world("analyze", CoreMode::Simulated);
    let store = Store::open(root.join("library.db")).expect("open");
    for id in ids {
        store.delete_track(id).expect("clear seed");
    }
    let album_a = root.join("album_a.wav");
    let album_b = root.join("album_b.wav");
    let solo = root.join("solo.wav");
    let silence = root.join("silence.wav");
    write_tone_wav(&album_a, 0.1, 1.0);
    write_tone_wav(&album_b, 0.5, 1.1);
    write_tone_wav(&solo, 0.25, 1.2);
    write_tone_wav(&silence, 0.0, 1.3);
    let insert_row = |path: &Path, fp: u8, album: &str, artist: &str, album_artist: &str| {
        store
            .insert_track(&kanariv_db::TrackRow {
                path: path.to_string_lossy().replace('\\', "/"),
                title: fp.to_string(),
                artist: artist.to_string(),
                album: album.to_string(),
                album_artist: album_artist.to_string(),
                fingerprint: [fp; 32],
                duration: 1.0,
                ..kanariv_db::TrackRow::default()
            })
            .expect("insert")
    };
    // Album group falls back to `artist` when `album_artist` is empty on one track and matches
    // `album_artist` on the other.
    let id_a = insert_row(&album_a, 10, "Shared Album", "Artist", "");
    let id_b = insert_row(&album_b, 11, "Shared Album", "Feat", "Artist");
    let id_solo = insert_row(&solo, 12, "", "Solo", "");
    let id_silence = insert_row(&silence, 13, "", "Silent", "");

    // Unknown library filter is an empty successful report, not NotFound.
    assert_eq!(analyze_reply(&daemon, Some(999), false), (0, 0, 0, 0));

    // First pass analyzes all four tracks.
    assert_eq!(analyze_reply(&daemon, None, false), (4, 4, 0, 0));
    let row_a = store.get_track(id_a).expect("row a");
    let row_b = store.get_track(id_b).expect("row b");
    let row_solo = store.get_track(id_solo).expect("row solo");
    let row_silence = store.get_track(id_silence).expect("row silence");

    assert_ne!(row_a.replay_gain_track.to_bits(), 0.0_f64.to_bits());
    assert_ne!(row_b.replay_gain_track.to_bits(), 0.0_f64.to_bits());
    assert_ne!(
        row_a.replay_gain_track.to_bits(),
        row_b.replay_gain_track.to_bits()
    );
    assert_eq!(
        row_a.replay_gain_album.to_bits(),
        row_b.replay_gain_album.to_bits()
    );
    let avg = f64::midpoint(row_a.replay_gain_track, row_b.replay_gain_track);
    assert!(
        (row_a.replay_gain_album - avg).abs() > 0.1,
        "album gain must integrate blocks, not average track gains: album={} avg={avg}",
        row_a.replay_gain_album
    );
    assert!(
        (row_solo.replay_gain_track - row_solo.replay_gain_album).abs() < 1e-9,
        "solo track gain ({}) matches solo album gain ({})",
        row_solo.replay_gain_track,
        row_solo.replay_gain_album
    );
    assert_eq!(row_silence.replay_gain_track.to_bits(), 0.0_f64.to_bits());
    assert_eq!(row_silence.replay_gain_album.to_bits(), 0.0_f64.to_bits());

    // Second pass skips the three nonzero rows and re-measures the 0.0 silence sentinel.
    assert_eq!(analyze_reply(&daemon, None, false), (4, 1, 0, 3));

    // Explicit reanalyze measures every row again.
    assert_eq!(analyze_reply(&daemon, None, true), (4, 4, 0, 0));
}

#[test]
fn library_analyze_preserves_previous_album_gain_when_a_member_fails() {
    let (root, daemon, ids) = world("analyze-incomplete", CoreMode::Simulated);
    let store = Store::open(root.join("library.db")).expect("open");
    for id in ids {
        store.delete_track(id).expect("clear seed");
    }
    let good = root.join("good.wav");
    let missing = root.join("missing.wav");
    write_tone_wav(&good, 0.25, 1.0);
    let good_id = store
        .insert_track(&kanariv_db::TrackRow {
            path: good.to_string_lossy().replace('\\', "/"),
            title: "Good".to_string(),
            artist: "Band".to_string(),
            album: "Broken".to_string(),
            fingerprint: [21; 32],
            duration: 1.0,
            ..kanariv_db::TrackRow::default()
        })
        .expect("insert good");
    let _missing_id = store
        .insert_track(&kanariv_db::TrackRow {
            path: missing.to_string_lossy().replace('\\', "/"),
            title: "Missing".to_string(),
            artist: "Band".to_string(),
            album: "Broken".to_string(),
            fingerprint: [22; 32],
            duration: 1.0,
            ..kanariv_db::TrackRow::default()
        })
        .expect("insert missing");
    store
        .set_replay_gain(good_id, -1.0, -3.25)
        .expect("seed prior album gain");

    assert_eq!(analyze_reply(&daemon, None, true), (2, 1, 1, 0));
    let updated = store.get_track(good_id).expect("good row");
    assert_ne!(updated.replay_gain_track.to_bits(), (-1.0_f64).to_bits());
    assert_ne!(updated.replay_gain_track.to_bits(), 0.0_f64.to_bits());
    assert_eq!(
        updated.replay_gain_album.to_bits(),
        (-3.25_f64).to_bits(),
        "incomplete group must preserve previous album gain"
    );
}

#[test]
fn play_files_validates_paths_before_mutating_storage() {
    let (root, daemon, _ids) = world("play-files-validate", CoreMode::Simulated);
    let store = Store::open(root.join("library.db")).expect("open");
    let queues_before = store.list_queues().expect("queues").len();
    let tracks_before = store.count_tracks().expect("tracks");

    let (code, message) = fail(
        &daemon,
        &Command::PlayFiles {
            paths: Vec::new(),
            save: false,
        },
    );
    assert_eq!(code, StatusCode::InvalidArg);
    assert_eq!(message, "play files: missing paths");

    let good = root.join("good.wav");
    write_tone_wav(&good, 0.25, 1.0);
    let missing = root.join("missing.wav");
    let (code, message) = fail(
        &daemon,
        &Command::PlayFiles {
            paths: vec![
                good.to_string_lossy().into_owned(),
                missing.to_string_lossy().into_owned(),
            ],
            save: false,
        },
    );
    assert_eq!(code, StatusCode::NotFound);
    assert!(message.starts_with("track not found: "), "{message}");

    let bad_ext = root.join("notes.txt");
    fs::write(&bad_ext, b"not audio").expect("txt");
    let (code, message) = fail(
        &daemon,
        &Command::PlayFiles {
            paths: vec![
                good.to_string_lossy().into_owned(),
                bad_ext.to_string_lossy().into_owned(),
            ],
            save: false,
        },
    );
    assert_eq!(code, StatusCode::Unsupported);
    assert!(message.starts_with("unsupported file type: "), "{message}");

    assert_eq!(store.list_queues().expect("queues").len(), queues_before);
    assert_eq!(store.count_tracks().expect("tracks"), tracks_before);
}

#[test]
fn play_files_dedupes_preserves_order_and_switches_from_playing_track() {
    let (root, daemon, _ids) = world("play-files-live", CoreMode::Simulated);
    // Start playing the seeded queue so `play_files` must stop it before switching.
    let Reply::Status(_) = ask(&daemon, &Command::Play) else {
        panic!("expected Status");
    };

    let existing_file = root.join("existing.wav");
    write_tone_wav(&existing_file, 0.3, 1.1);
    assert!(is_empty(&ask(
        &daemon,
        &Command::LibraryAdd {
            path: existing_file.to_string_lossy().into_owned(),
            recursive: false,
        }
    )));
    let store = Store::open(root.join("library.db")).expect("open");
    let existing_generic = existing_file.to_string_lossy().replace('\\', "/");
    let existing = store
        .find_by_path(&existing_generic)
        .expect("added existing track");
    let first = root.join("first.wav");
    let second = root.join("second.wav");
    write_tone_wav(&first, 0.2, 1.0);
    write_tone_wav(&second, 0.4, 1.2);
    let first_generic = first.to_string_lossy().replace('\\', "/");
    let second_generic = second.to_string_lossy().replace('\\', "/");

    let Reply::Status(status) = ask(
        &daemon,
        &Command::PlayFiles {
            paths: vec![
                first.to_string_lossy().into_owned(),
                existing.path.clone(),
                second.to_string_lossy().into_owned(),
            ],
            save: false,
        },
    ) else {
        panic!("expected Status");
    };
    assert_eq!(status.state, PlaybackState::Playing);
    assert_eq!(status.transition, "");
    assert_eq!(status.path, first_generic);

    let first_row = store.find_by_path(&first_generic).expect("first row");
    let second_row = store.find_by_path(&second_generic).expect("second row");
    let queues = store.list_queues().expect("queues");
    let temp_q = queues
        .iter()
        .find(|q| q.name == "temp: first.wav")
        .expect("temp queue");
    assert!(temp_q.temp);
    let q_ids: Vec<i64> = store
        .queue_tracks(temp_q.id)
        .expect("queue tracks")
        .into_iter()
        .map(|t| t.id)
        .collect();
    assert_eq!(q_ids, vec![first_row.id, existing.id, second_row.id]);

    // `save: true` creates a non-temporary queue and plays it.
    let Reply::Status(saved_status) = ask(
        &daemon,
        &Command::PlayFiles {
            paths: vec![second.to_string_lossy().into_owned()],
            save: true,
        },
    ) else {
        panic!("expected Status");
    };
    assert_eq!(saved_status.state, PlaybackState::Playing);
    assert_eq!(saved_status.path, second_generic);
    let saved_q = store
        .list_queues()
        .expect("queues")
        .into_iter()
        .find(|q| q.name == "temp: second.wav")
        .expect("saved queue");
    assert!(!saved_q.temp);
}

#[cfg(windows)]
fn test_endpoint(tag: &str) -> String {
    format!(r"\\.\pipe\kanariv-core-test-{tag}-{}", std::process::id())
}

#[cfg(unix)]
fn test_endpoint(tag: &str) -> String {
    std::env::temp_dir()
        .join(format!(
            "kanariv-core-test-{tag}-{}.sock",
            std::process::id()
        ))
        .to_string_lossy()
        .into_owned()
}

fn ask_over(endpoint: &str, command: &Command) -> Reply {
    let mut connection = Connection::connect(endpoint).expect("connect");
    let envelope = kanariv_ipc::encode_request(1, command).expect("encode");
    connection
        .send_bytes(
            &kanariv_ipc::encode(&serde_json::to_vec(&envelope).expect("dump")).expect("frame"),
        )
        .expect("send");
    let reply = connection.recv_bytes().expect("recv");
    kanariv_ipc::parse_reply(&reply).expect("reply").reply
}
