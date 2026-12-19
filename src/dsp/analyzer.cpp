#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <complex>
#include <cstddef>
#include <cstdint>
#include <kanariv/dsp/analyzer.hpp>
#include <kanariv/dsp/fft.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <numeric>
#include <ranges>
#include <span>
#include <utility>
#include <vector>

namespace kanariv::dsp::analyzer {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

inline constexpr float kEps = 1.0e-12f;
inline constexpr float kLogMinFloor = 1.0e-10f;
inline constexpr float kRolloffRatio = 0.85f;
inline constexpr float kOnsetAbsFloor = 0.015f;
inline constexpr std::size_t kMaxMedianWindow = 21;
inline constexpr std::size_t kOnsetHistoryLen = 32;
inline constexpr float kTempoPriorCenterBpm = 120.0f;
inline constexpr float kTempoPriorOctaves = 0.75f;

// Canonical musical band edges (Hz): 6 bands across [20 Hz, 16 kHz].
inline constexpr std::array<std::pair<float, float>, kBandCount> kMusicalBandEdges{{
    {20.0f, 80.0f},     // SubBass
    {80.0f, 250.0f},    // Bass
    {250.0f, 800.0f},   // LowMid
    {800.0f, 3000.0f},  // Mid
    {3000.0f, 6000.0f}, // Presence
    {6000.0f, 16000.0f} // Air
}};

struct LogBandMap {
    std::size_t startBin{0};
    std::size_t endBin{0};
    float centerHz{0.0f};
    std::size_t musicalIndex{0};
};

struct OnsetDetectorState {
    std::array<float, kOnsetHistoryLen> history{};
    std::size_t writePos{0};
    std::size_t count{0};
    float framesSinceTrigger{1000.0f};

    void reset() noexcept {
        history.fill(0.0f);
        writePos = 0;
        count = 0;
        framesSinceTrigger = 1000.0f;
    }

    [[nodiscard]] OnsetEvent update(float rawStrength, float sensitivity,
                                    float cooldownFrames) noexcept {
        framesSinceTrigger += 1.0f;

        // Compute adaptive threshold from rolling mean + floor (Dixon 2006 style).
        float mean = 0.0f;
        if (count > 0) {
            for (std::size_t i = 0; i < count; ++i)
                mean += history[i];
            mean /= static_cast<float>(count);
        }
        const float threshold = mean * sensitivity + kOnsetAbsFloor;
        const bool canTrigger = framesSinceTrigger >= cooldownFrames;
        const bool triggered = canTrigger && rawStrength > threshold;

        if (triggered)
            framesSinceTrigger = 0.0f;

        history[writePos] = rawStrength;
        writePos = (writePos + 1) % kOnsetHistoryLen;
        if (count < kOnsetHistoryLen)
            ++count;

        return OnsetEvent{
            .strength = rawStrength,
            .triggered = triggered,
        };
    }
};

[[nodiscard]] float medianInPlace(std::span<float> values) noexcept {
    const auto n = values.size();
    if (n == 0)
        return 0.0f;
    const auto mid = n / 2;
    std::ranges::nth_element(values, values.begin() + static_cast<std::ptrdiff_t>(mid));
    return values[mid];
}

[[nodiscard]] std::size_t musicalIndexForFreq(float hz) noexcept {
    for (std::size_t i = 0; i < kBandCount; ++i) {
        if (hz < kMusicalBandEdges[i].second)
            return i;
    }
    return kBandCount - 1;
}

[[nodiscard]] float expCoeff(float hopSeconds, float timeMs) noexcept {
    if (timeMs <= 0.0f)
        return 0.0f;
    return std::exp(-hopSeconds / (timeMs * 0.001f));
}

[[nodiscard]] bool validateConfig(const AnalyzerConfig& cfg) noexcept {
    if (!std::isfinite(cfg.sampleRate) || cfg.sampleRate < 8000.0f || cfg.sampleRate > 384000.0f)
        return false;
    if (cfg.fftSize < 256 || !std::has_single_bit(cfg.fftSize))
        return false;
    if (cfg.hopSize == 0 || cfg.hopSize > cfg.fftSize)
        return false;
    if (cfg.hpssBands < 16 || cfg.hpssBands > 128)
        return false;
    if (cfg.hpssTimeFrames < 3 || cfg.hpssTimeFrames > kMaxMedianWindow ||
        (cfg.hpssTimeFrames % 2) == 0)
        return false;
    if (cfg.hpssFreqBins < 3 || cfg.hpssFreqBins > kMaxMedianWindow || (cfg.hpssFreqBins % 2) == 0)
        return false;
    if (!std::isfinite(cfg.onsetSensitivity) || cfg.onsetSensitivity <= 0.0f)
        return false;
    if (!std::isfinite(cfg.minBpm) || !std::isfinite(cfg.maxBpm) || cfg.minBpm < 30.0f ||
        cfg.maxBpm <= cfg.minBpm || cfg.maxBpm > 300.0f)
        return false;
    if (!std::isfinite(cfg.beatHistorySeconds) || cfg.beatHistorySeconds < 2.0f)
        return false;
    if (!std::isfinite(cfg.spectralCompression) || cfg.spectralCompression <= 0.0f)
        return false;
    return true;
}

} // namespace

struct AudioAnalyzer::Impl {
    AnalyzerConfig cfg;
    std::unique_ptr<fft::FftPlan> plan;
    std::vector<float> window;
    float windowGain{1.0f};
    float hopSeconds{0.0f};
    float attackCoeff{0.0f};
    float releaseCoeff{0.0f};
    float cooldownFrames{1.0f};
    std::size_t numBins{0};
    float binHz{0.0f};

    // Preallocated analysis buffers (zero allocations in hot path).
    std::vector<float> inputRing;
    std::size_t ringWrite{0};
    std::size_t samplesSinceHop{0};
    std::vector<float> frameBuf;
    std::vector<std::complex<float>> spectrum;
    std::vector<float> magBuf;
    std::vector<float> powerBuf;

    // Log-spaced HPSS band mapping & circular spectrogram.
    std::vector<LogBandMap> logBands;
    std::vector<float> hpssRing; // [time][band] row-major
    std::size_t hpssWrite{0};
    std::size_t hpssFilled{0};
    std::vector<float> prevLogMag;

    // Onset detectors.
    OnsetDetectorState kickOnset{};
    OnsetDetectorState snareOnset{};
    OnsetDetectorState hatOnset{};
    OnsetDetectorState overallOnset{};

    // Envelope state.
    std::array<float, kBandCount> envState{};

    // Beat tracker history & phase.
    std::vector<float> beatHistory;
    std::size_t beatWrite{0};
    std::size_t beatFilled{0};
    float beatPhase{0.0f};
    float bpmEstimate{0.0f};
    float bpmConfidence{0.0f};
    std::size_t beatUpdateCounter{0};

    AudioFeatures latest{};
    std::uint64_t frameIndex{0};

    Impl(const AnalyzerConfig& config, std::unique_ptr<fft::FftPlan> fftPlan)
        : cfg(config), plan(std::move(fftPlan)) {
        window = fft::window::hann(cfg.fftSize);
        const float wSum = std::accumulate(window.begin(), window.end(), 0.0f);
        windowGain = (wSum > 0.0f) ? (2.0f / wSum) : 1.0f;

        hopSeconds = static_cast<float>(cfg.hopSize) / cfg.sampleRate;
        attackCoeff = expCoeff(hopSeconds, cfg.attackMs);
        releaseCoeff = expCoeff(hopSeconds, cfg.releaseMs);
        cooldownFrames = std::max(1.0f, (cfg.onsetCooldownMs * 0.001f) / hopSeconds);

        numBins = plan->outputBins();
        binHz = cfg.sampleRate / static_cast<float>(cfg.fftSize);

        inputRing.assign(cfg.fftSize, 0.0f);
        frameBuf.assign(cfg.fftSize, 0.0f);
        spectrum.assign(numBins, std::complex<float>{0.0f, 0.0f});
        magBuf.assign(numBins, 0.0f);
        powerBuf.assign(numBins, 0.0f);

        buildLogBands();

        hpssRing.assign(cfg.hpssTimeFrames * cfg.hpssBands, 0.0f);
        prevLogMag.assign(cfg.hpssBands, 0.0f);

        const auto historyFrames = std::max<std::size_t>(
            64, static_cast<std::size_t>(std::ceil(cfg.beatHistorySeconds / hopSeconds)));
        beatHistory.assign(historyFrames, 0.0f);
    }

    void buildLogBands() {
        logBands.resize(cfg.hpssBands);
        const float nyquist = cfg.sampleRate * 0.5f;
        const float minHz = 20.0f;
        const float maxHz = std::min(16000.0f, nyquist * 0.98f);
        const float logMin = std::log(minHz);
        const float logSpan = std::log(std::max(maxHz, minHz + 1.0f)) - logMin;

        for (std::size_t b = 0; b < cfg.hpssBands; ++b) {
            const float f0 =
                std::exp(logMin + logSpan * static_cast<float>(b) / static_cast<float>(cfg.hpssBands));
            const float f1 = std::exp(logMin + logSpan * static_cast<float>(b + 1) /
                                                   static_cast<float>(cfg.hpssBands));
            const float fc = std::sqrt(f0 * f1);
            auto start = static_cast<std::size_t>(std::floor(f0 / binHz));
            auto end = static_cast<std::size_t>(std::ceil(f1 / binHz));
            start = std::clamp<std::size_t>(start, 1, numBins - 1);
            end = std::clamp<std::size_t>(std::max(end, start + 1), start + 1, numBins);
            logBands[b] = LogBandMap{
                .startBin = start,
                .endBin = end,
                .centerHz = fc,
                .musicalIndex = musicalIndexForFreq(fc),
            };
        }
    }

    void reset() noexcept {
        std::ranges::fill(inputRing, 0.0f);
        ringWrite = 0;
        samplesSinceHop = 0;
        std::ranges::fill(hpssRing, 0.0f);
        hpssWrite = 0;
        hpssFilled = 0;
        std::ranges::fill(prevLogMag, 0.0f);
        kickOnset.reset();
        snareOnset.reset();
        hatOnset.reset();
        overallOnset.reset();
        envState.fill(0.0f);
        std::ranges::fill(beatHistory, 0.0f);
        beatWrite = 0;
        beatFilled = 0;
        beatPhase = 0.0f;
        bpmEstimate = 0.0f;
        bpmConfidence = 0.0f;
        beatUpdateCounter = 0;
        latest = AudioFeatures{};
        frameIndex = 0;
    }

    [[nodiscard]] AudioFeatures computeFromFrame(std::span<const float> rawFrame) noexcept {
        // 1. Time-domain descriptors + windowing.
        double sumSq = 0.0;
        float peak = 0.0f;
        for (std::size_t i = 0; i < cfg.fftSize; ++i) {
            const float s = rawFrame[i];
            sumSq += static_cast<double>(s) * static_cast<double>(s);
            peak = std::max(peak, std::fabs(s));
            frameBuf[i] = s * window[i];
        }
        const float rms = static_cast<float>(std::sqrt(sumSq / static_cast<double>(cfg.fftSize)));
        const float crest = (rms > kEps) ? (peak / rms) : 0.0f;

        // 2. R2C FFT (preallocated plan & buffers).
        (void)plan->executeR2C(frameBuf, spectrum);

        // 3. Magnitude, power, and spectral descriptors (centroid, flatness, 85% rolloff).
        double magSum = 0.0;
        double weightedFreqSum = 0.0;
        double powerSum = 0.0;
        double logPowerSum = 0.0;
        const std::size_t descBins = (numBins > 1) ? (numBins - 1) : 1;

        for (std::size_t k = 0; k < numBins; ++k) {
            const float re = spectrum[k].real();
            const float im = spectrum[k].imag();
            const float rawMag = std::sqrt(re * re + im * im) * windowGain;
            const float pwr = rawMag * rawMag;
            magBuf[k] = rawMag;
            powerBuf[k] = pwr;
            if (k > 0) {
                const float freq = static_cast<float>(k) * binHz;
                magSum += static_cast<double>(rawMag);
                weightedFreqSum += static_cast<double>(rawMag) * static_cast<double>(freq);
                powerSum += static_cast<double>(pwr);
                logPowerSum += std::log(static_cast<double>(std::max(pwr, kLogMinFloor)));
            }
        }

        const float centroidHz =
            (magSum > kEps) ? static_cast<float>(weightedFreqSum / magSum) : 0.0f;
        const double arithMean = powerSum / static_cast<double>(descBins);
        const double geomMean = std::exp(logPowerSum / static_cast<double>(descBins));
        const float flatness = (arithMean > kLogMinFloor)
                                   ? std::clamp(static_cast<float>(geomMean / arithMean), 0.0f, 1.0f)
                                   : 0.0f;

        float rolloffHz = 0.0f;
        if (powerSum > kEps) {
            const double target = powerSum * static_cast<double>(kRolloffRatio);
            double accum = 0.0;
            for (std::size_t k = 1; k < numBins; ++k) {
                accum += static_cast<double>(powerBuf[k]);
                if (accum >= target) {
                    rolloffHz = static_cast<float>(k) * binHz;
                    break;
                }
            }
        }

        // 4. Aggregate into 64 log bands & push into HPSS circular buffer.
        const std::size_t rowOffset = hpssWrite * cfg.hpssBands;
        std::array<float, kBandCount> bandEnergySum{};
        std::array<std::size_t, kBandCount> bandCounts{};
        std::array<float, kBandCount> fluxSum{};
        float totalFlux = 0.0f;

        for (std::size_t b = 0; b < cfg.hpssBands; ++b) {
            const auto& m = logBands[b];
            float acc = 0.0f;
            for (std::size_t k = m.startBin; k < m.endBin; ++k)
                acc += magBuf[k];
            const float avgMag = acc / static_cast<float>(m.endBin - m.startBin);
            hpssRing[rowOffset + b] = avgMag;

            bandEnergySum[m.musicalIndex] += avgMag;
            bandCounts[m.musicalIndex] += 1;

            // Log-compressed half-wave rectified spectral flux.
            const float logMag = std::log1p(cfg.spectralCompression * avgMag);
            const float diff = std::max(0.0f, logMag - prevLogMag[b]);
            prevLogMag[b] = logMag;
            fluxSum[m.musicalIndex] += diff;
            totalFlux += diff;
        }

        const std::size_t centerSlot =
            (hpssWrite + cfg.hpssTimeFrames - (cfg.hpssTimeFrames / 2)) % cfg.hpssTimeFrames;
        hpssWrite = (hpssWrite + 1) % cfg.hpssTimeFrames;
        if (hpssFilled < cfg.hpssTimeFrames)
            ++hpssFilled;

        // 5. Lightweight Fitzgerald HPSS (median over time vs median over frequency).
        std::array<float, kBandCount> harmSum{};
        std::array<float, kBandCount> percSum{};
        float totalHarm = 0.0f;
        float totalPerc = 0.0f;
        const std::size_t halfFreq = cfg.hpssFreqBins / 2;
        std::array<float, kMaxMedianWindow> scratchTime{};
        std::array<float, kMaxMedianWindow> scratchFreq{};

        for (std::size_t b = 0; b < cfg.hpssBands; ++b) {
            const float centerMag = hpssRing[centerSlot * cfg.hpssBands + b];

            // Harmonic estimate: median across available time frames for band b.
            for (std::size_t t = 0; t < hpssFilled; ++t) {
                const std::size_t slot =
                    (hpssWrite + cfg.hpssTimeFrames - hpssFilled + t) % cfg.hpssTimeFrames;
                scratchTime[t] = hpssRing[slot * cfg.hpssBands + b];
            }
            const float hMed = medianInPlace(std::span<float>{scratchTime.data(), hpssFilled});

            // Percussive estimate: median across neighboring frequency bands at centerSlot.
            std::size_t fCount = 0;
            const std::size_t fStart = (b > halfFreq) ? (b - halfFreq) : 0;
            const std::size_t fEnd = std::min(cfg.hpssBands, b + halfFreq + 1);
            for (std::size_t fb = fStart; fb < fEnd; ++fb)
                scratchFreq[fCount++] = hpssRing[centerSlot * cfg.hpssBands + fb];
            const float pMed = medianInPlace(std::span<float>{scratchFreq.data(), fCount});

            // Wiener-style soft masks (p = 2).
            const float h2 = hMed * hMed;
            const float p2 = pMed * pMed;
            const float denom = h2 + p2 + kEps;
            const float hVal = centerMag * (h2 / denom);
            const float pVal = centerMag * (p2 / denom);

            const std::size_t mi = logBands[b].musicalIndex;
            harmSum[mi] += hVal;
            percSum[mi] += pVal;
            totalHarm += hVal;
            totalPerc += pVal;
        }

        // 6. Populate musical bands & asymmetric envelopes.
        AudioFeatures out{};
        for (std::size_t i = 0; i < kBandCount; ++i) {
            const auto id = static_cast<BandId>(i);
            const float inv = (bandCounts[i] > 0) ? (1.0f / static_cast<float>(bandCounts[i])) : 0.0f;
            const float bandVal = bandEnergySum[i] * inv;
            out.bands.set(id, bandVal);
            out.harmonicBands.set(id, harmSum[i] * inv);
            out.percussiveBands.set(id, percSum[i] * inv);

            const float coeff = (bandVal > envState[i]) ? attackCoeff : releaseCoeff;
            envState[i] = coeff * envState[i] + (1.0f - coeff) * bandVal;
            out.envelopes.set(id, envState[i]);
        }

        out.harmonicEnergy = totalHarm;
        out.percussiveEnergy = totalPerc;
        const float hpTotal = totalHarm + totalPerc;
        out.harmonicRatio = (hpTotal > kEps) ? std::clamp(totalHarm / hpTotal, 0.0f, 1.0f) : 0.5f;

        // 7. Specialized onset detection (kick / snare / hat / overall).
        const float invTotalBands = 1.0f / static_cast<float>(cfg.hpssBands);
        const float kickRaw = (fluxSum[0] + 0.5f * fluxSum[1]) * (1.0f - 0.5f * flatness);
        const float snareRaw = (0.6f * fluxSum[2] + fluxSum[4]) * (0.5f + 0.5f * flatness);
        const float hatRaw = fluxSum[5] * (0.35f + 0.65f * flatness);
        const float overallRaw = totalFlux * invTotalBands;

        out.onsets.kick = kickOnset.update(kickRaw, cfg.onsetSensitivity, cooldownFrames);
        out.onsets.snare = snareOnset.update(snareRaw, cfg.onsetSensitivity, cooldownFrames);
        out.onsets.hat = hatOnset.update(hatRaw, cfg.onsetSensitivity, cooldownFrames);
        out.onsets.overall = overallOnset.update(overallRaw, cfg.onsetSensitivity, cooldownFrames);

        // 8. Spectral descriptors.
        out.spectral = SpectralDescriptors{
            .centroidHz = centroidHz,
            .flatness = flatness,
            .rolloffHz = rolloffHz,
            .rms = rms,
            .peak = peak,
            .crestFactor = crest,
        };

        // 9. Live BPM & beat phase tracker (autocorrelation updated every ~8 hops).
        updateBeatTracker(overallRaw, out.onsets.kick.triggered);
        out.beat = BeatState{
            .bpm = bpmEstimate,
            .confidence = bpmConfidence,
            .phase = beatPhase,
        };

        out.frameIndex = frameIndex++;
        latest = out;
        return out;
    }

    void updateBeatTracker(float onsetStrength, bool kickTriggered) noexcept {
        beatHistory[beatWrite] = onsetStrength;
        beatWrite = (beatWrite + 1) % beatHistory.size();
        if (beatFilled < beatHistory.size())
            ++beatFilled;

        // Advance phase continuously using current BPM estimate.
        if (bpmEstimate > 0.0f) {
            beatPhase += hopSeconds * (bpmEstimate / 60.0f);
            while (beatPhase >= 1.0f)
                beatPhase -= 1.0f;
        }
        // Gently lock phase toward 0 on confident kick hits.
        if (kickTriggered && bpmConfidence > 0.25f) {
            if (beatPhase > 0.5f)
                beatPhase = beatPhase + (1.0f - beatPhase) * 0.35f;
            else
                beatPhase *= 0.65f;
            if (beatPhase >= 1.0f)
                beatPhase -= 1.0f;
        }

        // Re-estimate BPM every 8 hops once ~1.5s of onset history is buffered.
        if (++beatUpdateCounter < 8)
            return;
        beatUpdateCounter = 0;

        const std::size_t minLag = std::max<std::size_t>(
            1, static_cast<std::size_t>(std::floor((60.0f / cfg.maxBpm) / hopSeconds)));
        const std::size_t maxLag =
            static_cast<std::size_t>(std::ceil((60.0f / cfg.minBpm) / hopSeconds));
        if (beatFilled <= maxLag + 4)
            return;

        float bestScore = 0.0f;
        float secondScore = 0.0f;
        std::size_t bestLag = 0;

        const std::size_t n = beatFilled;
        const std::size_t base = (beatWrite + beatHistory.size() - n) % beatHistory.size();

        for (std::size_t lag = minLag; lag <= maxLag; ++lag) {
            double corr = 0.0;
            const std::size_t pairs = n - lag;
            for (std::size_t i = 0; i < pairs; ++i) {
                const float a = beatHistory[(base + i) % beatHistory.size()];
                const float b = beatHistory[(base + i + lag) % beatHistory.size()];
                corr += static_cast<double>(a) * static_cast<double>(b);
            }
            const float normCorr = static_cast<float>(corr / static_cast<double>(pairs));
            const float lagBpm = 60.0f / (static_cast<float>(lag) * hopSeconds);
            const float octDiff = std::log2(lagBpm / kTempoPriorCenterBpm);
            const float prior = std::exp(-0.5f * (octDiff * octDiff) /
                                         (kTempoPriorOctaves * kTempoPriorOctaves));
            const float score = normCorr * prior;
            if (score > bestScore) {
                secondScore = bestScore;
                bestScore = score;
                bestLag = lag;
            } else if (score > secondScore) {
                secondScore = score;
            }
        }

        if (bestLag > 0 && bestScore > kEps) {
            bpmEstimate = 60.0f / (static_cast<float>(bestLag) * hopSeconds);
            const float ratio =
                (secondScore > kEps) ? std::clamp((bestScore - secondScore) / bestScore, 0.0f, 1.0f)
                                     : 0.0f;
            // Smooth confidence to avoid flicker.
            const float targetConf = std::clamp(ratio * 2.5f, 0.0f, 1.0f);
            bpmConfidence = 0.7f * bpmConfidence + 0.3f * targetConf;
        }
    }
};

AudioAnalyzer::AudioAnalyzer(std::unique_ptr<Impl> impl) noexcept : impl_(std::move(impl)) {}
AudioAnalyzer::AudioAnalyzer(AudioAnalyzer&&) noexcept = default;
AudioAnalyzer& AudioAnalyzer::operator=(AudioAnalyzer&&) noexcept = default;
AudioAnalyzer::~AudioAnalyzer() = default;

kanariv::utils::Expected<std::unique_ptr<AudioAnalyzer>>
AudioAnalyzer::create(const AnalyzerConfig& config) {
    if (!validateConfig(config))
        return std::unexpected(Error{StatusCode::InvalidArg, "invalid AnalyzerConfig"});

    auto plan = fft::FftPlan::createR2C(config.fftSize);
    if (!plan)
        return std::unexpected(plan.error());

    auto impl = std::make_unique<Impl>(config, std::move(*plan));
    return std::unique_ptr<AudioAnalyzer>(new AudioAnalyzer(std::move(impl)));
}

std::optional<AudioFeatures> AudioAnalyzer::push(std::span<const float> mono) noexcept {
    std::optional<AudioFeatures> result;
    for (const float s : mono) {
        impl_->inputRing[impl_->ringWrite] = s;
        impl_->ringWrite = (impl_->ringWrite + 1) % impl_->cfg.fftSize;
        if (++impl_->samplesSinceHop >= impl_->cfg.hopSize) {
            impl_->samplesSinceHop = 0;
            // Linearize circular ring into frameBuf (oldest -> newest) before compute.
            // Copy into a small temp view via frameBuf? computeFromFrame reads rawFrame
            // sequentially and writes frameBuf, so copy oldest-first into a local slice:
            const std::size_t n = impl_->cfg.fftSize;
            const std::size_t first = n - impl_->ringWrite;
            std::copy_n(impl_->inputRing.begin() + static_cast<std::ptrdiff_t>(impl_->ringWrite),
                        first, impl_->frameBuf.begin());
            std::copy_n(impl_->inputRing.begin(), impl_->ringWrite,
                        impl_->frameBuf.begin() + static_cast<std::ptrdiff_t>(first));
            result = impl_->computeFromFrame(impl_->frameBuf);
        }
    }
    return result;
}

kanariv::utils::Expected<AudioFeatures>
AudioAnalyzer::analyzeFrame(std::span<const float> frame) {
    if (frame.size() != impl_->cfg.fftSize)
        return std::unexpected(Error{StatusCode::InvalidArg, "frame size must match fftSize"});
    return impl_->computeFromFrame(frame);
}

AudioFeatures AudioAnalyzer::latest() const noexcept { return impl_->latest; }
const AnalyzerConfig& AudioAnalyzer::config() const noexcept { return impl_->cfg; }
void AudioAnalyzer::reset() noexcept { impl_->reset(); }

struct SmartSpectrumAnalyzer::Impl {
    static constexpr std::size_t kFftSize = 2048;
    static constexpr std::size_t kHopSize = 512;
    static constexpr std::size_t kHpssTimeFrames = 9;
    static constexpr std::size_t kFreqHalfWindow = 3;

    std::size_t bands{64};
    float sampleRate{48000.0f};
    std::unique_ptr<fft::FftPlan> plan;
    std::vector<float> window;
    float windowGain{1.0f};
    std::size_t numBins{0};
    float binHz{0.0f};

    std::vector<float> inputRing;
    std::size_t ringWrite{0};
    std::size_t samplesSinceHop{0};
    std::vector<float> frameBuf;
    std::vector<std::complex<float>> spectrum;
    std::vector<float> magBuf;

    struct BandRange {
        std::size_t lo{1};
        std::size_t hi{2};
        float normPos{0.0f}; // 0..1 from low -> high
        float tilt{1.0f};
    };
    std::vector<BandRange> ranges;

    // Circular HPSS buffer [time][band]
    std::vector<float> hpssRing;
    std::size_t hpssWrite{0};
    std::size_t hpssFilled{0};

    std::vector<float> prevLogMag;
    std::vector<float> env;
    std::vector<std::uint8_t> output;
    float adaptivePeak{0.08f};

    Impl(std::uint16_t bandCount, std::uint32_t sr)
        : bands(std::clamp<std::size_t>(bandCount == 0 ? 64 : bandCount, 1, 128)),
          sampleRate(static_cast<float>(std::clamp<std::uint32_t>(sr == 0 ? 48000 : sr, 8000, 384000))) {
        auto created = fft::FftPlan::createR2C(kFftSize);
        if (created)
            plan = std::move(*created);
        window = fft::window::hann(kFftSize);
        const float wSum = std::accumulate(window.begin(), window.end(), 0.0f);
        windowGain = (wSum > 0.0f) ? (2.0f / wSum) : 1.0f;

        numBins = plan ? plan->outputBins() : (kFftSize / 2 + 1);
        binHz = sampleRate / static_cast<float>(kFftSize);

        inputRing.assign(kFftSize, 0.0f);
        frameBuf.assign(kFftSize, 0.0f);
        spectrum.assign(numBins, std::complex<float>{0.0f, 0.0f});
        magBuf.assign(numBins, 0.0f);

        ranges.resize(bands);
        const float minHz = 28.0f;
        const float maxHz = std::min(16500.0f, sampleRate * 0.48f);
        const float logMin = std::log(minHz);
        const float logSpan = std::log(std::max(maxHz, minHz + 1.0f)) - logMin;
        for (std::size_t i = 0; i < bands; ++i) {
            const float f0 =
                std::exp(logMin + logSpan * static_cast<float>(i) / static_cast<float>(bands));
            const float f1 =
                std::exp(logMin + logSpan * static_cast<float>(i + 1) / static_cast<float>(bands));
            auto lo = static_cast<std::size_t>(std::floor(f0 / binHz));
            auto hi = static_cast<std::size_t>(std::ceil(f1 / binHz));
            lo = std::clamp<std::size_t>(lo, 1, numBins - 1);
            hi = std::clamp<std::size_t>(std::max(hi, lo + 1), lo + 1, numBins);
            const float u = (bands > 1) ? (static_cast<float>(i) / static_cast<float>(bands - 1)) : 0.0f;
            // Psychoacoustic tilt: lift upper presence & hats gently without blowing up sub.
            const float tilt = 1.0f + u * 2.4f;
            ranges[i] = BandRange{.lo = lo, .hi = hi, .normPos = u, .tilt = tilt};
        }

        hpssRing.assign(kHpssTimeFrames * bands, 0.0f);
        prevLogMag.assign(bands, 0.0f);
        env.assign(bands, 0.0f);
        output.assign(bands, 0);
    }

    void reset() noexcept {
        std::ranges::fill(inputRing, 0.0f);
        ringWrite = 0;
        samplesSinceHop = 0;
        std::ranges::fill(hpssRing, 0.0f);
        hpssWrite = 0;
        hpssFilled = 0;
        std::ranges::fill(prevLogMag, 0.0f);
        std::ranges::fill(env, 0.0f);
        std::ranges::fill(output, std::uint8_t{0});
        adaptivePeak = 0.08f;
    }

    void processHop() noexcept {
        if (!plan)
            return;
        // Linearize circular ring (oldest -> newest) and apply Hann window.
        for (std::size_t i = 0; i < kFftSize; ++i)
            frameBuf[i] = inputRing[(ringWrite + i) % kFftSize] * window[i];

        (void)plan->executeR2C(frameBuf, spectrum);
        for (std::size_t k = 0; k < numBins; ++k) {
            const float re = spectrum[k].real();
            const float im = spectrum[k].imag();
            magBuf[k] = std::sqrt(re * re + im * im) * windowGain;
        }

        // Compute log-band raw magnitudes & push into HPSS circular buffer.
        const std::size_t row = hpssWrite * bands;
        float frameMax = 0.0f;
        for (std::size_t b = 0; b < bands; ++b) {
            const auto& r = ranges[b];
            float sum = 0.0f;
            for (std::size_t k = r.lo; k < r.hi; ++k)
                sum += magBuf[k];
            const float raw = std::sqrt(sum / static_cast<float>(r.hi - r.lo)) * r.tilt;
            hpssRing[row + b] = raw;
            frameMax = std::max(frameMax, raw);
        }

        const std::size_t centerSlot =
            (hpssWrite + kHpssTimeFrames - (kHpssTimeFrames / 2)) % kHpssTimeFrames;
        hpssWrite = (hpssWrite + 1) % kHpssTimeFrames;
        if (hpssFilled < kHpssTimeFrames)
            ++hpssFilled;

        // Smooth adaptive peak scaling (steady global scale; avoids frame-to-frame pumping).
        if (frameMax > adaptivePeak)
            adaptivePeak = adaptivePeak * 0.94f + frameMax * 0.06f;
        else
            adaptivePeak = std::max(0.06f, adaptivePeak * 0.997f);
        const float scale = 0.92f / adaptivePeak;

        std::array<float, kHpssTimeFrames> scratchTime{};
        std::array<float, kFreqHalfWindow * 2 + 1> scratchFreq{};
        std::array<float, 128> rawTargets{};
        std::array<float, 128> pMasks{};

        for (std::size_t b = 0; b < bands; ++b) {
            const float curRaw = hpssRing[row + b];
            const float centerRaw = hpssRing[centerSlot * bands + b];

            // Harmonic estimate: median across time frames for band b.
            for (std::size_t t = 0; t < hpssFilled; ++t) {
                const std::size_t slot =
                    (hpssWrite + kHpssTimeFrames - hpssFilled + t) % kHpssTimeFrames;
                scratchTime[t] = hpssRing[slot * bands + b];
            }
            const float hMed = medianInPlace(std::span<float>{scratchTime.data(), hpssFilled});

            // Percussive estimate: median across neighboring bands at centerSlot.
            std::size_t fCount = 0;
            const std::size_t fStart = (b > kFreqHalfWindow) ? (b - kFreqHalfWindow) : 0;
            const std::size_t fEnd = std::min(bands, b + kFreqHalfWindow + 1);
            for (std::size_t fb = fStart; fb < fEnd; ++fb)
                scratchFreq[fCount++] = hpssRing[centerSlot * bands + fb];
            const float pMed = medianInPlace(std::span<float>{scratchFreq.data(), fCount});

            // True Wiener soft masks (p = 2).
            const float h2 = hMed * hMed;
            const float p2 = pMed * pMed;
            const float denom = h2 + p2 + kEps;
            const float hMask = h2 / denom;
            const float pMask = p2 / denom;
            pMasks[b] = pMask;

            // Properly scaled half-wave rectified log-compressed spectral flux with noise deadband.
            const float logMag = std::log1p(8.0f * curRaw * scale);
            const float rawFlux = std::max(0.0f, logMag - prevLogMag[b]);
            prevLogMag[b] = prevLogMag[b] * 0.35f + logMag * 0.65f;
            const float flux = std::clamp(rawFlux - 0.08f, 0.0f, 0.75f);

            // Role-aware blend:
            //  - Low bands (<0.22): controlled kick/sub transient punch
            //  - Mid bands (0.22..0.68): smooth harmonic/synth glide
            //  - High bands (>0.68): crisp percussive snare/hi-hat shimmer without static flicker
            const float u = ranges[b].normPos;
            const float rolePunch = (u < 0.22f) ? 0.26f : ((u > 0.68f) ? 0.24f : 0.14f);
            const float maskedBase =
                (curRaw * (0.35f + 0.35f * pMask) + centerRaw * (0.30f + 0.35f * hMask)) * scale *
                0.78f;
            rawTargets[b] = std::clamp(
                maskedBase + flux * rolePunch * (0.35f + 0.65f * pMask), 0.0f, 1.0f);
        }

        // Light 3-tap spatial smoothing so neighboring bars glide cohesively without jitter.
        for (std::size_t b = 0; b < bands; ++b) {
            const float left = rawTargets[b > 0 ? b - 1 : 0];
            const float mid = rawTargets[b];
            const float right = rawTargets[b + 1 < bands ? b + 1 : bands - 1];
            const float target = 0.16f * left + 0.68f * mid + 0.16f * right;

            // Smooth role-aware envelopes: percussive hits stay snappier without flickering.
            const float pMask = pMasks[b];
            const float attack = std::clamp(0.18f + 0.22f * pMask, 0.16f, 0.42f);
            const float decay = std::clamp(0.94f - 0.05f * pMask, 0.88f, 0.95f);
            const float prevEnv = env[b];
            const float next = (target >= prevEnv) ? (prevEnv + (target - prevEnv) * attack)
                                                   : std::max(target, prevEnv * decay);
            env[b] = next;
            output[b] = static_cast<std::uint8_t>(std::clamp(std::lround(next * 255.0f), 0L, 255L));
        }
    }
};

SmartSpectrumAnalyzer::SmartSpectrumAnalyzer(std::uint16_t bands, std::uint32_t sampleRate)
    : bands_(static_cast<std::uint16_t>(std::clamp<std::uint16_t>(bands == 0 ? 64 : bands, 1, 128))),
      sampleRate_(std::clamp<std::uint32_t>(sampleRate == 0 ? 48000 : sampleRate, 8000, 384000)),
      impl_(std::make_unique<Impl>(bands_, sampleRate_)) {}

SmartSpectrumAnalyzer::~SmartSpectrumAnalyzer() = default;
SmartSpectrumAnalyzer::SmartSpectrumAnalyzer(SmartSpectrumAnalyzer&&) noexcept = default;
SmartSpectrumAnalyzer&
SmartSpectrumAnalyzer::operator=(SmartSpectrumAnalyzer&&) noexcept = default;

std::vector<std::uint8_t> SmartSpectrumAnalyzer::execute(std::span<const float> pcm) {
    for (const float s : pcm) {
        impl_->inputRing[impl_->ringWrite] = s;
        impl_->ringWrite = (impl_->ringWrite + 1) % Impl::kFftSize;
        if (++impl_->samplesSinceHop >= Impl::kHopSize) {
            impl_->samplesSinceHop = 0;
            impl_->processHop();
        }
    }
    return impl_->output;
}

void SmartSpectrumAnalyzer::reset() noexcept { impl_->reset(); }

} // namespace kanariv::dsp::analyzer
