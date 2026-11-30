//! The bridge's surface under a tag write (plan §15.1): what a rewritten file measures back,
//! and the engine's release and reopen of a track whose file was rewritten under it.
//!
//! Writing the tags is Rust's own — `kanariv-tag` over `lofty` — so each test here pairs the
//! halves the daemon pairs at runtime. What stays on this side is what the audio side owns:
//! the BLAKE3 pass and the `FFmpeg` probe behind `reregisterTrackRow`, and the decoder's hold
//! on a playing track's file.

use std::fs;
use std::path::{Path, PathBuf};

use kanariv_core_bridge::{Code, CoreHost, PlaybackState, RowMeasure};

/// A scratch directory this test owns, wiped first: a recycled pid would otherwise hand it
/// the previous run's files.
fn scratch(name: &str) -> PathBuf {
    let root = std::env::temp_dir().join(format!("kanariv-bridge-tags-{name}"));
    let _ = fs::remove_dir_all(&root);
    fs::create_dir_all(&root).expect("root");
    root
}

fn put32(bytes: &mut Vec<u8>, value: u32) {
    bytes.extend_from_slice(&value.to_le_bytes());
}

fn put16(bytes: &mut Vec<u8>, value: u16) {
    bytes.extend_from_slice(&value.to_le_bytes());
}

/// One second of silence at 8 kHz mono 16-bit: a real WAV, because the fingerprint pass
/// and the metadata probe have to be able to read the file the writer just saved.
fn write_silent_wav(path: &Path) {
    let rate: u32 = 8000;
    let data = rate * 2;
    let mut bytes: Vec<u8> = Vec::new();
    bytes.extend_from_slice(b"RIFF");
    put32(&mut bytes, 36 + data);
    bytes.extend_from_slice(b"WAVE");
    bytes.extend_from_slice(b"fmt ");
    put32(&mut bytes, 16);
    put16(&mut bytes, 1);
    put16(&mut bytes, 1);
    put32(&mut bytes, rate);
    put32(&mut bytes, rate * 2);
    put16(&mut bytes, 2);
    put16(&mut bytes, 16);
    bytes.extend_from_slice(b"data");
    put32(&mut bytes, data);
    bytes.extend_from_slice(&vec![0_u8; usize::try_from(data).expect("data")]);
    fs::write(path, bytes).expect("wav");
}

/// The row's measured half as the daemon hands it over: all zeros, so whatever comes back
/// came from the file and not from the values that travelled with it.
fn measure(path: &str) -> RowMeasure {
    RowMeasure {
        path: path.to_string(),
        ..RowMeasure::default()
    }
}

/// The daemon's own half of the pipeline: `lofty` through `kanariv-tag`, with the fields the
/// handler would have merged into its row.
fn write_tags(path: &Path, title: &str) {
    kanariv_tag::write(
        path,
        &kanariv_tag::Fields {
            title,
            artist: "kanariv",
            album: "bridge",
            album_artist: "kanariv",
            genre: "test",
            year: 2026,
            track: 3,
            disc: 1,
        },
    )
    .expect("lofty writes a wav tag");
}

#[test]
fn a_written_file_measures_back_the_row_the_service_would_have_persisted() {
    let root = scratch("write");
    let wav = root.join("one.wav");
    write_silent_wav(&wav);
    let path = wav.to_string_lossy().replace('\\', "/");
    let before = fs::metadata(&wav).expect("metadata").len();

    let host = CoreHost::create();
    write_tags(&wav, "Rewritten");
    let first = host.probe_row(&measure(&path)).expect("probe");
    assert!(
        first.size > i64::try_from(before).expect("size"),
        "the tag chunk grew the file: {} over {before}",
        first.size
    );
    assert_ne!(
        first.fingerprint, [0; 32],
        "the row was measured, not echoed"
    );
    // What the probe reports for this file, read out of the file itself.
    assert!(first.duration > 0.9 && first.duration < 1.1, "{first:?}");
    assert!(first.metadata_ok);
    assert_eq!(first.sample_rate, 8000);
    assert_eq!(first.channels, 1);
    assert_eq!(first.bitrate, 128_000);
    // Linux libstdc++ file_time_type uses a 2174-01-01 epoch, so current files have negative mtime.
    assert_ne!(first.mtime, 0);

    // Writing the same fields again changes nothing, so the probe agrees with itself.
    write_tags(&wav, "Rewritten");
    let again = host.probe_row(&measure(&path)).expect("second probe");
    assert_eq!(again.fingerprint, first.fingerprint);
    assert_eq!(again.size, first.size);
}

// The carried-through columns are compared exactly on purpose: the property under test is
// that the probe returned the bytes it was handed, unrounded.
#[allow(clippy::float_cmp)]
#[test]
fn a_probe_keeps_what_the_file_cannot_tell() {
    let root = scratch("notaudio");
    let decoy = root.join("one.txt");
    fs::write(&decoy, b"not audio").expect("write");
    let path = decoy.to_string_lossy().replace('\\', "/");
    let bytes = fs::read(&decoy).expect("read");

    let host = CoreHost::create();
    // The fingerprint pass reads bytes, so it succeeds on anything; the metadata probe does
    // not, and `reregisterTrackRow` treats that as best-effort — the columns it could not
    // re-read are the ones it was handed. The stat is a different story: the file's own
    // length and mtime replace what the row claimed.
    let given = RowMeasure {
        path: path.clone(),
        full_hash: false,
        size: 4242,
        mtime: 1234,
        duration: 3.5,
        sample_rate: 44_100,
        channels: 2,
        bitrate: 320_000,
        fingerprint: [7; 32],
    };
    let measured = host.probe_row(&given).expect("probe");
    assert!(!measured.metadata_ok);
    assert_eq!(measured.duration, 3.5);
    assert_eq!(measured.sample_rate, 44_100);
    assert_eq!(measured.channels, 2);
    assert_eq!(measured.bitrate, 320_000);
    assert_eq!(measured.size, 9, "the file's length, not the row's");
    assert_ne!(measured.fingerprint, [7; 32], "re-hashed from the bytes");
    assert_eq!(
        fs::read(&decoy).expect("reread"),
        bytes,
        "a probe never writes"
    );
}

#[test]
fn a_probe_of_a_missing_file_reports_the_cores_own_error() {
    let root = scratch("missing");
    let path = root.join("gone.flac").to_string_lossy().replace('\\', "/");

    let host = CoreHost::create();
    let error = host
        .probe_row(&measure(&path))
        .expect_err("there is nothing to fingerprint");
    assert_eq!(
        error.code,
        Code::Io,
        "the fingerprint pass reports a read failure"
    );
    assert!(!error.message.is_empty());
}

#[test]
fn full_hash_covers_bytes_the_sampled_fingerprint_never_reads() {
    let root = scratch("full-hash");
    let file = root.join("large.bin");
    let mut bytes = vec![0x5a_u8; 256 * 1024 + 17];
    fs::write(&file, &bytes).expect("write");
    let path = file.to_string_lossy().replace('\\', "/");
    let host = CoreHost::create();

    let sampled_before = host.probe_row(&measure(&path)).expect("sampled probe");
    let full_before = host
        .probe_row(&RowMeasure {
            path: path.clone(),
            full_hash: true,
            ..RowMeasure::default()
        })
        .expect("full probe");
    bytes[100 * 1024] ^= 0xff;
    fs::write(&file, &bytes).expect("rewrite middle byte");

    let sampled_after = host.probe_row(&measure(&path)).expect("sampled probe");
    let full_after = host
        .probe_row(&RowMeasure {
            path,
            full_hash: true,
            ..RowMeasure::default()
        })
        .expect("full probe");
    assert_eq!(sampled_after.fingerprint, sampled_before.fingerprint);
    assert_ne!(full_after.fingerprint, full_before.fingerprint);
    assert_ne!(full_before.fingerprint, [0; 32]);
}

#[test]
fn a_suspended_track_reopens_where_it_stopped() {
    let root = scratch("suspend");
    let db = root.join("library.sqlite");
    let wav = root.join("playing.wav");
    write_silent_wav(&wav);
    let path = wav.to_string_lossy().replace('\\', "/");
    let track_id = seed_one_track(&db, &path);

    let mut host = CoreHost::create();
    host.attach(&db.to_string_lossy().replace('\\', "/"), true)
        .expect("attach the seeded database");
    host.play(1).expect("the simulated core plays");
    let status = host.status().expect("status");
    assert_eq!(status.track_id, track_id);
    assert_eq!(status.state, PlaybackState::Playing);

    // The release: handles go, cursor and current track stay.
    let position = host
        .suspend_current_track()
        .expect("a loaded track suspends");
    assert_eq!(host.status().expect("status").state, PlaybackState::Paused);
    assert!(position >= 0.0);

    write_tags(&wav, "Mid-playback");
    let measured = host.probe_row(&measure(&path)).expect("probe");
    let store = kanariv_db::Store::open(&db).expect("store");
    let mut row = store.get_track(track_id).expect("row");
    row.title = "Mid-playback".to_string();
    row.size = measured.size;
    row.mtime = measured.mtime;
    row.duration = measured.duration;
    row.sample_rate = measured.sample_rate;
    row.channels = measured.channels;
    row.bitrate = measured.bitrate;
    row.fingerprint = measured.fingerprint;
    store
        .update_track(&row)
        .expect("persist the re-registration");
    drop(store);

    host.resume_after_tag_write(track_id, position, false)
        .expect("the track reopens");
    let status = host.status().expect("status");
    assert_eq!(status.track_id, track_id, "the same track is loaded");
    assert_eq!(status.state, PlaybackState::Playing, "and it plays on");
}

#[test]
fn a_suspend_with_nothing_loaded_reports_the_engines_own_state_error() {
    let root = scratch("nosuspend");
    let db = root.join("library.sqlite");
    let mut host = CoreHost::create();
    host.attach(&db.to_string_lossy().replace('\\', "/"), true)
        .expect("attach");
    // With no track loaded the engine's own guard answers, and its text is the bridge's.
    let error = host
        .suspend_current_track()
        .expect_err("nothing is loaded to suspend");
    assert_eq!(error.code, Code::State);
    assert_eq!(error.message, "no track");
}

/// Writes one row and queues it, then closes the store so the engine is the only reader
/// left on the file it is about to decode.
fn seed_one_track(db: &Path, path: &str) -> i64 {
    use kanariv_db::TrackRow;

    let store = kanariv_db::Store::open(db).expect("open the seeded store");
    let mut fingerprint = [0_u8; 32];
    for (slot, byte) in fingerprint.iter_mut().zip(path.bytes()) {
        *slot = byte;
    }
    let id = store
        .insert_track(&TrackRow {
            path: path.to_string(),
            title: "Before".to_string(),
            artist: "kanariv".to_string(),
            album: "bridge".to_string(),
            duration: 1.0,
            fingerprint,
            ..TrackRow::default()
        })
        .expect("seed track");
    store.enqueue(1, id, -1).expect("queue the seed");
    drop(store);
    id
}
