#include <algorithm>
#include <array>
#include <cmath>
#include <complex>
#include <cstddef>
#include <kanariv/dsp/eq.hpp>
#include <kanariv/utils/error.hpp>
#include <numbers>
#include <span>
#include <utility>
#include <vector>

namespace kanariv::dsp::eq {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

inline constexpr double kMinSampleRate = 8000.0;
inline constexpr double kMaxSampleRate = 384000.0;
inline constexpr std::size_t kMaxChannels = 8;
inline constexpr double kGraphicEqQ = 1.4142135623730951; // ~1 octave bandwidth
inline constexpr double kMaxBandGainDb = 24.0;

[[nodiscard]] double dbToLinear(double db) noexcept { return std::pow(10.0, db / 20.0); }

} // namespace

double BiquadCoeffs::magnitudeAt(double sampleRate, double freqHz) const noexcept {
    if (!std::isfinite(sampleRate) || sampleRate <= 0.0 || !std::isfinite(freqHz))
        return 0.0;
    const double w = 2.0 * std::numbers::pi * freqHz / sampleRate;
    const std::complex<double> z1{std::cos(-w), std::sin(-w)};
    const std::complex<double> z2 = z1 * z1;
    const std::complex<double> num = b0 + b1 * z1 + b2 * z2;
    const std::complex<double> den = 1.0 + a1 * z1 + a2 * z2;
    const double denMag = std::abs(den);
    return (denMag > 0.0) ? (std::abs(num) / denMag) : 0.0;
}

kanariv::utils::Expected<BiquadCoeffs> designBiquad(double sampleRate,
                                                    const BiquadParams& params) noexcept {
    if (!std::isfinite(sampleRate) || sampleRate < kMinSampleRate || sampleRate > kMaxSampleRate)
        return std::unexpected(Error{StatusCode::InvalidArg, "invalid sample rate for biquad"});
    const double nyquist = sampleRate * 0.5;
    if (!std::isfinite(params.frequencyHz) || params.frequencyHz <= 0.0 ||
        params.frequencyHz >= nyquist)
        return std::unexpected(Error{StatusCode::InvalidArg, "biquad frequency out of range"});
    if (!std::isfinite(params.q) || params.q <= 0.0)
        return std::unexpected(Error{StatusCode::InvalidArg, "biquad Q must be > 0"});
    if (!std::isfinite(params.gainDb))
        return std::unexpected(Error{StatusCode::InvalidArg, "biquad gainDb must be finite"});

    // Robert Bristow-Johnson (RBJ) Audio EQ Cookbook formulas.
    const double w0 = 2.0 * std::numbers::pi * params.frequencyHz / sampleRate;
    const double cosW0 = std::cos(w0);
    const double sinW0 = std::sin(w0);
    const double alpha = sinW0 / (2.0 * params.q);
    const double a = std::pow(10.0, params.gainDb / 40.0); // sqrt(10^(dB/20))

    double b0 = 1.0;
    double b1 = 0.0;
    double b2 = 0.0;
    double a0 = 1.0;
    double a1 = 0.0;
    double a2 = 0.0;

    switch (params.type) {
    case BiquadType::LowPass:
        b0 = (1.0 - cosW0) * 0.5;
        b1 = 1.0 - cosW0;
        b2 = (1.0 - cosW0) * 0.5;
        a0 = 1.0 + alpha;
        a1 = -2.0 * cosW0;
        a2 = 1.0 - alpha;
        break;
    case BiquadType::HighPass:
        b0 = (1.0 + cosW0) * 0.5;
        b1 = -(1.0 + cosW0);
        b2 = (1.0 + cosW0) * 0.5;
        a0 = 1.0 + alpha;
        a1 = -2.0 * cosW0;
        a2 = 1.0 - alpha;
        break;
    case BiquadType::BandPass:
        b0 = alpha;
        b1 = 0.0;
        b2 = -alpha;
        a0 = 1.0 + alpha;
        a1 = -2.0 * cosW0;
        a2 = 1.0 - alpha;
        break;
    case BiquadType::Notch:
        b0 = 1.0;
        b1 = -2.0 * cosW0;
        b2 = 1.0;
        a0 = 1.0 + alpha;
        a1 = -2.0 * cosW0;
        a2 = 1.0 - alpha;
        break;
    case BiquadType::Peaking:
        b0 = 1.0 + alpha * a;
        b1 = -2.0 * cosW0;
        b2 = 1.0 - alpha * a;
        a0 = 1.0 + alpha / a;
        a1 = -2.0 * cosW0;
        a2 = 1.0 - alpha / a;
        break;
    case BiquadType::LowShelf: {
        const double twoSqrtAAlpha = 2.0 * std::sqrt(a) * alpha;
        b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha);
        b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0);
        b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha);
        a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha;
        a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0);
        a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha;
        break;
    }
    case BiquadType::HighShelf: {
        const double twoSqrtAAlpha = 2.0 * std::sqrt(a) * alpha;
        b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha);
        b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0);
        b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha);
        a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha;
        a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0);
        a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha;
        break;
    }
    }

    const double invA0 = 1.0 / a0;
    return BiquadCoeffs{
        .b0 = b0 * invA0,
        .b1 = b1 * invA0,
        .b2 = b2 * invA0,
        .a1 = a1 * invA0,
        .a2 = a2 * invA0,
    };
}

BiquadFilter::BiquadFilter(std::size_t channels, const BiquadCoeffs& coeffs) {
    configure(channels, coeffs);
}

void BiquadFilter::configure(std::size_t channels, const BiquadCoeffs& coeffs) {
    channels_ = channels;
    coeffs_ = coeffs;
    state_.assign(channels_ * 2, 0.0);
}

void BiquadFilter::setCoeffs(const BiquadCoeffs& coeffs) noexcept { coeffs_ = coeffs; }

void BiquadFilter::reset() noexcept { std::ranges::fill(state_, 0.0); }

void BiquadFilter::processInterleaved(std::span<float> interleaved) noexcept {
    if (channels_ == 0 || interleaved.empty())
        return;
    const auto n = interleaved.size();
    const double b0 = coeffs_.b0;
    const double b1 = coeffs_.b1;
    const double b2 = coeffs_.b2;
    const double a1 = coeffs_.a1;
    const double a2 = coeffs_.a2;

    for (std::size_t ch = 0; ch < channels_; ++ch) {
        double s1 = state_[ch * 2];
        double s2 = state_[ch * 2 + 1];
        for (std::size_t i = ch; i < n; i += channels_) {
            const double x = static_cast<double>(interleaved[i]);
            // Transposed Direct Form II
            const double y = b0 * x + s1;
            s1 = b1 * x - a1 * y + s2;
            s2 = b2 * x - a2 * y;
            interleaved[i] = static_cast<float>(y);
        }
        state_[ch * 2] = s1;
        state_[ch * 2 + 1] = s2;
    }
}

SoftLimiter::SoftLimiter(double thresholdDb, double ceilingDb) noexcept {
    ceilingDb_ = std::isfinite(ceilingDb) ? std::min(ceilingDb, 0.0) : 0.0;
    ceilingLin_ = dbToLinear(ceilingDb_);
    setThresholdDb(thresholdDb);
}

void SoftLimiter::setThresholdDb(double thresholdDb) noexcept {
    thresholdDb_ = std::isfinite(thresholdDb) ? std::min(thresholdDb, ceilingDb_ - 0.1) : -1.0;
    thresholdLin_ = dbToLinear(thresholdDb_);
    headroom_ = std::max(ceilingLin_ - thresholdLin_, 1.0e-6);
}

void SoftLimiter::setCeilingDb(double ceilingDb) noexcept {
    ceilingDb_ = std::isfinite(ceilingDb) ? std::min(ceilingDb, 0.0) : 0.0;
    ceilingLin_ = dbToLinear(ceilingDb_);
    thresholdDb_ = std::min(thresholdDb_, ceilingDb_ - 0.1);
    thresholdLin_ = dbToLinear(thresholdDb_);
    headroom_ = std::max(ceilingLin_ - thresholdLin_, 1.0e-6);
}

float SoftLimiter::processSample(float x) const noexcept {
    const double ax = std::fabs(static_cast<double>(x));
    if (ax <= thresholdLin_)
        return x;
    const double excess = ax - thresholdLin_;
    const double shaped = thresholdLin_ + headroom_ * std::tanh(excess / headroom_);
    return static_cast<float>(std::copysign(shaped, static_cast<double>(x)));
}

void SoftLimiter::processInPlace(std::span<float> samples) const noexcept {
    for (float& s : samples)
        s = processSample(s);
}

ParametricEq::ParametricEq(double sampleRate, std::size_t channels) noexcept
    : sampleRate_(sampleRate), channels_(channels) {}

kanariv::utils::Expected<ParametricEq> ParametricEq::create(double sampleRate,
                                                            std::size_t channels,
                                                            std::span<const EqBand> bands) {
    if (!std::isfinite(sampleRate) || sampleRate < kMinSampleRate || sampleRate > kMaxSampleRate)
        return std::unexpected(Error{StatusCode::InvalidArg, "invalid sample rate for EQ"});
    if (channels == 0 || channels > kMaxChannels)
        return std::unexpected(Error{StatusCode::InvalidArg, "channel count must be in 1..8"});

    ParametricEq eq(sampleRate, channels);
    if (!bands.empty()) {
        if (auto res = eq.setBands(bands); !res)
            return std::unexpected(res.error());
    }
    return eq;
}

kanariv::utils::Expected<void> ParametricEq::setBands(std::span<const EqBand> bands) {
    std::vector<BiquadFilter> nextFilters;
    nextFilters.reserve(bands.size());
    for (const auto& b : bands) {
        auto coeffs = designBiquad(sampleRate_, b.params);
        if (!coeffs)
            return std::unexpected(coeffs.error());
        nextFilters.emplace_back(channels_, *coeffs);
    }
    bands_.assign(bands.begin(), bands.end());
    filters_ = std::move(nextFilters);
    return {};
}

kanariv::utils::Expected<void> ParametricEq::setBand(std::size_t index, const EqBand& band) {
    if (index >= bands_.size())
        return std::unexpected(Error{StatusCode::InvalidArg, "EQ band index out of range"});
    auto coeffs = designBiquad(sampleRate_, band.params);
    if (!coeffs)
        return std::unexpected(coeffs.error());
    bands_[index] = band;
    filters_[index].setCoeffs(*coeffs);
    return {};
}

void ParametricEq::setPreampDb(double preampDb) noexcept {
    preampDb_ = std::isfinite(preampDb) ? std::clamp(preampDb, -36.0, 24.0) : 0.0;
    preampLin_ = static_cast<float>(dbToLinear(preampDb_));
}

void ParametricEq::processInterleaved(std::span<float> interleaved) noexcept {
    if (!enabled_ || interleaved.empty())
        return;
    if (preampLin_ != 1.0f) {
        for (float& s : interleaved)
            s *= preampLin_;
    }
    for (std::size_t i = 0; i < filters_.size(); ++i) {
        if (bands_[i].enabled)
            filters_[i].processInterleaved(interleaved);
    }
    if (limiterEnabled_)
        limiter_.processInPlace(interleaved);
}

void ParametricEq::reset() noexcept {
    for (auto& f : filters_)
        f.reset();
}

GraphicEq10::GraphicEq10(ParametricEq eq) noexcept : eq_(std::move(eq)) {}

kanariv::utils::Expected<GraphicEq10> GraphicEq10::create(double sampleRate, std::size_t channels) {
    std::array<EqBand, kGraphicEq10BandCount> bands{};
    const double nyquist = sampleRate * 0.5;
    for (std::size_t i = 0; i < kGraphicEq10BandCount; ++i) {
        const double freq = std::min(kGraphicEq10Frequencies[i], nyquist * 0.95);
        const BiquadType type = (i == 0)                              ? BiquadType::LowShelf
                                : (i == kGraphicEq10BandCount - 1)    ? BiquadType::HighShelf
                                                                      : BiquadType::Peaking;
        bands[i] = EqBand{
            .params =
                BiquadParams{
                    .type = type,
                    .frequencyHz = freq,
                    .q = kGraphicEqQ,
                    .gainDb = 0.0,
                },
            .enabled = true,
        };
    }
    auto eq = ParametricEq::create(sampleRate, channels, bands);
    if (!eq)
        return std::unexpected(eq.error());
    return GraphicEq10(std::move(*eq));
}

kanariv::utils::Expected<void> GraphicEq10::setBandGainDb(std::size_t band, double gainDb) {
    if (band >= kGraphicEq10BandCount)
        return std::unexpected(Error{StatusCode::InvalidArg, "graphic EQ band out of range"});
    if (!std::isfinite(gainDb))
        return std::unexpected(Error{StatusCode::InvalidArg, "graphic EQ gainDb must be finite"});

    const double clamped = std::clamp(gainDb, -kMaxBandGainDb, kMaxBandGainDb);
    const double freq = std::min(kGraphicEq10Frequencies[band], eq_.sampleRate() * 0.5 * 0.95);
    const BiquadType type = (band == 0)                            ? BiquadType::LowShelf
                            : (band == kGraphicEq10BandCount - 1)  ? BiquadType::HighShelf
                                                                   : BiquadType::Peaking;
    auto res = eq_.setBand(band, EqBand{
                                     .params =
                                         BiquadParams{
                                             .type = type,
                                             .frequencyHz = freq,
                                             .q = kGraphicEqQ,
                                             .gainDb = clamped,
                                         },
                                     .enabled = true,
                                 });
    if (!res)
        return res;
    gainsDb_[band] = clamped;
    return {};
}

kanariv::utils::Expected<void>
GraphicEq10::setGainsDb(const std::array<double, kGraphicEq10BandCount>& gainsDb) {
    for (std::size_t i = 0; i < kGraphicEq10BandCount; ++i) {
        if (auto res = setBandGainDb(i, gainsDb[i]); !res)
            return res;
    }
    return {};
}

double GraphicEq10::bandGainDb(std::size_t band) const noexcept {
    return (band < kGraphicEq10BandCount) ? gainsDb_[band] : 0.0;
}

} // namespace kanariv::dsp::eq
