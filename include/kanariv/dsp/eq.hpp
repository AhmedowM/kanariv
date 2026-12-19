#pragma once

/**
 * @file eq.hpp
 * @brief Biquad filters, 10-band graphic EQ, parametric EQ, and soft limiter.
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp_eq kanariv.dsp.eq
 *
 * Reference-grade double-precision coefficient design using the Robert
 * Bristow-Johnson (RBJ) Audio EQ Cookbook (same formulation used by KFR and
 * JUCE) executed in Transposed Direct Form II (TDF-II) for superior numerical
 * stability at low cutoff frequencies and high sample rates.
 *
 * All `processInterleaved()` calls are allocation-free and operate in place on
 * interleaved float PCM buffers.
 *
 * @par Thread safety
 * Filter and EQ objects hold per-channel delay state and are not thread-safe.
 * Use one instance per processing thread.
 */

#include <array>
#include <cstddef>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <span>
#include <vector>

namespace kanariv::dsp::eq {

/// Number of bands in the ISO 10-band graphic equalizer.
inline constexpr std::size_t kGraphicEq10BandCount = 10;

/// ISO octave center frequencies (Hz) for a standard 10-band graphic EQ.
inline constexpr std::array<double, kGraphicEq10BandCount> kGraphicEq10Frequencies{
    31.5, 63.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0,
};

/**
 * @brief Supported second-order IIR filter shapes.
 * @ingroup kanariv_dsp_eq
 */
enum class BiquadType {
    LowPass,
    HighPass,
    BandPass,
    Notch,
    Peaking,
    LowShelf,
    HighShelf,
};

/**
 * @brief Musical parameters defining a single biquad stage.
 * @ingroup kanariv_dsp_eq
 */
struct BiquadParams {
    BiquadType type{BiquadType::Peaking};
    double frequencyHz{1000.0}; ///< Center/cutoff frequency in Hz (0 < f < Nyquist).
    double q{0.7071067811865476}; ///< Quality factor (> 0). Default: Butterworth 1/sqrt(2).
    double gainDb{0.0};         ///< Gain in dB (used by Peaking, LowShelf, HighShelf).
};

/**
 * @brief Normalized RBJ second-order IIR coefficients (`a0` divided out).
 * @ingroup kanariv_dsp_eq
 * @details Transfer function:
 * `H(z) = (b0 + b1*z^-1 + b2*z^-2) / (1 + a1*z^-1 + a2*z^-2)`
 */
struct BiquadCoeffs {
    double b0{1.0};
    double b1{0.0};
    double b2{0.0};
    double a1{0.0};
    double a2{0.0};

    /// Magnitude response `|H(e^{j*2*pi*f/fs})|` at `freqHz`.
    [[nodiscard]] KANARIV_API double magnitudeAt(double sampleRate, double freqHz) const noexcept;
};

/**
 * @brief Design normalized RBJ biquad coefficients for the given sample rate.
 * @ingroup kanariv_dsp_eq
 * @return Normalized coefficients, or `InvalidArg` if inputs are out of range.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<BiquadCoeffs>
designBiquad(double sampleRate, const BiquadParams& params) noexcept;

/**
 * @brief Multi-channel Transposed Direct Form II biquad filter.
 * @ingroup kanariv_dsp_eq
 */
class KANARIV_API BiquadFilter {
  public:
    BiquadFilter() = default;
    explicit BiquadFilter(std::size_t channels, const BiquadCoeffs& coeffs = {});

    void configure(std::size_t channels, const BiquadCoeffs& coeffs);
    void setCoeffs(const BiquadCoeffs& coeffs) noexcept;
    [[nodiscard]] const BiquadCoeffs& coeffs() const noexcept { return coeffs_; }
    [[nodiscard]] std::size_t channels() const noexcept { return channels_; }

    /// Process interleaved float samples in place (`size` must be a multiple of `channels`).
    void processInterleaved(std::span<float> interleaved) noexcept;

    /// Clear all per-channel delay states without changing coefficients.
    void reset() noexcept;

  private:
    std::size_t channels_{0};
    BiquadCoeffs coeffs_{};
    // Per-channel TDF-II states (s1, s2) packed as [2*ch + 0], [2*ch + 1].
    std::vector<double> state_;
};

/**
 * @brief Smooth soft-knee peak limiter preventing digital clipping after EQ/ReplayGain.
 * @ingroup kanariv_dsp_eq
 * @details Below `thresholdLinear`, signal passes unmodified (bit-transparent).
 * Above the knee, a smooth hyperbolic-tangent curve asymptotically approaches
 * `ceilingLinear` (default 1.0 = 0 dBFS).
 */
class KANARIV_API SoftLimiter {
  public:
    explicit SoftLimiter(double thresholdDb = -1.0, double ceilingDb = 0.0) noexcept;

    void setThresholdDb(double thresholdDb) noexcept;
    void setCeilingDb(double ceilingDb) noexcept;
    [[nodiscard]] double thresholdDb() const noexcept { return thresholdDb_; }
    [[nodiscard]] double ceilingDb() const noexcept { return ceilingDb_; }

    /// Apply soft limiting to a single sample.
    [[nodiscard]] float processSample(float x) const noexcept;

    /// Apply soft limiting in place over a buffer of samples.
    void processInPlace(std::span<float> samples) const noexcept;

  private:
    double thresholdDb_{-1.0};
    double ceilingDb_{0.0};
    double thresholdLin_{0.8912509381337456};
    double ceilingLin_{1.0};
    double headroom_{0.1087490618662544};
};

/**
 * @brief Single band descriptor for `ParametricEq`.
 * @ingroup kanariv_dsp_eq
 */
struct EqBand {
    BiquadParams params{};
    bool enabled{true};
};

/**
 * @brief Multi-band parametric equalizer with preamp and optional soft limiter.
 * @ingroup kanariv_dsp_eq
 */
class KANARIV_API ParametricEq {
  public:
    /**
     * @brief Construct a parametric EQ for `sampleRate` and `channels` (1..8).
     */
    [[nodiscard]] static kanariv::utils::Expected<ParametricEq>
    create(double sampleRate, std::size_t channels, std::span<const EqBand> bands = {});

    [[nodiscard]] kanariv::utils::Expected<void> setBands(std::span<const EqBand> bands);
    [[nodiscard]] kanariv::utils::Expected<void> setBand(std::size_t index, const EqBand& band);
    void setPreampDb(double preampDb) noexcept;
    void setEnabled(bool enabled) noexcept { enabled_ = enabled; }
    void setSoftLimiterEnabled(bool enabled) noexcept { limiterEnabled_ = enabled; }
    void setSoftLimiter(const SoftLimiter& limiter) noexcept { limiter_ = limiter; }

    [[nodiscard]] double sampleRate() const noexcept { return sampleRate_; }
    [[nodiscard]] std::size_t channels() const noexcept { return channels_; }
    [[nodiscard]] std::size_t bandCount() const noexcept { return bands_.size(); }
    [[nodiscard]] double preampDb() const noexcept { return preampDb_; }
    [[nodiscard]] bool isEnabled() const noexcept { return enabled_; }
    [[nodiscard]] bool isSoftLimiterEnabled() const noexcept { return limiterEnabled_; }

    /// Process interleaved float PCM in place (allocation-free).
    void processInterleaved(std::span<float> interleaved) noexcept;

    /// Clear all filter delay states.
    void reset() noexcept;

  private:
    ParametricEq(double sampleRate, std::size_t channels) noexcept;

    double sampleRate_{48000.0};
    std::size_t channels_{2};
    double preampDb_{0.0};
    float preampLin_{1.0f};
    bool enabled_{true};
    bool limiterEnabled_{true};
    SoftLimiter limiter_{};
    std::vector<EqBand> bands_;
    std::vector<BiquadFilter> filters_;
};

/**
 * @brief Standard ISO 10-band graphic equalizer with preamp and optional soft limiter.
 * @ingroup kanariv_dsp_eq
 */
class KANARIV_API GraphicEq10 {
  public:
    [[nodiscard]] static kanariv::utils::Expected<GraphicEq10> create(double sampleRate,
                                                                      std::size_t channels);

    /// Set gain in dB (clamped to `[-24, +24]`) for band `0..9`.
    [[nodiscard]] kanariv::utils::Expected<void> setBandGainDb(std::size_t band, double gainDb);
    /// Set all 10 band gains at once.
    [[nodiscard]] kanariv::utils::Expected<void>
    setGainsDb(const std::array<double, kGraphicEq10BandCount>& gainsDb);
    [[nodiscard]] double bandGainDb(std::size_t band) const noexcept;

    void setPreampDb(double preampDb) noexcept { eq_.setPreampDb(preampDb); }
    void setEnabled(bool enabled) noexcept { eq_.setEnabled(enabled); }
    void setSoftLimiterEnabled(bool enabled) noexcept { eq_.setSoftLimiterEnabled(enabled); }
    void setSoftLimiter(const SoftLimiter& limiter) noexcept { eq_.setSoftLimiter(limiter); }

    /// Process interleaved float PCM in place (allocation-free).
    void processInterleaved(std::span<float> interleaved) noexcept {
        eq_.processInterleaved(interleaved);
    }

    /// Clear all filter delay states.
    void reset() noexcept { eq_.reset(); }

  private:
    explicit GraphicEq10(ParametricEq eq) noexcept;

    ParametricEq eq_;
    std::array<double, kGraphicEq10BandCount> gainsDb_{};
};

} // namespace kanariv::dsp::eq
