#pragma once

/**
 * @file analyzer.hpp
 * @brief Real-time multi-feature audio analyzer (bands, onsets, HPSS, descriptors, beat).
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp_analyzer kanariv.dsp.analyzer
 *
 * Pure C++23 DSP analysis built on top of `kanariv::dsp::fft::FftPlan` with zero
 * third-party ML dependencies and zero heap allocations on the hot processing path:
 * - 6 musical sub-band energies and asymmetric attack/release envelopes
 * - Band-wise half-wave rectified spectral flux onset detection (kick, snare, hat, overall)
 * - Lightweight band-grouped HPSS (Fitzgerald sliding median filter with Wiener soft masks)
 * - Spectral descriptors (centroid, Wiener entropy flatness, 85% rolloff, RMS, peak, crest)
 * - Onset-strength autocorrelation beat/tempo tracker with Gaussian tempo prior (Ellis)
 *
 * @par Thread safety
 * An `AudioAnalyzer` carries filter, HPSS, and onset history state and is not
 * thread-safe. Use one instance per analyzing thread.
 */

#include <array>
#include <cstddef>
#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <optional>
#include <span>
#include <vector>

namespace kanariv::dsp::analyzer {

/// Number of musical frequency bands exposed by `AudioAnalyzer`.
inline constexpr std::size_t kBandCount = 6;

/**
 * @brief Canonical musical frequency band indices.
 * @ingroup kanariv_dsp_analyzer
 */
enum class BandId : std::size_t {
    SubBass = 0,  ///< 20 Hz - 80 Hz (kick fundamental, sub)
    Bass = 1,     ///< 80 Hz - 250 Hz (bassline, kick punch)
    LowMid = 2,   ///< 250 Hz - 800 Hz (body, snare fundamental, warm chords)
    Mid = 3,      ///< 800 Hz - 3 kHz (vocals, synth leads, guitars)
    Presence = 4, ///< 3 kHz - 6 kHz (snare crack, articulation)
    Air = 5,      ///< 6 kHz - 16 kHz (hi-hats, cymbals, shimmer)
};

/**
 * @brief Per-band values with both named fields and indexed array access.
 * @ingroup kanariv_dsp_analyzer
 */
struct BandValues {
    float subBass{0.0f};
    float bass{0.0f};
    float lowMid{0.0f};
    float mid{0.0f};
    float presence{0.0f};
    float air{0.0f};

    [[nodiscard]] constexpr std::array<float, kBandCount> asArray() const noexcept {
        return {subBass, bass, lowMid, mid, presence, air};
    }

    [[nodiscard]] constexpr float operator[](BandId id) const noexcept {
        switch (id) {
        case BandId::SubBass:
            return subBass;
        case BandId::Bass:
            return bass;
        case BandId::LowMid:
            return lowMid;
        case BandId::Mid:
            return mid;
        case BandId::Presence:
            return presence;
        case BandId::Air:
            return air;
        }
        return 0.0f;
    }

    constexpr void set(BandId id, float value) noexcept {
        switch (id) {
        case BandId::SubBass:
            subBass = value;
            break;
        case BandId::Bass:
            bass = value;
            break;
        case BandId::LowMid:
            lowMid = value;
            break;
        case BandId::Mid:
            mid = value;
            break;
        case BandId::Presence:
            presence = value;
            break;
        case BandId::Air:
            air = value;
            break;
        }
    }
};

/**
 * @brief Single onset detector output.
 * @ingroup kanariv_dsp_analyzer
 */
struct OnsetEvent {
    float strength{0.0f};  ///< Non-negative spectral flux strength.
    bool triggered{false}; ///< True on frames crossing the adaptive threshold.
};

/**
 * @brief Band-specialized onset events for percussion-aware visualization.
 * @ingroup kanariv_dsp_analyzer
 */
struct OnsetSet {
    OnsetEvent kick{};
    OnsetEvent snare{};
    OnsetEvent hat{};
    OnsetEvent overall{};
};

/**
 * @brief Time- and frequency-domain spectral descriptors.
 * @ingroup kanariv_dsp_analyzer
 */
struct SpectralDescriptors {
    float centroidHz{0.0f};  ///< Magnitude-weighted mean frequency (brightness).
    float flatness{0.0f};    ///< Geometric/arithmetic power ratio in [0, 1] (0=tonal, 1=noisy).
    float rolloffHz{0.0f};   ///< Frequency below which 85% of spectral energy lies.
    float rms{0.0f};         ///< Root-mean-square time-domain amplitude.
    float peak{0.0f};        ///< Maximum absolute time-domain sample.
    float crestFactor{0.0f}; ///< Peak / RMS (transient punchiness; 1.0 for square wave).
};

/**
 * @brief Live tempo and beat phase estimate from onset-strength autocorrelation.
 * @ingroup kanariv_dsp_analyzer
 */
struct BeatState {
    float bpm{0.0f};        ///< Estimated tempo in beats per minute (0 when undetermined).
    float confidence{0.0f}; ///< Normalized correlation confidence in [0, 1].
    float phase{0.0f};      ///< Beat cycle phase in [0, 1) (wraps to 0 on beat).
};

/**
 * @brief Complete multi-feature snapshot for one analysis hop.
 * @ingroup kanariv_dsp_analyzer
 */
struct AudioFeatures {
    BandValues bands{};           ///< Instantaneous band energies (RMS magnitude).
    BandValues envelopes{};       ///< Asymmetric fast-attack / slow-release followers.
    BandValues harmonicBands{};   ///< HPSS harmonic-masked band energies (synths/vocals/pads).
    BandValues percussiveBands{}; ///< HPSS percussive-masked band energies (drums/transients).
    float harmonicEnergy{0.0f};   ///< Total harmonic-masked energy.
    float percussiveEnergy{0.0f}; ///< Total percussive-masked energy.
    float harmonicRatio{0.5f};    ///< harmonic / (harmonic + percussive) in [0, 1].
    OnsetSet onsets{};
    SpectralDescriptors spectral{};
    BeatState beat{};
    std::uint64_t frameIndex{0};
};

/**
 * @brief Configuration for `AudioAnalyzer`.
 * @ingroup kanariv_dsp_analyzer
 */
struct AnalyzerConfig {
    float sampleRate{48000.0f};       ///< Input sample rate in Hz [8000, 384000].
    std::size_t fftSize{2048};        ///< Power-of-two analysis window size (>= 256).
    std::size_t hopSize{512};         ///< Samples between consecutive analysis frames (> 0).
    std::size_t hpssBands{64};        ///< Log-spaced bands for HPSS median filtering [16, 128].
    std::size_t hpssTimeFrames{9};    ///< Odd median window length along time axis [3, 21].
    std::size_t hpssFreqBins{9};      ///< Odd median window length along frequency axis [3, 21].
    float attackMs{8.0f};             ///< Envelope follower attack time constant in ms.
    float releaseMs{140.0f};          ///< Envelope follower release time constant in ms.
    float onsetSensitivity{1.6f};     ///< Adaptive onset threshold multiplier (> 0).
    float onsetCooldownMs{60.0f};     ///< Minimum spacing between repeated triggers per detector.
    float minBpm{60.0f};              ///< Minimum tempo searched by beat tracker.
    float maxBpm{200.0f};             ///< Maximum tempo searched by beat tracker.
    float beatHistorySeconds{6.0f};   ///< Onset-strength history duration for autocorrelation.
    float spectralCompression{10.0f}; ///< Log compression factor `k` in `log1p(k * mag)`.
};

/**
 * @brief Stateful real-time multi-feature audio analyzer.
 * @ingroup kanariv_dsp_analyzer
 */
class KANARIV_API AudioAnalyzer {
  public:
    /**
     * @brief Validate config, preallocate all scratch buffers, and construct an analyzer.
     * @param config Analysis parameters.
     * @return Initialized analyzer, or `InvalidArg` / `Internal` error.
     */
    static kanariv::utils::Expected<std::unique_ptr<AudioAnalyzer>>
    create(const AnalyzerConfig& config = {});

    AudioAnalyzer(AudioAnalyzer&&) noexcept;
    AudioAnalyzer& operator=(AudioAnalyzer&&) noexcept;
    ~AudioAnalyzer();
    AudioAnalyzer(const AudioAnalyzer&) = delete;
    AudioAnalyzer& operator=(const AudioAnalyzer&) = delete;

    /**
     * @brief Feed an arbitrary number of mono float PCM samples.
     * @details Accumulates into an internal ring buffer and runs an analysis frame
     * each time `hopSize` new samples arrive. Never allocates.
     * @return The most recent completed `AudioFeatures`, or `std::nullopt` if no hop completed.
     */
    [[nodiscard]] std::optional<AudioFeatures> push(std::span<const float> mono) noexcept;

    /**
     * @brief Synchronously analyze a single frame of exactly `fftSize` mono float samples.
     * @return `AudioFeatures` for the frame, or `InvalidArg` if `frame.size() != fftSize`.
     */
    [[nodiscard]] kanariv::utils::Expected<AudioFeatures>
    analyzeFrame(std::span<const float> frame);

    /// Most recently computed feature snapshot.
    [[nodiscard]] AudioFeatures latest() const noexcept;

    /// Active analyzer configuration.
    [[nodiscard]] const AnalyzerConfig& config() const noexcept;

    /// Reset all rolling history, envelopes, HPSS ring, onset state, and beat tracking.
    void reset() noexcept;

  private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
    explicit AudioAnalyzer(std::unique_ptr<Impl> impl) noexcept;
};

/**
 * @brief Single-frame role-aware spectrum analyzer outputting `0..255` bars.
 * @ingroup kanariv_dsp_analyzer
 * @details Combines log-spaced FFT magnitudes, Fitzgerald sliding-median HPSS
 * soft masking (harmonic vs percussive), log-compressed half-wave rectified
 * spectral-flux onset boost, role-aware asymmetric attack/decay envelopes, and
 * adaptive peak normalization into a single compact `0..255` bar array suitable
 * for direct `SpectrumReq` streaming with zero extra IPC round-trips.
 */
class KANARIV_API SmartSpectrumAnalyzer {
  public:
    SmartSpectrumAnalyzer(std::uint16_t bands, std::uint32_t sampleRate);
    ~SmartSpectrumAnalyzer();

    SmartSpectrumAnalyzer(const SmartSpectrumAnalyzer&) = delete;
    SmartSpectrumAnalyzer& operator=(const SmartSpectrumAnalyzer&) = delete;
    SmartSpectrumAnalyzer(SmartSpectrumAnalyzer&&) noexcept;
    SmartSpectrumAnalyzer& operator=(SmartSpectrumAnalyzer&&) noexcept;

    [[nodiscard]] std::uint16_t bands() const noexcept { return bands_; }
    [[nodiscard]] std::uint32_t sampleRate() const noexcept { return sampleRate_; }

    /// Feeds newly captured mono PCM float samples and returns `0..=255` smart bar levels.
    std::vector<std::uint8_t> execute(std::span<const float> pcm);

    /// Resets rolling history, HPSS spectrogram, envelopes, and adaptive peak tracking.
    void reset() noexcept;

  private:
    struct Impl;
    std::uint16_t bands_{64};
    std::uint32_t sampleRate_{48000};
    std::unique_ptr<Impl> impl_;
};

} // namespace kanariv::dsp::analyzer
