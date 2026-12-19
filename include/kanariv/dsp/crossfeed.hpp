#pragma once

/**
 * @file crossfeed.hpp
 * @brief Bauer stereophonic-to-binaural (bs2b-style) headphone crossfeed.
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp_crossfeed kanariv.dsp.crossfeed
 *
 * Reduces super-stereo listening fatigue on headphones by feeding a low-pass
 * filtered copy of each channel into the opposite ear with matching high-shelf
 * attenuation on the direct path, based on the classic Bauer / bs2b model.
 *
 * Allocation-free and real-time safe on `processInterleaved()`.
 */

#include <cstddef>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <span>

namespace kanariv::dsp::crossfeed {

/**
 * @brief Built-in bs2b-compatible headphone crossfeed presets.
 * @ingroup kanariv_dsp_crossfeed
 */
enum class CrossfeedPreset {
    Off,     ///< Bypassed (bit-transparent).
    Default, ///< Classic bs2b default: 700 Hz cutoff, 4.5 dB feed level.
    Cmoy,    ///< Chu Moy's popular circuit: 700 Hz cutoff, 6.0 dB feed level.
    Jmeier,  ///< Jan Meier's Corda-style gentle crossfeed: 650 Hz cutoff, 9.5 dB feed level.
};

/**
 * @brief Configuration parameters for `Crossfeed`.
 * @ingroup kanariv_dsp_crossfeed
 */
struct CrossfeedConfig {
    double cutoffHz{700.0}; ///< Crossfeed low-pass cutoff frequency in Hz [300, 2000].
    double feedDb{4.5};     ///< Crossfeed attenuation level in dB [1.0, 15.0].
    bool enabled{false};
};

/// Returns the canonical `CrossfeedConfig` for a built-in preset.
[[nodiscard]] KANARIV_API CrossfeedConfig presetConfig(CrossfeedPreset preset) noexcept;

/**
 * @brief Stateful Bauer / bs2b headphone crossfeed processor (stereo interleaved).
 * @ingroup kanariv_dsp_crossfeed
 */
class KANARIV_API Crossfeed {
  public:
    Crossfeed() = default;

    /// Initialize for `sampleRate` (8000..384000 Hz) with the given preset.
    [[nodiscard]] static kanariv::utils::Expected<Crossfeed>
    create(double sampleRate, CrossfeedPreset preset = CrossfeedPreset::Off);

    /// Apply a built-in preset without reallocating.
    void setPreset(CrossfeedPreset preset) noexcept;

    /// Apply custom parameters (clamped to valid ranges).
    void setConfig(const CrossfeedConfig& config) noexcept;

    [[nodiscard]] const CrossfeedConfig& config() const noexcept { return config_; }
    [[nodiscard]] double sampleRate() const noexcept { return sampleRate_; }
    [[nodiscard]] bool isEnabled() const noexcept { return config_.enabled; }

    /// Process interleaved stereo float frames in place (no-op when disabled or channels != 2).
    void processInterleaved(std::span<float> interleaved, std::size_t channels) noexcept;

    /// Clear filter delay state.
    void reset() noexcept;

  private:
    Crossfeed(double sampleRate, const CrossfeedConfig& config) noexcept;
    void updateCoeffs() noexcept;

    double sampleRate_{48000.0};
    CrossfeedConfig config_{};
    // Direct high-shelf + crossfeed low-pass one-pole IIR coefficients (double precision).
    double a0Lo_{1.0};
    double b1Lo_{0.0};
    double a0Hi_{1.0};
    double a1Hi_{0.0};
    double b1Hi_{0.0};
    double gain_{1.0};
    // Per-channel state: [0] = L, [1] = R.
    double lastLoL_{0.0};
    double lastLoR_{0.0};
    double lastHiL_{0.0};
    double lastHiR_{0.0};
    double lastInL_{0.0};
    double lastInR_{0.0};
};

} // namespace kanariv::dsp::crossfeed
