#include <algorithm>
#include <cmath>
#include <kanariv/dsp/crossfeed.hpp>
#include <kanariv/utils/error.hpp>
#include <numbers>

namespace kanariv::dsp::crossfeed {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

inline constexpr double kMinSampleRate = 8000.0;
inline constexpr double kMaxSampleRate = 384000.0;
inline constexpr double kMinCutoffHz = 300.0;
inline constexpr double kMaxCutoffHz = 2000.0;
inline constexpr double kMinFeedDb = 1.0;
inline constexpr double kMaxFeedDb = 15.0;

} // namespace

CrossfeedConfig presetConfig(CrossfeedPreset preset) noexcept {
    switch (preset) {
    case CrossfeedPreset::Off:
        return CrossfeedConfig{.cutoffHz = 700.0, .feedDb = 4.5, .enabled = false};
    case CrossfeedPreset::Default:
        return CrossfeedConfig{.cutoffHz = 700.0, .feedDb = 4.5, .enabled = true};
    case CrossfeedPreset::Cmoy:
        return CrossfeedConfig{.cutoffHz = 700.0, .feedDb = 6.0, .enabled = true};
    case CrossfeedPreset::Jmeier:
        return CrossfeedConfig{.cutoffHz = 650.0, .feedDb = 9.5, .enabled = true};
    }
    return CrossfeedConfig{};
}

Crossfeed::Crossfeed(double sampleRate, const CrossfeedConfig& config) noexcept
    : sampleRate_(sampleRate), config_(config) {
    updateCoeffs();
}

kanariv::utils::Expected<Crossfeed> Crossfeed::create(double sampleRate, CrossfeedPreset preset) {
    if (!std::isfinite(sampleRate) || sampleRate < kMinSampleRate || sampleRate > kMaxSampleRate)
        return std::unexpected(Error{StatusCode::InvalidArg, "invalid sample rate for crossfeed"});
    return Crossfeed(sampleRate, presetConfig(preset));
}

void Crossfeed::setPreset(CrossfeedPreset preset) noexcept {
    config_ = presetConfig(preset);
    updateCoeffs();
}

void Crossfeed::setConfig(const CrossfeedConfig& config) noexcept {
    config_.cutoffHz =
        std::isfinite(config.cutoffHz) ? std::clamp(config.cutoffHz, kMinCutoffHz, kMaxCutoffHz) : 700.0;
    config_.feedDb =
        std::isfinite(config.feedDb) ? std::clamp(config.feedDb, kMinFeedDb, kMaxFeedDb) : 4.5;
    config_.enabled = config.enabled;
    updateCoeffs();
}

void Crossfeed::updateCoeffs() noexcept {
    // Classic bs2b (Bauer stereophonic-to-binaural) filter design.
    const double g = std::pow(10.0, -config_.feedDb / 20.0);
    const double fcLo = config_.cutoffHz;
    const double fcHi = fcLo * (1.0 + g);

    // One-pole low-pass for crossfed opposite-ear signal.
    const double xLo = std::exp(-2.0 * std::numbers::pi * fcLo / sampleRate_);
    b1Lo_ = xLo;
    a0Lo_ = 1.0 - xLo;

    // One-pole high-shelf boost/balance on direct signal matching bs2b transfer function.
    const double xHi = std::exp(-2.0 * std::numbers::pi * fcHi / sampleRate_);
    const double k = g;
    a0Hi_ = 1.0 - (1.0 - k) * xHi;
    a1Hi_ = -(1.0 - k) * xHi;
    b1Hi_ = xHi;
    // Makeup gain keeps overall loudness neutral (<= 1.0 to avoid boosting peaks).
    gain_ = 1.0 / (1.0 + g * 0.5);
    (void)a1Hi_;
}

void Crossfeed::reset() noexcept {
    lastLoL_ = 0.0;
    lastLoR_ = 0.0;
    lastHiL_ = 0.0;
    lastHiR_ = 0.0;
    lastInL_ = 0.0;
    lastInR_ = 0.0;
}

void Crossfeed::processInterleaved(std::span<float> interleaved, std::size_t channels) noexcept {
    if (!config_.enabled || channels != 2 || interleaved.size() < 2)
        return;

    const std::size_t frames = interleaved.size() / 2;
    const double crossGain = std::pow(10.0, -config_.feedDb / 20.0);
    for (std::size_t f = 0; f < frames; ++f) {
        const std::size_t base = f * 2;
        const double inL = static_cast<double>(interleaved[base]);
        const double inR = static_cast<double>(interleaved[base + 1]);

        // Low-pass filtered opposite-channel bleed.
        lastLoL_ = a0Lo_ * inL + b1Lo_ * lastLoL_;
        lastLoR_ = a0Lo_ * inR + b1Lo_ * lastLoR_;

        // Direct signal with gentle high-pass compensation for low-end crossfeed addition.
        lastHiL_ = a0Hi_ * inL + (b1Hi_ - a0Hi_) * lastInL_ + b1Hi_ * lastHiL_;
        lastHiR_ = a0Hi_ * inR + (b1Hi_ - a0Hi_) * lastInR_ + b1Hi_ * lastHiR_;
        lastInL_ = inL;
        lastInR_ = inR;

        // Safe bounded blend (never explodes on DC or high sample rates).
        const double outL = (inL + crossGain * lastLoR_) * gain_;
        const double outR = (inR + crossGain * lastLoL_) * gain_;

        interleaved[base] = static_cast<float>(outL);
        interleaved[base + 1] = static_cast<float>(outR);
    }
}

} // namespace kanariv::dsp::crossfeed
