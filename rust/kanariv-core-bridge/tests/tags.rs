//! The bridge's `TagEditor` surface (plan §15.1): which formats the C++ writer accepts,
//! what a write measures back, and the engine's release and reopen of a track whose file
//! was rewritten under it.
//!
//! These are the three things a daemon cannot do for itself: the extension list is the
//! writer's, the re-registration numbers come from `TagLib` and the `FFmpeg` probe, and the
//! suspend/resume pair is the only way to hand a playing track's file to a writer without
//! the decoder holding it open.

use std::fs;
use std::path::{Path, PathBuf};

use kanariv_core_bridge::{Code, CoreHost, PlaybackState, TagFields};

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

/// The eight writable fields, with the measured values a row would already carry.
fn fields(path: &str, title: &str) -> TagFields {
    TagFields {
        path: path.to_string(),
        title: title.to_string(),
        artist: "kanariv".to_string(),
        album: "bridge".to_string(),
        album_artist: "kanariv".to_string(),
        genre: "test".to_string(),
        year: 2026,
        track_number: 3,
        disc_number: 1,
        size: 0,
        mtime: 0,
        duration: 0.0,
        sample_rate: 0,
        channels: 0,
        bitrate: 0,
        fingerprint: [0; 32],
    }
}

#[test]
fn a_write_answers_with_the_row_the_service_would_have_persisted() {
    let root = scratch("write");
    let wav = root.join("one.wav");
    write_silent_wav(&wav);
    let path = wav.to_string_lossy().replace('\\', "/");
    let before = fs::metadata(&wav).expect("metadata").len();

    let host = CoreHost::create();
    let first = host.write_tags(&fields(&path, "Rewritten")).expect("write");
    assert!(
        first.size > i64::try_from(before).expect("size"),
        "the tag chunk grew the file: {} over {before}",
        first.size
    );
    assert!(first.fingerprint.iter().any(|&byte| byte != 0));
    assert_ne!(
        first.fingerprint, [0; 32],
        "the row was measured, not echoed"
    );
    // What the probe reports for this file, from the file rather than the row it came with.
    assert!(first.duration > 0.9 && first.duration < 1.1, "{first:?}");
    assert_eq!(first.sample_rate, 8000);
    assert_eq!(first.channels, 1);
    assert_eq!(first.bitrate, 128_000);
    assert!(first.mtime > 0);

    // The write is idempotent: TagLib replaces the frames it wrote, so a second call
    // measures the same bytes it just measured.
    let again = host
        .write_tags(&fields(&path, "Rewritten"))
        .expect("second write");
    assert_eq!(again.fingerprint, first.fingerprint);
    assert_eq!(again.size, first.size);
}

#[test]
fn an_unwritable_format_is_refused_and_left_alone() {
    let root = scratch("refused");
    let decoy = root.join("one.txt");
    fs::write(&decoy, b"not audio").expect("write");
    let path = decoy.to_string_lossy().replace('\\', "/");
    let bytes = fs::read(&decoy).expect("read");

    let host = CoreHost::create();
    // The gate the handler consults before it suspends anything, and the same list the
    // writer enforces when it is called anyway.
    assert!(!host.can_write_tags(&path));
    let error = host
        .write_tags(&fields(&path, "Nope"))
        .expect_err("a text file has no tag to write");
    assert_eq!(error.code, Code::InvalidArg);
    assert_eq!(
        error.message,
        "tag write not supported for this format: .txt"
    );
    assert_eq!(fs::read(&decoy).expect("reread"), bytes);

    // Extension-only: the two entries the C++ list is documented on. `.tta` is absent
    // because TagLib's TrueAudio class exposes no APE API, so a write there would be
    // invisible to the reader that follows it.
    assert!(host.can_write_tags(r"C:/x/a.flac"));
    assert!(
        host.can_write_tags(r"C:/x/A.MP3"),
        "the list is case-folded"
    );
    assert!(!host.can_write_tags(r"C:/x/a.tta"));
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

    let written = host
        .write_tags(&fields(&path, "Mid-playback"))
        .expect("write");
    let store = kanariv_db::Store::open(&db).expect("store");
    let mut row = store.get_track(track_id).expect("row");
    row.title = "Mid-playback".to_string();
    row.size = written.size;
    row.mtime = written.mtime;
    row.duration = written.duration;
    row.sample_rate = written.sample_rate;
    row.channels = written.channels;
    row.bitrate = written.bitrate;
    row.fingerprint = written.fingerprint;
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
