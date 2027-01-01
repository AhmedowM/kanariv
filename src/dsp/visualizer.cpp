#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <dsp/cava.hpp>
#include <kanariv/dsp/analyzer.hpp>
#include <kanariv/dsp/fft.hpp>
#include <kanariv/dsp/visualizer.hpp>
#include <numbers>
#include <vector>

namespace kanariv::dsp::visualizer {

namespace {

inline constexpr float kButterworthQ = 0.7071067811865476f;

[[nodiscard]] float expSmoothCoeff(float hopSeconds, float timeMs) noexcept {
    if (timeMs <= 0.0f)
        return 1.0f;
    return std::clamp(1.0f - std::exp(-hopSeconds / (timeMs * 0.001f)), 0.0f, 1.0f);
}

[[nodiscard]] float applyPunchCurve(float rawDelta, float deadzone, float exponent,
                                    float gain) noexcept {
    if (rawDelta <= deadzone)
        return 0.0f;
    const float scaled =
        std::clamp((rawDelta - deadzone) / std::max(1.0f - deadzone, 0.05f), 0.0f, 1.0f);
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

VisualizerTracker::Biquad VisualizerTracker::makeButterworthLowpass(float cutoffHz,
                                                                    float sampleRate) noexcept {
    const float sr = std::max(sampleRate, 8000.0f);
    const float fc = std::clamp(cutoffHz, 5.0f, sr * 0.45f);
    const float w0 = 2.0f * std::numbers::pi_v<float> * fc / sr;
    const float cosW0 = std::cos(w0);
    const float alpha = std::sin(w0) / (2.0f * kButterworthQ);
    const float invA0 = 1.0f / (1.0f + alpha);

    Biquad b{};
    b.b0 = ((1.0f - cosW0) * 0.5f) * invA0;
    b.b1 = (1.0f - cosW0) * invA0;
    b.b2 = b.b0;
    b.a1 = (-2.0f * cosW0) * invA0;
    b.a2 = (1.0f - alpha) * invA0;
    return b;
}

VisualizerTracker::Biquad VisualizerTracker::makeButterworthHighpass(float cutoffHz,
                                                                     float sampleRate) noexcept {
    const float sr = std::max(sampleRate, 8000.0f);
    const float fc = std::clamp(cutoffHz, 5.0f, sr * 0.45f);
    const float w0 = 2.0f * std::numbers::pi_v<float> * fc / sr;
    const float cosW0 = std::cos(w0);
    const float alpha = std::sin(w0) / (2.0f * kButterworthQ);
    const float invA0 = 1.0f / (1.0f + alpha);

    Biquad b{};
    b.b0 = ((1.0f + cosW0) * 0.5f) * invA0;
    b.b1 = -(1.0f + cosW0) * invA0;
    b.b2 = b.b0;
    b.a1 = (-2.0f * cosW0) * invA0;
    b.a2 = (1.0f - alpha) * invA0;
    return b;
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
    dcHighpass_ = makeButterworthHighpass(28.0f, sr);
    bassLowpass_ = makeButterworthLowpass(120.0f, sr);
    midHighpass_ = makeButterworthHighpass(150.0f, sr);
    midLowpass_ = makeButterworthLowpass(500.0f, sr);
    highHighpass_ = makeButterworthHighpass(4000.0f, sr);
}

void VisualizerTracker::reset() noexcept {
    samplesInHop_ = 0;
    dcHighpass_.reset();
    bassLowpass_.reset();
    midHighpass_.reset();
    midLowpass_.reset();
    highHighpass_.reset();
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

void VisualizerTracker::processSample(float raw) noexcept {
    if (!std::isfinite(raw))
        return;
    // Remove sub-28 Hz DC/rumble so slow drift never triggers false bass punch.
    const float x = dcHighpass_.process(raw);

    // 2nd-order Butterworth sub-bass band (28..120 Hz).
    const float bass = bassLowpass_.process(x);

    // 2nd-order Butterworth mid/snare bandpass (150..500 Hz).
    const float mid = midLowpass_.process(midHighpass_.process(x));

    // 2nd-order Butterworth treble highpass (>= 4 kHz).
    const float high = highHighpass_.process(x);

    bassSumSq_ += static_cast<double>(bass * bass);
    midSumSq_ += static_cast<double>(mid * mid);
    highSumSq_ += static_cast<double>(high * high);
    overallSumSq_ += static_cast<double>(x * x);

    if (++samplesInHop_ >= hopSize_) {
        processHop();
    }
}

VisualizerSignals VisualizerTracker::push(std::span<const float> mono) noexcept {
    for (const float raw : mono) {
        processSample(raw);
    }
    return latest_;
}

VisualizerSignals VisualizerTracker::pushInterleavedStereo(std::span<const float> stereo) noexcept {
    const std::size_t usable = stereo.size() & ~std::size_t{1};
    for (std::size_t i = 0; i < usable; i += 2) {
        processSample(0.5f * (stereo[i] + stereo[i + 1]));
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

    // Very slow loudness tracker (~8s rise, ~14s fall) so quiet tracks stay
    // visible AND an entire loud chorus/drop keeps its punch instead of
    // normalizing itself back down to "normal" after 1 second.
    const auto updateSlowBaseline = [&](float& baseline, float value, float floorVal) noexcept {
        const float rise = expSmoothCoeff(hopSeconds, 8000.0f);
        const float fall = expSmoothCoeff(hopSeconds, 14000.0f);
        const float c = (value > baseline) ? rise : fall;
        baseline = std::max(floorVal, baseline + (value - baseline) * c);
    };
    updateSlowBaseline(slowRms_, overallRms, 0.025f);
    updateSlowBaseline(slowBassRms_, bassRms, 0.020f);
    updateSlowBaseline(slowMidRms_, midRms, 0.018f);
    updateSlowBaseline(slowHighRms_, highRms, 0.012f);

    // Compute unclamped headroom ratios BEFORE subtracting the valley baseline
    // so a loud kick on top of a loud bassline/drop never clips away its delta!
    const float bassNormRaw = std::clamp(bassRms / (slowBassRms_ * 2.1f), 0.0f, 3.0f);
    const float midNormRaw = std::clamp(midRms / (slowMidRms_ * 2.2f), 0.0f, 3.0f);
    const float bassNorm = std::min(bassNormRaw, 1.0f);
    const float highNorm = std::clamp(highRms / (slowHighRms_ * 2.25f), 0.0f, 1.0f);
    const float overallNorm = std::clamp(overallRms / (slowRms_ * 1.85f), 0.0f, 1.0f);

    // Asymmetric valley-tracking baseline:
    // - Rises slowly (~950 ms bass / ~700 ms mid) so repeated kicks during a
    //   drop ALL spike sharply above the baseline instead of getting swallowed,
    //   while a flat sustained drone still settles back down to zero.
    // - Drops faster (~160 ms bass / ~140 ms mid) between beats so the next
    //   kick hits from a clean valley.
    const float bassDelta = std::max(0.0f, bassNormRaw - avgBass_);
    const float midDelta = std::max(0.0f, midNormRaw - avgMid_);
    const float bassAvgCoeff =
        expSmoothCoeff(hopSeconds, (bassNormRaw > avgBass_) ? 950.0f : 160.0f);
    const float midAvgCoeff =
        expSmoothCoeff(hopSeconds, (midNormRaw > avgMid_) ? 700.0f : 140.0f);
    avgBass_ += (bassNormRaw - avgBass_) * bassAvgCoeff;
    avgMid_ += (midNormRaw - avgMid_) * midAvgCoeff;

    const PresetParams p = paramsFor(preset_);
    const float targetBassPunch = applyPunchCurve(bassDelta, p.deadzone, p.exponent, p.gain);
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

VisualizerBackend parseVisualizerBackend(std::string_view text) noexcept {
    if (equalsIgnoreCase(text, "smart"))
        return VisualizerBackend::Smart;
    if (equalsIgnoreCase(text, "fft"))
        return VisualizerBackend::Fft;
    return VisualizerBackend::Cava;
}

struct SpectrumVisualizer::Impl {
    VisualizerBackend backend{VisualizerBackend::Cava};
    std::uint16_t bands{32};
    std::uint32_t sampleRate{48000};
    bool stereo{true};

    std::unique_ptr<kanariv::dsp::cava::CavaAnalyzer> cava;
    std::unique_ptr<kanariv::dsp::analyzer::SpectrumAnalyzer> smart;
    std::unique_ptr<kanariv::dsp::fft::FftPlan> fftPlan;
    std::array<float, 2048> fftRing{};
    std::size_t fftWrite{0};
    bool fftPrimed{false};
    std::vector<float> monoScratch;
    std::vector<std::uint8_t> lastBands;

    void rebuildBackend() {
        cava.reset();
        smart.reset();
        fftRing.fill(0.0f);
        fftWrite = 0;
        fftPrimed = false;
        lastBands.clear();

        const std::uint16_t clampedBands =
            static_cast<std::uint16_t>(std::clamp<std::uint16_t>(bands == 0 ? 32 : bands, 1, 128));
        const std::uint32_t clampedRate =
            std::clamp<std::uint32_t>(sampleRate == 0 ? 48000 : sampleRate, 8000, 384000);
        bands = clampedBands;
        sampleRate = clampedRate;

        switch (backend) {
        case VisualizerBackend::Cava:
            cava = std::make_unique<kanariv::dsp::cava::CavaAnalyzer>(bands, sampleRate,
                                                                      stereo && bands >= 2);
            break;
        case VisualizerBackend::Smart:
            smart = std::make_unique<kanariv::dsp::analyzer::SpectrumAnalyzer>(bands, sampleRate);
            break;
        case VisualizerBackend::Fft:
            if (!fftPlan) {
                auto created = kanariv::dsp::fft::FftPlan::createR2C(fftRing.size());
                if (created)
                    fftPlan = std::move(*created);
            }
            break;
        }
    }

    std::vector<std::uint8_t> runFft(std::span<const float> mono) {
        for (const float s : mono) {
            fftRing[fftWrite] = s;
            fftWrite = (fftWrite + 1) % fftRing.size();
            fftPrimed = true;
        }
        std::array<float, 2048> ordered{};
        if (fftPrimed) {
            const std::size_t tail = fftRing.size() - fftWrite;
            std::copy_n(fftRing.begin() + static_cast<std::ptrdiff_t>(fftWrite), tail,
                        ordered.begin());
            std::copy_n(fftRing.begin(), fftWrite,
                        ordered.begin() + static_cast<std::ptrdiff_t>(tail));
        }
        if (!fftPlan) {
            auto created = kanariv::dsp::fft::FftPlan::createR2C(ordered.size());
            if (!created)
                return std::vector<std::uint8_t>(bands, 0);
            fftPlan = std::move(*created);
        }
        auto res = kanariv::dsp::fft::computeSpectrumBands(ordered, sampleRate, bands, *fftPlan);
        if (!res)
            return std::vector<std::uint8_t>(bands, 0);
        lastBands = std::move(*res);
        return lastBands;
    }

    void downmixStereo(std::span<const float> interleavedStereo) {
        const std::size_t frames = interleavedStereo.size() / 2;
        monoScratch.resize(frames);
        for (std::size_t i = 0; i < frames; ++i) {
            monoScratch[i] = 0.5f * (interleavedStereo[i * 2] + interleavedStereo[i * 2 + 1]);
        }
    }
};

SpectrumVisualizer::SpectrumVisualizer(VisualizerBackend backend,
                                       std::uint16_t bands,
                                       std::uint32_t sampleRate,
                                       bool stereo)
    : impl_(std::make_unique<Impl>()) {
    impl_->backend = backend;
    impl_->bands = bands;
    impl_->sampleRate = sampleRate;
    impl_->stereo = stereo;
    impl_->rebuildBackend();
}

SpectrumVisualizer::~SpectrumVisualizer() = default;
SpectrumVisualizer::SpectrumVisualizer(SpectrumVisualizer&&) noexcept = default;
SpectrumVisualizer& SpectrumVisualizer::operator=(SpectrumVisualizer&&) noexcept = default;

void SpectrumVisualizer::configure(VisualizerBackend backend,
                                   std::uint16_t bands,
                                   std::uint32_t sampleRate,
                                   bool stereo) {
    const std::uint16_t clampedBands =
        static_cast<std::uint16_t>(std::clamp<std::uint16_t>(bands == 0 ? 32 : bands, 1, 128));
    const std::uint32_t clampedRate =
        std::clamp<std::uint32_t>(sampleRate == 0 ? 48000 : sampleRate, 8000, 384000);
    const bool effStereo =
        (backend == VisualizerBackend::Cava) ? (stereo && clampedBands >= 2) : stereo;
    if (impl_->backend == backend && impl_->bands == clampedBands &&
        impl_->sampleRate == clampedRate && impl_->stereo == effStereo) {
        return;
    }
    impl_->backend = backend;
    impl_->bands = clampedBands;
    impl_->sampleRate = clampedRate;
    impl_->stereo = effStereo;
    impl_->rebuildBackend();
}

VisualizerBackend SpectrumVisualizer::backend() const noexcept {
    return impl_->backend;
}

std::uint16_t SpectrumVisualizer::bands() const noexcept {
    return impl_->bands;
}

std::uint32_t SpectrumVisualizer::sampleRate() const noexcept {
    return impl_->sampleRate;
}

bool SpectrumVisualizer::isStereo() const noexcept {
    return impl_->stereo;
}

std::vector<std::uint8_t> SpectrumVisualizer::execute(std::span<const float> mono) {
    switch (impl_->backend) {
    case VisualizerBackend::Cava:
        if (!impl_->cava)
            impl_->rebuildBackend();
        if (!mono.empty() || impl_->lastBands.empty())
            impl_->lastBands = impl_->cava->execute(mono);
        return impl_->lastBands;
    case VisualizerBackend::Smart:
        if (!impl_->smart)
            impl_->rebuildBackend();
        if (!mono.empty() || impl_->lastBands.empty())
            impl_->lastBands = impl_->smart->execute(mono);
        return impl_->lastBands;
    case VisualizerBackend::Fft:
        return impl_->runFft(mono);
    }
    return std::vector<std::uint8_t>(impl_->bands, 0);
}

std::vector<std::uint8_t>
SpectrumVisualizer::executeStereo(std::span<const float> interleavedStereo) {
    switch (impl_->backend) {
    case VisualizerBackend::Cava:
        if (!impl_->cava)
            impl_->rebuildBackend();
        if (!interleavedStereo.empty() || impl_->lastBands.empty())
            impl_->lastBands = impl_->cava->executeStereo(interleavedStereo);
        return impl_->lastBands;
    case VisualizerBackend::Smart:
        impl_->downmixStereo(interleavedStereo);
        return execute(impl_->monoScratch);
    case VisualizerBackend::Fft:
        impl_->downmixStereo(interleavedStereo);
        return execute(impl_->monoScratch);
    }
    return std::vector<std::uint8_t>(impl_->bands, 0);
}

const std::vector<std::uint8_t>& SpectrumVisualizer::lastBands() const noexcept {
    return impl_->lastBands;
}

void SpectrumVisualizer::reset() {
    impl_->rebuildBackend();
}

} // namespace kanariv::dsp::visualizer
