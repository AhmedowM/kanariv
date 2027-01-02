#pragma once

/**
 * @file effects.hpp
 * @brief Modular lock-free, zero-allocation inline DSP effects suite.
 * @ingroup kanariv_dsp
 *
 * Provides Bass Boost (low-shelf + subtle harmonic warmth), Schroeder/Freeverb Reverb,
 * Stereo Widener & Vocal Removal (Mid/Side), and 8D Circular Auto-Panner.
 * All `processInterleaved()` methods are allocation-free and real-time audio-thread safe.
 */

#include <array>
#include <cstddef>
#include <kanariv/dsp/eq.hpp>
#include <kanariv/fwd.hpp>
#include <span>
#include <vector>

namespace kanariv::dsp::effects {

/**
 * @brief Low-shelf bass boost with gentle harmonic saturation.
 * @ingroup kanariv_dsp
 */
class KANARIV_API BassBoost {
  public:
    void configure(double sampleRate, std::size_t channels) noexcept;
    void setParams(bool enabled, float boostDb) noexcept;
    void reset() noexcept;
    void processInterleaved(std::span<float> interleaved) noexcept;

  private:
    double sampleRate_{48000.0};
    std::size_t channels_{2};
    bool enabled_{false};
    float boostDb_{0.0f};
    kanariv::dsp::eq::BiquadFilter shelf_{};
};

/**
 * @brief Compact Schroeder/Freeverb stereo reverb (4 parallel combs + 2 series allpasses).
 * @ingroup kanariv_dsp
 */
class KANARIV_API Reverb {
  public:
    void configure(double sampleRate, std::size_t channels);
    void setParams(bool enabled, float roomSize, float damping, float wetMix) noexcept;
    void reset() noexcept;
    void processInterleaved(std::span<float> interleaved) noexcept;

  private:
    struct Comb {
        std::vector<float> buf;
        std::size_t idx{0};
        float filterStore{0.0f};
        float process(float in, float feedback, float damp1, float damp2) noexcept;
    };
    struct Allpass {
        std::vector<float> buf;
        std::size_t idx{0};
        float process(float in) noexcept;
    };

    double sampleRate_{48000.0};
    std::size_t channels_{2};
    bool enabled_{false};
    float roomSize_{0.5f};
    float damping_{0.5f};
    float wetMix_{0.25f};
    std::array<Comb, 4> combsL_{};
    std::array<Comb, 4> combsR_{};
    std::array<Allpass, 2> allpassL_{};
    std::array<Allpass, 2> allpassR_{};
};

/**
 * @brief Mid/Side stereo widener (`width` in `[0.0, 2.0]`) and Karaoke vocal removal.
 * @ingroup kanariv_dsp
 */
class KANARIV_API StereoWidener {
  public:
    void setParams(float width, bool vocalRemoval) noexcept;
    void processInterleaved(std::span<float> interleaved, std::size_t channels) noexcept;

  private:
    float width_{1.0f};
    bool vocalRemoval_{false};
};

/**
 * @brief 8D circular azimuth auto-panner (smooth LFO equal-power L/R pan).
 * @ingroup kanariv_dsp
 */
class KANARIV_API AutoPanner {
  public:
    void configure(double sampleRate) noexcept;
    void setParams(bool enabled, float rateHz, float depth) noexcept;
    void reset() noexcept { phase_ = 0.0; }
    void processInterleaved(std::span<float> interleaved, std::size_t channels) noexcept;

  private:
    double sampleRate_{48000.0};
    bool enabled_{false};
    float rateHz_{0.25f};
    float depth_{0.85f};
    double phase_{0.0};
};

} // namespace kanariv::dsp::effects
