#pragma once

/**
 * @file timestretch.hpp
 * @brief Pure C++ WSOLA (Waveform Similarity Overlap-Add) time-stretcher.
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp_timestretch kanariv.dsp.timestretch
 *
 * Preserves pitch across playback speeds in `[0.5, 2.0]` using Hann-windowed
 * overlap-add with normalized cross-correlation best-match alignment. Zero
 * third-party dependencies.
 */

#include <cstddef>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <span>
#include <vector>

namespace kanariv::dsp::timestretch {

/**
 * @brief Multi-channel WSOLA time-stretcher preserving pitch across `0.5x..2.0x`.
 * @ingroup kanariv_dsp_timestretch
 */
class KANARIV_API WsolaStretcher {
  public:
    static constexpr double kMinRate = 0.5;
    static constexpr double kMaxRate = 2.0;

    /**
     * @brief Create a stretcher for `sampleRate` (8000..384000 Hz) and `channels` (1..8).
     */
    [[nodiscard]] static kanariv::utils::Expected<WsolaStretcher>
    create(double sampleRate, std::size_t channels);

    /// Set playback speed ratio (clamped to `[0.5, 2.0]`; `1.0` = neutral passthrough).
    void setRate(double rate) noexcept;
    [[nodiscard]] double rate() const noexcept { return rate_; }
    [[nodiscard]] double sampleRate() const noexcept { return sampleRate_; }
    [[nodiscard]] std::size_t channels() const noexcept { return channels_; }

    /// Clear internal streaming input and overlap state (call on seek or track change).
    void reset() noexcept;

    /**
     * @brief Time-stretch a standalone block of interleaved float PCM.
     * @details When `rate == 1.0`, returns a direct copy of `input`.
     */
    [[nodiscard]] std::vector<float> process(std::span<const float> input);

    /**
     * @brief Time-stretch a streaming chunk of interleaved float PCM (any chunk size).
     * @details Buffers incoming frames internally and emits seamless Hann overlap-add
     *          hops as soon as enough lookahead is available, preserving pitch across
     *          arbitrary small decoder chunks (e.g. 512..1024 frames).
     */
    [[nodiscard]] std::vector<float> processStreaming(std::span<const float> input);

    /**
     * @brief Drain remaining buffered streaming frames at end-of-stream and reset state.
     */
    [[nodiscard]] std::vector<float> flush();

  private:
    WsolaStretcher(double sampleRate, std::size_t channels) noexcept;

    double sampleRate_{48000.0};
    std::size_t channels_{2};
    double rate_{1.0};
    std::size_t winFrames_{1024};
    std::size_t synHop_{512};
    std::size_t searchFrames_{256};
    std::vector<float> window_;

    // Streaming WSOLA state.
    std::vector<float> streamIn_;
    std::vector<float> overlapTail_;
    std::vector<float> prevRef_;
    bool hasOverlap_{false};
    double nextIdealIn_{0.0};
};

} // namespace kanariv::dsp::timestretch
