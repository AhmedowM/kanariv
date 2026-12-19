#pragma once

#include <cstdint>
#include <kanariv/fwd.hpp>
#include <memory>
#include <span>
#include <vector>

namespace kanariv::dsp::cava {

/**
 * @brief Stateful native `cavacore` spectrum analyzer.
 * @details Wraps `karlstav/cava`'s `cavacore` DSP engine (integral, gravity,
 * and auto-sensitivity smoothing) backed by `kanariv::dsp::fft::FftPlan`.
 */
class KANARIV_API CavaAnalyzer {
  public:
    CavaAnalyzer(std::uint16_t bands, std::uint32_t sampleRate, bool stereo = false);
    ~CavaAnalyzer();

    CavaAnalyzer(const CavaAnalyzer&) = delete;
    CavaAnalyzer& operator=(const CavaAnalyzer&) = delete;
    CavaAnalyzer(CavaAnalyzer&&) noexcept;
    CavaAnalyzer& operator=(CavaAnalyzer&&) noexcept;

    /// Returns the configured number of frequency bands.
    [[nodiscard]] std::uint16_t bands() const noexcept { return bands_; }
    /// Returns the configured input sample rate in Hz.
    [[nodiscard]] std::uint32_t sampleRate() const noexcept { return sampleRate_; }
    /// Returns true when initialized for interleaved stereo input with center-mirrored output.
    [[nodiscard]] bool isStereo() const noexcept { return stereo_; }

    /// Feeds mono PCM float samples (`-1.0..=1.0`) and returns `0..=255` band levels.
    std::vector<std::uint8_t> execute(std::span<const float> pcm);

    /// Feeds interleaved stereo (L, R) float samples and returns center-mirrored `0..=255` levels.
    /// Left half is reversed (high -> bass), right half is forward (bass -> high), matching
    /// official `cava` (`cava.c:1517-1531`).
    std::vector<std::uint8_t> executeStereo(std::span<const float> interleavedStereo);

  private:
    struct Impl;
    std::uint16_t bands_{32};
    std::uint32_t sampleRate_{48000};
    bool stereo_{false};
    std::unique_ptr<Impl> impl_;
};

} // namespace kanariv::dsp::cava
