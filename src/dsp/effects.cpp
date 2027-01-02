#include <algorithm>
#include <cmath>
#include <kanariv/dsp/effects.hpp>

namespace kanariv::dsp::effects {

namespace {
inline constexpr double kTwoPi = 6.28318530717958647692;
inline constexpr double kHalfPi = 1.57079632679489661923;
} // namespace

// ---------------------------------------------------------------------------
// BassBoost
// ---------------------------------------------------------------------------

void BassBoost::configure(double sampleRate, std::size_t channels) noexcept {
    sampleRate_ = std::clamp(sampleRate, 8000.0, 384000.0);
    channels_ = std::clamp<std::size_t>(channels, 1, 8);
    setParams(enabled_, boostDb_);
}

void BassBoost::setParams(bool enabled, float boostDb) noexcept {
    enabled_ = enabled;
    boostDb_ = std::clamp(boostDb, 0.0f, 12.0f);
    kanariv::dsp::eq::BiquadParams p{};
    p.type = kanariv::dsp::eq::BiquadType::LowShelf;
    p.frequencyHz = 95.0;
    p.q = 0.7071067811865476;
    p.gainDb = static_cast<double>(boostDb_);
    if (auto c = kanariv::dsp::eq::designBiquad(sampleRate_, p)) {
        if (shelf_.channels() != channels_)
            shelf_.configure(channels_, *c);
        else
            shelf_.setCoeffs(*c);
    }
}

void BassBoost::reset() noexcept {
    shelf_.reset();
}

void BassBoost::processInterleaved(std::span<float> interleaved) noexcept {
    if (!enabled_ || boostDb_ <= 0.05f || interleaved.empty())
        return;
    shelf_.processInterleaved(interleaved);
    // Subtle soft saturation warmth proportional to boostDb.
    const float drive = 1.0f + (boostDb_ / 24.0f);
    const float invNorm = 1.0f / std::tanh(drive);
    for (float& s : interleaved) {
        if (std::fabs(s) > 0.7f)
            s = std::tanh(s * drive) * invNorm;
    }
}

// ---------------------------------------------------------------------------
// Reverb (Schroeder / Freeverb)
// ---------------------------------------------------------------------------

float Reverb::Comb::process(float in, float feedback, float damp1, float damp2) noexcept {
    if (buf.empty())
        return 0.0f;
    const float out = buf[idx];
    filterStore = (out * damp2) + (filterStore * damp1);
    buf[idx] = in + (filterStore * feedback);
    if (++idx >= buf.size())
        idx = 0;
    return out;
}

float Reverb::Allpass::process(float in) noexcept {
    if (buf.empty())
        return in;
    const float bufOut = buf[idx];
    const float out = -in + bufOut;
    buf[idx] = in + (bufOut * 0.5f);
    if (++idx >= buf.size())
        idx = 0;
    return out;
}

void Reverb::configure(double sampleRate, std::size_t channels) {
    sampleRate_ = std::clamp(sampleRate, 8000.0, 384000.0);
    channels_ = std::clamp<std::size_t>(channels, 1, 8);
    const double scale = sampleRate_ / 44100.0;
    constexpr std::array<int, 4> kCombTuning{1116, 1188, 1277, 1356};
    constexpr std::array<int, 2> kAllpassTuning{556, 441};
    constexpr int kStereoSpread = 23;
    for (std::size_t i = 0; i < 4; ++i) {
        const auto lenL = static_cast<std::size_t>(std::max(16.0, std::round(kCombTuning[i] * scale)));
        const auto lenR = static_cast<std::size_t>(
            std::max(16.0, std::round((kCombTuning[i] + kStereoSpread) * scale)));
        combsL_[i].buf.assign(lenL, 0.0f);
        combsL_[i].idx = 0;
        combsL_[i].filterStore = 0.0f;
        combsR_[i].buf.assign(lenR, 0.0f);
        combsR_[i].idx = 0;
        combsR_[i].filterStore = 0.0f;
    }
    for (std::size_t i = 0; i < 2; ++i) {
        const auto lenL =
            static_cast<std::size_t>(std::max(8.0, std::round(kAllpassTuning[i] * scale)));
        const auto lenR = static_cast<std::size_t>(
            std::max(8.0, std::round((kAllpassTuning[i] + kStereoSpread) * scale)));
        allpassL_[i].buf.assign(lenL, 0.0f);
        allpassL_[i].idx = 0;
        allpassR_[i].buf.assign(lenR, 0.0f);
        allpassR_[i].idx = 0;
    }
}

void Reverb::setParams(bool enabled, float roomSize, float damping, float wetMix) noexcept {
    enabled_ = enabled;
    roomSize_ = std::clamp(roomSize, 0.0f, 1.0f);
    damping_ = std::clamp(damping, 0.0f, 1.0f);
    wetMix_ = std::clamp(wetMix, 0.0f, 1.0f);
}

void Reverb::reset() noexcept {
    for (auto& c : combsL_) {
        std::fill(c.buf.begin(), c.buf.end(), 0.0f);
        c.idx = 0;
        c.filterStore = 0.0f;
    }
    for (auto& c : combsR_) {
        std::fill(c.buf.begin(), c.buf.end(), 0.0f);
        c.idx = 0;
        c.filterStore = 0.0f;
    }
    for (auto& a : allpassL_) {
        std::fill(a.buf.begin(), a.buf.end(), 0.0f);
        a.idx = 0;
    }
    for (auto& a : allpassR_) {
        std::fill(a.buf.begin(), a.buf.end(), 0.0f);
        a.idx = 0;
    }
}

void Reverb::processInterleaved(std::span<float> interleaved) noexcept {
    if (!enabled_ || wetMix_ <= 0.001f || channels_ < 2 || combsL_[0].buf.empty())
        return;
    const float feedback = 0.28f + roomSize_ * 0.68f;
    const float damp1 = damping_ * 0.45f;
    const float damp2 = 1.0f - damp1;
    const float dry = 1.0f - wetMix_ * 0.5f;
    const float wet = wetMix_ * 0.35f;
    const std::size_t frames = interleaved.size() / channels_;
    for (std::size_t f = 0; f < frames; ++f) {
        const std::size_t base = f * channels_;
        const float inL = interleaved[base];
        const float inR = interleaved[base + 1];
        const float monoIn = (inL + inR) * 0.015f;
        float outL = 0.0f;
        float outR = 0.0f;
        for (std::size_t i = 0; i < 4; ++i) {
            outL += combsL_[i].process(monoIn, feedback, damp1, damp2);
            outR += combsR_[i].process(monoIn, feedback, damp1, damp2);
        }
        for (std::size_t i = 0; i < 2; ++i) {
            outL = allpassL_[i].process(outL);
            outR = allpassR_[i].process(outR);
        }
        interleaved[base] = inL * dry + outL * wet;
        interleaved[base + 1] = inR * dry + outR * wet;
    }
}

// ---------------------------------------------------------------------------
// StereoWidener & Vocal Removal
// ---------------------------------------------------------------------------

void StereoWidener::setParams(float width, bool vocalRemoval) noexcept {
    width_ = std::clamp(width, 0.0f, 2.0f);
    vocalRemoval_ = vocalRemoval;
}

void StereoWidener::processInterleaved(std::span<float> interleaved,
                                       std::size_t channels) noexcept {
    if (channels < 2)
        return;
    if (!vocalRemoval_ && std::fabs(width_ - 1.0f) < 1e-3f)
        return;
    const std::size_t frames = interleaved.size() / channels;
    const float midGain = vocalRemoval_ ? 0.12f : 1.0f;
    const float sideGain = vocalRemoval_ ? 1.25f : width_;
    for (std::size_t f = 0; f < frames; ++f) {
        const std::size_t base = f * channels;
        const float l = interleaved[base];
        const float r = interleaved[base + 1];
        const float mid = (l + r) * 0.5f * midGain;
        const float side = (l - r) * 0.5f * sideGain;
        interleaved[base] = mid + side;
        interleaved[base + 1] = mid - side;
    }
}

// ---------------------------------------------------------------------------
// AutoPanner (8D Circular Azimuth)
// ---------------------------------------------------------------------------

void AutoPanner::configure(double sampleRate) noexcept {
    sampleRate_ = std::clamp(sampleRate, 8000.0, 384000.0);
}

void AutoPanner::setParams(bool enabled, float rateHz, float depth) noexcept {
    enabled_ = enabled;
    rateHz_ = std::clamp(rateHz, 0.05f, 4.0f);
    depth_ = std::clamp(depth, 0.0f, 1.0f);
}

void AutoPanner::processInterleaved(std::span<float> interleaved, std::size_t channels) noexcept {
    if (!enabled_ || depth_ <= 0.001f || channels < 2)
        return;
    const double phaseStep = kTwoPi * static_cast<double>(rateHz_) / sampleRate_;
    const std::size_t frames = interleaved.size() / channels;
    for (std::size_t f = 0; f < frames; ++f) {
        const double lfo = std::sin(phase_); // [-1, +1]
        const double pan = 0.5 + 0.5 * lfo * static_cast<double>(depth_); // [0, 1]
        const float gainL = static_cast<float>(std::cos(pan * kHalfPi) * 1.41421356);
        const float gainR = static_cast<float>(std::sin(pan * kHalfPi) * 1.41421356);
        const std::size_t base = f * channels;
        interleaved[base] *= gainL;
        interleaved[base + 1] *= gainR;
        phase_ += phaseStep;
        if (phase_ >= kTwoPi)
            phase_ -= kTwoPi;
    }
}

} // namespace kanariv::dsp::effects
