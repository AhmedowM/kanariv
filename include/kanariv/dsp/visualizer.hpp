#pragma once

/**
 * @file visualizer.hpp
 * @brief Raw-PCM transient punch & slow-gain reactivity tracker for visualizers.
 * @ingroup kanariv_dsp
 *
 * Computes genre-resilient visualizer reactivity signals directly from raw PCM
 * (completely independent of bar-spectrum auto-gain in `cava` or `smart`), using
 * zero-allocation 2nd-order Butterworth biquad band splitters:
 * - `bassEnergy`: normalized sustained sub-bass energy (28..120 Hz)
 * - `bassPunch`: transient spike above a rolling bass average (deadzone + power curve +
 *   fast-attack / snappy-decay envelope) — sustained drones settle, kicks/drops explode
 * - `midPunch`: snare / mid-range transient spike (150..500 Hz)
 * - `highEnergy`: crisp treble / hi-hat shimmer (>= 4 kHz)
 * - `overallEnergy`: slow-tracked loudness baseline (preserves intro-vs-drop contrast)
 *
 * @par Thread safety
 * A `VisualizerTracker` carries filter and envelope state and is not thread-safe.
 */

#include <cstddef>
#include <cstdint>
#include <kanariv/fwd.hpp>
#include <span>
#include <string_view>

namespace kanariv::dsp::visualizer {

/**
 * @brief Reactivity curve preset controlling deadzone, exponent, and envelope snap.
 * @ingroup kanariv_dsp
 */
enum class ReactivityPreset : std::uint8_t {
    Calm = 0,
    Balanced = 1,
    Punchy = 2,
};

/// Parses `"calm"`, `"balanced"`, or `"punchy"` (case-insensitive); defaults to `Balanced`.
[[nodiscard]] KANARIV_API ReactivityPreset parseReactivityPreset(std::string_view text) noexcept;

/// Returns the canonical wire label (`"calm"`, `"balanced"`, or `"punchy"`).
[[nodiscard]] constexpr std::string_view toString(ReactivityPreset preset) noexcept {
    switch (preset) {
    case ReactivityPreset::Calm:
        return "calm";
    case ReactivityPreset::Balanced:
        return "balanced";
    case ReactivityPreset::Punchy:
        return "punchy";
    }
    return "balanced";
}

/**
 * @brief Normalized `[0, 1]` reactivity signals shared across any visualizer shape.
 * @ingroup kanariv_dsp
 */
struct VisualizerSignals final {
    float bassEnergy{0.0f};    ///< Sustained sub-bass level (28..120 Hz) in [0, 1].
    float bassPunch{0.0f};     ///< Transient sub-bass kick/drop spike in [0, 1].
    float midPunch{0.0f};      ///< Transient snare/mid spike (150..500 Hz) in [0, 1].
    float highEnergy{0.0f};    ///< Treble/hi-hat energy (>= 4 kHz) in [0, 1].
    float overallEnergy{0.0f}; ///< Slow-tracked loudness level in [0, 1].
};

/**
 * @brief Stateful zero-allocation raw-PCM reactivity tracker (2nd-order Butterworth biquads).
 * @ingroup kanariv_dsp
 */
class KANARIV_API VisualizerTracker {
  public:
    explicit VisualizerTracker(std::uint32_t sampleRate = 48000,
                               ReactivityPreset preset = ReactivityPreset::Balanced) noexcept;

    /// Feeds newly captured mono float PCM samples and returns the latest `[0, 1]` signals.
    VisualizerSignals push(std::span<const float> mono) noexcept;

    /// Feeds interleaved stereo (L, R) float PCM directly without allocating a mono copy.
    VisualizerSignals pushInterleavedStereo(std::span<const float> stereo) noexcept;

    /// Updates sample rate and recomputes filter coefficients (resets state if rate changed).
    void setSampleRate(std::uint32_t sampleRate) noexcept;

    /// Live-switches the reactivity curve without resetting rolling loudness history.
    void setPreset(ReactivityPreset preset) noexcept;

    [[nodiscard]] std::uint32_t sampleRate() const noexcept { return sampleRate_; }
    [[nodiscard]] ReactivityPreset preset() const noexcept { return preset_; }
    [[nodiscard]] VisualizerSignals latest() const noexcept { return latest_; }

    /// Resets filter state, rolling averages, slow gain tracker, and envelopes.
    void reset() noexcept;

  private:
    struct Biquad {
        float b0{1.0f};
        float b1{0.0f};
        float b2{0.0f};
        float a1{0.0f};
        float a2{0.0f};
        float z1{0.0f};
        float z2{0.0f};

        float process(float x) noexcept {
            const float y = b0 * x + z1;
            float nz1 = b1 * x - a1 * y + z2;
            float nz2 = b2 * x - a2 * y;
            // Flush denormals to zero to avoid CPU slowdowns on quiet tails.
            if (nz1 > -1.0e-20f && nz1 < 1.0e-20f)
                nz1 = 0.0f;
            if (nz2 > -1.0e-20f && nz2 < 1.0e-20f)
                nz2 = 0.0f;
            z1 = nz1;
            z2 = nz2;
            return y;
        }

        void reset() noexcept {
            z1 = 0.0f;
            z2 = 0.0f;
        }
    };

    struct PresetParams {
        float deadzone;
        float exponent;
        float gain;
        float attackMs;
        float decayMs;
    };

    static PresetParams paramsFor(ReactivityPreset preset) noexcept;
    static Biquad makeButterworthLowpass(float cutoffHz, float sampleRate) noexcept;
    static Biquad makeButterworthHighpass(float cutoffHz, float sampleRate) noexcept;

    void processSample(float raw) noexcept;
    void recomputeCoeffs() noexcept;
    void processHop() noexcept;

    std::uint32_t sampleRate_{48000};
    ReactivityPreset preset_{ReactivityPreset::Balanced};
    std::size_t hopSize_{256};
    std::size_t samplesInHop_{0};

    // 2nd-order Butterworth biquad splitters (12 dB/oct rolloff per band edge).
    Biquad dcHighpass_{};
    Biquad bassLowpass_{};
    Biquad midHighpass_{};
    Biquad midLowpass_{};
    Biquad highHighpass_{};

    // Per-hop squared accumulators.
    double bassSumSq_{0.0};
    double midSumSq_{0.0};
    double highSumSq_{0.0};
    double overallSumSq_{0.0};

    // Slow loudness baseline & short rolling transient baselines.
    float slowRms_{0.08f};
    float slowBassRms_{0.06f};
    float slowMidRms_{0.05f};
    float slowHighRms_{0.04f};
    float avgBass_{0.0f};
    float avgMid_{0.0f};

    // Envelope states.
    float envBassEnergy_{0.0f};
    float envBassPunch_{0.0f};
    float envMidPunch_{0.0f};
    float envHighEnergy_{0.0f};
    float envOverall_{0.0f};

    VisualizerSignals latest_{};
};

} // namespace kanariv::dsp::visualizer
