#pragma once

/**
 * @file silence_detector.hpp
 * @brief Real-time lock-free RMS/dBFS silence detector and trimmer.
 * @ingroup kanariv_dsp
 */

#include <cstddef>
#include <kanariv/fwd.hpp>
#include <span>

namespace kanariv::dsp::silence {

/**
 * @brief Configuration for RMS/dBFS silence detection.
 * @ingroup kanariv_dsp
 */
struct SilenceConfig {
    double thresholdDb{-45.0}; ///< Silence threshold in dBFS (e.g. -45 dBFS).
    double minSilenceMs{250.0}; ///< Minimum continuous silence before skipping.
    double spliceMs{15.0};      ///< Short cosine fade splice duration at cut boundaries.
};

/**
 * @brief Stateful block-based RMS silence detector (zero allocations in hot path).
 * @ingroup kanariv_dsp
 */
class KANARIV_API SilenceDetector {
  public:
    SilenceDetector() noexcept = default;
    explicit SilenceDetector(double sampleRate, std::size_t channels,
                             SilenceConfig cfg = {}) noexcept;

    void configure(double sampleRate, std::size_t channels, SilenceConfig cfg) noexcept;
    void reset() noexcept;

    /// Computes RMS level of an interleaved float block in dBFS (clamped to -120 dBFS).
    [[nodiscard]] static double blockRmsDb(std::span<const float> interleaved) noexcept;

    /**
     * @brief Evaluates a PCM block and returns true if this block should be skipped as silence.
     * @details Tracks consecutive silent frames; returns true only once `minSilenceMs` has elapsed.
     */
    [[nodiscard]] bool shouldSkipBlock(std::span<const float> interleaved) noexcept;

    /// Applies a short cosine fade-in to `interleaved` when resuming after skipped silence.
    void applyResumeSplice(std::span<float> interleaved) noexcept;

  private:
    double sampleRate_{48000.0};
    std::size_t channels_{2};
    SilenceConfig cfg_{};
    double thresholdLin_{0.00562341325};
    std::size_t minSilenceFrames_{12000};
    std::size_t spliceFrames_{720};
    std::size_t silentFramesAccum_{0};
    bool inSkippedSilence_{false};
    std::size_t pendingSplicePos_{0};
    bool spliceActive_{false};
};

} // namespace kanariv::dsp::silence
