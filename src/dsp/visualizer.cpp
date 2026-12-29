#include <algorithm>
#include <cctype>
#include <cmath>
#include <kanariv/dsp/visualizer.hpp>
#include <numbers>

namespace kanariv::dsp::visualizer {

namespace {

[[nodiscard]] float onePoleCoeff(float cutoffHz, float sampleRate) noexcept {
    const float wc = 2.0f * std::numbers::pi_v<float> * cutoffHz / std::max(sampleRate, 8000.0f);
    return std::clamp(1.0f - std::exp(-wc), 0.0001f, 0.9999f);
}

[[nodiscard]] float expSmoothCoeff(float hopSeconds, float timeMs) noexcept {
    if (timeMs <= 0.0f)
        return 1.0f;
    return std::clamp(1.0f - std::exp(-hopSeconds / (timeMs * 0.001f)), 0.0f, 1.0f);
}

[[nodiscard]] float applyPunchCurve(float rawDelta, float deadzone, float exponent,
                                    float gain) noexcept {
    if (rawDelta <= deadzone)
        return 0.0f;
    const float scaled = std::clamp((rawDelta - deadzone) / std::max(1.0f - deadzone, 0.05f),
                                    0.0f, 1.0f);
    return std::clamp(std::pow(scaled, exponent) * gain, 0.0f, 1.0f);
}

[[nodiscard]] float followEnvelope(float current, float target, float attackCoeff,
                                   float decayCoeff) noexcept {
    if (target >= current)
        return current + (target - current) * attackCoeff;
    return current + (target - current) * decayCoeff;
}

[[nodiscard]] bool equalsIgnoreCase(std::string_view a, std::string_view b) noexcept {
    if (a.size() != b.size())
        return false;
    for (std::size_t i = 0; i < a.size(); ++i) {
        if (std::tolower(static_cast<unsigned char>(a[i])) !=
            std::tolower(static_cast<unsigned char>(b[i])))
            return false;
    }
    return true;
}

} // namespace

ReactivityPreset parseReactivityPreset(std::string_view text) noexcept {
    if (equalsIgnoreCase(text, "calm"))
        return ReactivityPreset::Calm;
    if (equalsIgnoreCase(text, "punchy"))
        return ReactivityPreset::Punchy;
    return ReactivityPreset::Balanced;
}

VisualizerTracker::PresetParams VisualizerTracker::paramsFor(ReactivityPreset preset) noexcept {
    switch (preset) {
    case ReactivityPreset::Calm:
        return PresetParams{
            .deadzone = 0.08f,
            .exponent = 1.25f,
            .gain = 1.15f,
            .attackMs = 18.0f,
            .decayMs = 280.0f,
        };
    case ReactivityPreset::Balanced:
        return PresetParams{
            .deadzone = 0.14f,
            .exponent = 1.75f,
            .gain = 1.65f,
            .attackMs = 8.0f,
            .decayMs = 190.0f,
        };
    case ReactivityPreset::Punchy:
        return PresetParams{
            .deadzone = 0.20f,
            .exponent = 2.25f,
            .gain = 2.40f,
            .attackMs = 4.0f,
            .decayMs = 140.0f,
        };
    }
    return paramsFor(ReactivityPreset::Balanced);
}

VisualizerTracker::VisualizerTracker(std::uint32_t sampleRate, ReactivityPreset preset) noexcept
    : sampleRate_(std::clamp<std::uint32_t>(sampleRate == 0 ? 48000 : sampleRate, 8000, 384000)),
      preset_(preset) {
    recomputeCoeffs();
    reset();
}

void VisualizerTracker::setSampleRate(std::uint32_t sampleRate) noexcept {
    const std::uint32_t clamped =
        std::clamp<std::uint32_t>(sampleRate == 0 ? 48000 : sampleRate, 8000, 384000);
    if (clamped == sampleRate_)
        return;
    sampleRate_ = clamped;
    recomputeCoeffs();
    reset();
}

void VisualizerTracker::setPreset(ReactivityPreset preset) noexcept {
    preset_ = preset;
}

void VisualizerTracker::recomputeCoeffs() noexcept {
    const float sr = static_cast<float>(sampleRate_);
    // ~5.3 ms hop @ 48 kHz for crisp transient detection across 60 FPS polling.
    hopSize_ = std::max<std::size_t>(sampleRate_ / 180, 64);
    lpDcCoeff_ = onePoleCoeff(25.0f, sr);
    lpBassCoeff_ = onePoleCoeff(120.0f, sr);
    lpMidLoCoeff_ = onePoleCoeff(150.0f, sr);
    lpMidHiCoeff_ = onePoleCoeff(500.0f, sr);
    lpHighCoeff_ = onePoleCoeff(4000.0f, sr);
}

void VisualizerTracker::reset() noexcept {
    samplesInHop_ = 0;
    dcState_ = 0.0f;
    bassState1_ = 0.0f;
    bassState2_ = 0.0f;
    midLoState_ = 0.0f;
    midHiState_ = 0.0f;
    highState_ = 0.0f;
    bassSumSq_ = 0.0;
    midSumSq_ = 0.0;
    highSumSq_ = 0.0;
    overallSumSq_ = 0.0;
    slowRms_ = 0.08f;
    slowBassRms_ = 0.06f;
    slowMidRms_ = 0.05f;
    slowHighRms_ = 0.04f;
    avgBass_ = 0.0f;
    avgMid_ = 0.0f;
    envBassEnergy_ = 0.0f;
    envBassPunch_ = 0.0f;
    envMidPunch_ = 0.0f;
    envHighEnergy_ = 0.0f;
    envOverall_ = 0.0f;
    latest_ = {};
}

VisualizerSignals VisualizerTracker::push(std::span<const float> mono) noexcept {
    for (const float raw : mono) {
        if (!std::isfinite(raw))
            continue;
        // Remove sub-25 Hz DC offset so slow drift never triggers false bass punch.
        dcState_ += lpDcCoeff_ * (raw - dcState_);
        const float x = raw - dcState_;

        // Cascaded 2-pole sub-bass lowpass (<= 120 Hz).
        bassState1_ += lpBassCoeff_ * (x - bassState1_);
        bassState2_ += lpBassCoeff_ * (bassState1_ - bassState2_);
        const float bass = bassState2_;

        // Mid/snare bandpass (150..500 Hz) via difference of 1st-order lowpasses.
        midLoState_ += lpMidLoCoeff_ * (x - midLoState_);
        midHiState_ += lpMidHiCoeff_ * (x - midHiState_);
        const float mid = midHiState_ - midLoState_;

        // Treble highpass (>= 4 kHz).
        highState_ += lpHighCoeff_ * (x - highState_);
        const float high = x - highState_;

        bassSumSq_ += static_cast<double>(bass * bass);
        midSumSq_ += static_cast<double>(mid * mid);
        highSumSq_ += static_cast<double>(high * high);
        overallSumSq_ += static_cast<double>(x * x);

        if (++samplesInHop_ >= hopSize_) {
            processHop();
        }
    }
    return latest_;
}

void VisualizerTracker::processHop() noexcept {
    const float invN = 1.0f / static_cast<float>(hopSize_);
    const float hopSeconds = static_cast<float>(hopSize_) / static_cast<float>(sampleRate_);

    const float bassRms = std::sqrt(static_cast<float>(bassSumSq_) * invN);
    const float midRms = std::sqrt(static_cast<float>(midSumSq_) * invN);
    const float highRms = std::sqrt(static_cast<float>(highSumSq_) * invN);
    const float overallRms = std::sqrt(static_cast<float>(overallSumSq_) * invN);

    bassSumSq_ = 0.0;
    midSumSq_ = 0.0;
    highSumSq_ = 0.0;
    overallSumSq_ = 0.0;
    samplesInHop_ = 0;

    // Very slow loudness tracker (~6-10s decay, faster upward catch-up ~0.8s) so
    // quiet acoustic songs remain visible while drops stay dramatic relative to verses.
    const auto updateSlowBaseline = [&](float& baseline, float value, float floorVal) noexcept {
        const float rise = expSmoothCoeff(hopSeconds, 800.0f);
        const float fall = expSmoothCoeff(hopSeconds, 9000.0f);
        const float c = (value > baseline) ? rise : fall;
        baseline = std::max(floorVal, baseline + (value - baseline) * c);
    };
    updateSlowBaseline(slowRms_, overallRms, 0.025f);
    updateSlowBaseline(slowBassRms_, bassRms, 0.020f);
    updateSlowBaseline(slowMidRms_, midRms, 0.018f);
    updateSlowBaseline(slowHighRms_, highRms, 0.012f);

    // Normalized energies relative to slow per-band baselines.
    const float bassNorm = std::clamp(bassRms / (slowBassRms_ * 2.1f), 0.0f, 1.0f);
    const float midNorm = std::clamp(midRms / (slowMidRms_ * 2.2f), 0.0f, 1.0f);
    const float highNorm = std::clamp(highRms / (slowHighRms_ * 2.4f), 0.0f, 1.0f);
    const float overallNorm = std::clamp(overallRms / (slowRms_ * 1.9f), 0.0f, 1.0f);

    // Short rolling averages: sustained bass/organ drones rise into avgBass_ and
    // settle back down, while kicks/snares spike sharply above the rolling average.
    const float bassAvgCoeff = expSmoothCoeff(hopSeconds, 320.0f);
    const float midAvgCoeff = expSmoothCoeff(hopSeconds, 240.0f);
    const float bassDelta = std::max(0.0f, bassNorm - avgBass_);
    const float midDelta = std::max(0.0f, midNorm - avgMid_);
    avgBass_ += (bassNorm - avgBass_) * bassAvgCoeff;
    avgMid_ += (midNorm - avgMid_) * midAvgCoeff;

    const PresetParams p = paramsFor(preset_);
    const float targetBassPunch =
        applyPunchCurve(bassDelta, p.deadzone, p.exponent, p.gain);
    const float targetMidPunch =
        applyPunchCurve(midDelta, p.deadzone * 0.90f, p.exponent, p.gain * 0.95f);

    const float punchAttack = expSmoothCoeff(hopSeconds, p.attackMs);
    const float punchDecay = expSmoothCoeff(hopSeconds, p.decayMs);
    const float energyAttack = expSmoothCoeff(hopSeconds, 20.0f);
    const float energyDecay = expSmoothCoeff(hopSeconds, 220.0f);
    const float overallAttack = expSmoothCoeff(hopSeconds, 60.0f);
    const float overallDecay = expSmoothCoeff(hopSeconds, 420.0f);

    envBassPunch_ = followEnvelope(envBassPunch_, targetBassPunch, punchAttack, punchDecay);
    envMidPunch_ = followEnvelope(envMidPunch_, targetMidPunch, punchAttack, punchDecay);
    envBassEnergy_ = followEnvelope(envBassEnergy_, bassNorm, energyAttack, energyDecay);
    envHighEnergy_ = followEnvelope(envHighEnergy_, highNorm, energyAttack, energyDecay);
    envOverall_ = followEnvelope(envOverall_, overallNorm, overallAttack, overallDecay);

    latest_ = VisualizerSignals{
        .bassEnergy = envBassEnergy_,
        .bassPunch = envBassPunch_,
        .midPunch = envMidPunch_,
        .highEnergy = envHighEnergy_,
        .overallEnergy = envOverall_,
    };
}

} // namespace kanariv::dsp::visualizer
