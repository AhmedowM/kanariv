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
    CavaAnalyzer(std::uint16_t bands, std::uint32_t sampleRate);
    ~CavaAnalyzer();

    CavaAnalyzer(const CavaAnalyzer&) = delete;
    CavaAnalyzer& operator=(const CavaAnalyzer&) = delete;
    CavaAnalyzer(CavaAnalyzer&&) noexcept;
    CavaAnalyzer& operator=(CavaAnalyzer&&) noexcept;

    /// Returns the configured number of frequency bands.
    [[nodiscard]] std::uint16_t bands() const noexcept { return bands_; }
    /// Returns the configured input sample rate in Hz.
    [[nodiscard]] std::uint32_t sampleRate() const noexcept { return sampleRate_; }

    /// Feeds mono PCM float samples (`-1.0..=1.0`) and returns `0..=255` band levels.
    std::vector<std::uint8_t> execute(std::span<const float> pcm);

  private:
    struct Impl;
    std::uint16_t bands_{32};
    std::uint32_t sampleRate_{48000};
    std::unique_ptr<Impl> impl_;
};

} // namespace kanariv::dsp::cava
