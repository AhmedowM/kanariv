#pragma once

/**
 * @file timestretch.hpp
 * @brief High-quality pitch-preserving time-stretcher powered by `signalsmith-stretch` (MIT).
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp_timestretch kanariv.dsp.timestretch
 *
 * Preserves pitch across playback speeds in `[0.5, 2.0]` using Signalsmith Stretch's
 * phase-vocoder, transient-preserving STFT engine (MIT licensed, header-only).
 * Keeps the `WsolaStretcher` class name for full API compatibility with callers.
 */

#include <cstddef>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <span>
#include <vector>

namespace kanariv::dsp::timestretch {

/**
 * @brief Multi-channel pitch-preserving time-stretcher across `0.5x..2.0x`.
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

    WsolaStretcher(WsolaStretcher&&) noexcept;
    WsolaStretcher& operator=(WsolaStretcher&&) noexcept;
    ~WsolaStretcher();
    WsolaStretcher(const WsolaStretcher&) = delete;
    WsolaStretcher& operator=(const WsolaStretcher&) = delete;

    /// Set playback speed ratio (clamped to `[0.5, 2.0]`; `1.0` = neutral passthrough).
    void setRate(double rate) noexcept;
    [[nodiscard]] double rate() const noexcept { return rate_; }
    [[nodiscard]] double sampleRate() const noexcept { return sampleRate_; }
    [[nodiscard]] std::size_t channels() const noexcept { return channels_; }

    /// Clear internal streaming state (call on seek or track change).
    void reset() noexcept;

    /**
     * @brief Time-stretch a standalone block of interleaved float PCM.
     * @details When `rate == 1.0`, returns a direct copy of `input`.
     */
    [[nodiscard]] std::vector<float> process(std::span<const float> input);

    /**
     * @brief Time-stretch a streaming chunk of interleaved float PCM (any chunk size).
     * @details Emits phase-coherent stretched frames preserving pitch across arbitrary
     *          decoder chunk sizes (e.g. 512..1024 frames) with zero long-term drift.
     */
    [[nodiscard]] std::vector<float> processStreaming(std::span<const float> input);

    /**
     * @brief Drain remaining latency-buffered frames at end-of-stream and reset state.
     */
    [[nodiscard]] std::vector<float> flush();

  private:
    struct Impl;
    WsolaStretcher(double sampleRate, std::size_t channels);

    double sampleRate_{48000.0};
    std::size_t channels_{2};
    double rate_{1.0};
    std::unique_ptr<Impl> impl_;
};

} // namespace kanariv::dsp::timestretch
