#pragma once

/**
 * @file visualizer.hpp
 * @brief Raw-PCM transient punch & slow-gain reactivity tracker for visualizers.
 * @ingroup kanariv_dsp
 *
 * Computes genre-resilient visualizer reactivity signals directly from raw mono
 * float PCM (completely independent of bar-spectrum auto-gain in `cava` or `smart`):
 * - `bassEnergy`: normalized sustained sub-bass energy (30..120 Hz)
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
    float bassEnergy{0.0f};    ///< Sustained sub-bass level (30..120 Hz) in [0, 1].
    float bassPunch{0.0f};     ///< Transient sub-bass kick/drop spike in [0, 1].
    float midPunch{0.0f};      ///< Transient snare/mid spike (150..500 Hz) in [0, 1].
    float highEnergy{0.0f};    ///< Treble/hi-hat energy (>= 4 kHz) in [0, 1].
    float overallEnergy{0.0f}; ///< Slow-tracked loudness level in [0, 1].
};

/**
 * @brief Stateful zero-allocation raw-PCM reactivity tracker.
 * @ingroup kanariv_dsp
 */
class KANARIV_API VisualizerTracker {
  public:
    explicit VisualizerTracker(std::uint32_t sampleRate = 48000,
                               ReactivityPreset preset = ReactivityPreset::Balanced) noexcept;

    /// Feeds newly captured mono float PCM samples and returns the latest `[0, 1]` signals.
    VisualizerSignals push(std::span<const float> mono) noexcept;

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
    struct PresetParams {
        float deadzone;
        float exponent;
        float gain;
        float attackMs;
        float decayMs;
    };

    static PresetParams paramsFor(ReactivityPreset preset) noexcept;
    void recomputeCoeffs() noexcept;
    void processHop() noexcept;

    std::uint32_t sampleRate_{48000};
    ReactivityPreset preset_{ReactivityPreset::Balanced};
    std::size_t hopSize_{256};
    std::size_t samplesInHop_{0};

    // Lightweight 1st-order RC filter states for zero-overhead band splitting.
    float lpDcCoeff_{0.0f};
    float lpBassCoeff_{0.0f};
    float lpMidLoCoeff_{0.0f};
    float lpMidHiCoeff_{0.0f};
    float lpHighCoeff_{0.0f};

    float dcState_{0.0f};
    float bassState1_{0.0f};
    float bassState2_{0.0f};
    float midLoState_{0.0f};
    float midHiState_{0.0f};
    float highState_{0.0f};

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
