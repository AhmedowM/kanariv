//! EBU R128 integrated loudness and `ReplayGain` 2.0 album gain integration.
//!
//! Mirrors `kanariv::dsp::loudness::integratedLoudness` and `replayGainDb` from
//! `src/dsp/loudness.cpp` so album-level `ReplayGain` can integrate concatenated 400 ms block
//! energies in Rust after per-track `FFmpeg` decoding in the C++ audio core.

/// `ReplayGain` 2.0 reference loudness in LUFS.
const REPLAY_GAIN_2_REFERENCE_LUFS: f64 = -18.0;

/// BS.1770-4 offset so a 997 Hz full-scale sine in one channel reads 0 LKFS after K-weighting.
const LOUDNESS_OFFSET: f64 = -0.691;
const ABSOLUTE_GATE_LUFS: f64 = -70.0;
const RELATIVE_GATE_LU: f64 = -10.0;

fn power_to_lufs(power: f64) -> f64 {
    if power.is_nan() || power <= 0.0 {
        return f64::NEG_INFINITY;
    }
    LOUDNESS_OFFSET + 10.0 * power.log10()
}

/// Computes EBU R128 integrated loudness (LUFS) from concatenated 400 ms block energies.
///
/// Returns `f64::NEG_INFINITY` when no blocks pass the -70 LUFS absolute and -10 LU relative
/// gates (including empty input or digital silence).
#[must_use]
pub fn integrated_loudness(block_energies: &[f64]) -> f64 {
    let mut sum = 0.0;
    let mut count = 0_usize;
    for &energy in block_energies {
        if power_to_lufs(energy) > ABSOLUTE_GATE_LUFS {
            sum += energy;
            count += 1;
        }
    }
    if count == 0 {
        return f64::NEG_INFINITY;
    }

    let threshold = power_to_lufs(sum / count as f64) + RELATIVE_GATE_LU;
    sum = 0.0;
    count = 0;
    for &energy in block_energies {
        if power_to_lufs(energy) > threshold {
            sum += energy;
            count += 1;
        }
    }
    if count == 0 {
        return f64::NEG_INFINITY;
    }
    power_to_lufs(sum / count as f64)
}

/// Computes the `ReplayGain` 2.0 gain in dB targeting -18 LUFS, peak-limited at 0 dBTP.
///
/// Returns `0.0` when `integrated_lufs` is non-finite (digital silence or no complete blocks).
#[must_use]
pub fn replay_gain_db(integrated_lufs: f64, true_peak_dbtp: f64) -> f64 {
    if !integrated_lufs.is_finite() {
        return 0.0;
    }
    (REPLAY_GAIN_2_REFERENCE_LUFS - integrated_lufs).min(-true_peak_dbtp)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn silence_and_empty_blocks_return_zero_gain() {
        assert_eq!(
            integrated_loudness(&[]).to_bits(),
            f64::NEG_INFINITY.to_bits()
        );
        assert_eq!(
            integrated_loudness(&[0.0, 0.0]).to_bits(),
            f64::NEG_INFINITY.to_bits()
        );
        assert_eq!(
            replay_gain_db(f64::NEG_INFINITY, f64::NEG_INFINITY).to_bits(),
            0.0_f64.to_bits()
        );
    }

    #[test]
    fn gating_drops_quiet_blocks_before_relative_pass() {
        // -80 LUFS block is below -70 LUFS absolute gate and must not drag down a -18 LUFS block.
        let loud = 10_f64.powf((-18.0 - LOUDNESS_OFFSET) / 10.0);
        let below_abs = 10_f64.powf((-80.0 - LOUDNESS_OFFSET) / 10.0);
        let below_rel = 10_f64.powf((-35.0 - LOUDNESS_OFFSET) / 10.0);
        let lufs = integrated_loudness(&[below_abs, loud, below_rel]);
        assert!((lufs - (-18.0)).abs() < 1e-9, "got {lufs}");
        assert!((replay_gain_db(lufs, -2.0) - 0.0).abs() < 1e-9);
    }

    #[test]
    fn true_peak_limits_positive_gain() {
        // -24 LUFS wants +6 dB, but -1.5 dBTP limits gain to +1.5 dB.
        assert!((replay_gain_db(-24.0, -1.5) - 1.5).abs() < 1e-9);
        // Unmeasured peak (-inf) leaves the loudness match untouched.
        assert!((replay_gain_db(-24.0, f64::NEG_INFINITY) - 6.0).abs() < 1e-9);
    }
}
