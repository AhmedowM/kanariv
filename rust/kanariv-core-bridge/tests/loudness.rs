//! Bridge integration tests for `CoreHost::analyze_loudness` and `analyze_loudness_file`.

use std::fs;
use std::path::{Path, PathBuf};

use kanariv_core_bridge::{analyze_loudness_file, Code, CoreHost};
use kanariv_db as _;

fn scratch(name: &str) -> PathBuf {
    let root = std::env::temp_dir().join(format!("kanariv-bridge-loudness-{name}"));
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

/// Writes a 1-second 48 kHz mono 16-bit PCM WAV with a sine wave at `amplitude` (0.0..=1.0).
fn write_sine_wav(path: &Path, amplitude: f64) {
    let rate: u32 = 48_000;
    let frames = rate as usize;
    let data = u32::try_from(frames * 2).expect("data bytes");
    let mut bytes: Vec<u8> = Vec::with_capacity(44 + frames * 2);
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
    let freq = 997.0;
    for i in 0..rate {
        let t = f64::from(i) / f64::from(rate);
        #[allow(clippy::cast_possible_truncation)]
        let sample = (amplitude * (2.0 * std::f64::consts::PI * freq * t).sin() * 32767.0)
            .round()
            .clamp(-32768.0, 32767.0) as i16;
        bytes.extend_from_slice(&sample.to_le_bytes());
    }
    fs::write(path, bytes).expect("wav");
}

#[test]
fn non_silent_wav_measures_lufs_true_peak_and_block_energies() {
    let root = scratch("tone");
    let wav = root.join("tone.wav");
    write_sine_wav(&wav, 0.25);
    let path = wav.to_string_lossy().replace('\\', "/");

    let host = CoreHost::create();
    let measured = host.analyze_loudness(&path).expect("loudness");
    assert!(measured.integrated_lufs.is_finite());
    assert!(measured.true_peak_dbtp.is_finite());
    assert!(measured.gain_db.abs() > 1e-6);
    assert!(
        !measured.block_energies.is_empty(),
        "1s audio must emit 400ms block energies"
    );

    // The standalone unlocked entry point must agree bit-for-bit.
    let unlocked = analyze_loudness_file(&path).expect("unlocked loudness");
    assert_eq!(measured, unlocked);

    let _ = fs::remove_dir_all(&root);
}

#[test]
fn silent_wav_reports_zero_gain_sentinel() {
    let root = scratch("silence");
    let wav = root.join("silence.wav");
    write_sine_wav(&wav, 0.0);
    let path = wav.to_string_lossy().replace('\\', "/");

    let host = CoreHost::create();
    let measured = host.analyze_loudness(&path).expect("silence");
    assert_eq!(measured.gain_db.to_bits(), 0.0_f64.to_bits());
    assert!(!measured.integrated_lufs.is_finite());

    let _ = fs::remove_dir_all(&root);
}

#[test]
fn missing_file_returns_io_error() {
    let host = CoreHost::create();
    let err = host
        .analyze_loudness("D:/definitely/missing/kanariv-loudness.wav")
        .expect_err("missing file must fail");
    assert_eq!(err.code, Code::Io);
}

#[test]
fn realtime_thread_is_refused_by_analyze_loudness() {
    let mut host = CoreHost::create();
    host.forbid_current_thread();

    let err = host
        .analyze_loudness("unused.wav")
        .expect_err("realtime thread must be refused");
    assert_eq!(err.code, Code::State);
    assert!(err.message.contains("realtime"));

    let check = host
        .check_realtime("analyze_loudness")
        .expect_err("check_realtime must refuse too");
    assert_eq!(check.code, Code::State);
}
