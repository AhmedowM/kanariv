#include <algorithm>
#include <cmath>
#include <kanariv/dsp/silence_detector.hpp>

namespace kanariv::dsp::silence {

namespace {
inline constexpr double kPi = 3.14159265358979323846;
}

SilenceDetector::SilenceDetector(double sampleRate, std::size_t channels,
                                 SilenceConfig cfg) noexcept {
    configure(sampleRate, channels, cfg);
}

void SilenceDetector::configure(double sampleRate, std::size_t channels,
                                SilenceConfig cfg) noexcept {
    sampleRate_ = std::clamp(sampleRate, 8000.0, 384000.0);
    channels_ = std::clamp<std::size_t>(channels, 1, 8);
    cfg_.thresholdDb = std::clamp(cfg.thresholdDb, -90.0, -10.0);
    cfg_.minSilenceMs = std::clamp(cfg.minSilenceMs, 20.0, 5000.0);
    cfg_.spliceMs = std::clamp(cfg.spliceMs, 2.0, 100.0);
    thresholdLin_ = std::pow(10.0, cfg_.thresholdDb / 20.0);
    minSilenceFrames_ = static_cast<std::size_t>(sampleRate_ * cfg_.minSilenceMs / 1000.0);
    spliceFrames_ = static_cast<std::size_t>(sampleRate_ * cfg_.spliceMs / 1000.0);
    reset();
}

void SilenceDetector::reset() noexcept {
    silentFramesAccum_ = 0;
    inSkippedSilence_ = false;
    pendingSplicePos_ = 0;
    spliceActive_ = false;
}

double SilenceDetector::blockRmsDb(std::span<const float> interleaved) noexcept {
    if (interleaved.empty())
        return -120.0;
    double sumSq = 0.0;
    for (float s : interleaved) {
        const double d = static_cast<double>(s);
        sumSq += d * d;
    }
    const double rms = std::sqrt(sumSq / static_cast<double>(interleaved.size()));
    if (rms <= 1e-6)
        return -120.0;
    return 20.0 * std::log10(rms);
}

bool SilenceDetector::shouldSkipBlock(std::span<const float> interleaved) noexcept {
    if (interleaved.empty() || channels_ == 0)
        return false;
    const std::size_t frames = interleaved.size() / channels_;
    double sumSq = 0.0;
    for (float s : interleaved) {
        const double d = static_cast<double>(s);
        sumSq += d * d;
    }
    const double rms = std::sqrt(sumSq / static_cast<double>(interleaved.size()));
    if (rms <= thresholdLin_) {
        silentFramesAccum_ += frames;
        if (silentFramesAccum_ >= minSilenceFrames_) {
            inSkippedSilence_ = true;
            return true;
        }
        return false;
    }
    if (inSkippedSilence_) {
        inSkippedSilence_ = false;
        spliceActive_ = (spliceFrames_ > 0);
        pendingSplicePos_ = 0;
    }
    silentFramesAccum_ = 0;
    return false;
}

void SilenceDetector::applyResumeSplice(std::span<float> interleaved) noexcept {
    if (!spliceActive_ || spliceFrames_ == 0 || channels_ == 0)
        return;
    const std::size_t frames = interleaved.size() / channels_;
    for (std::size_t f = 0; f < frames && pendingSplicePos_ < spliceFrames_;
         ++f, ++pendingSplicePos_) {
        const double t =
            static_cast<double>(pendingSplicePos_) / static_cast<double>(spliceFrames_);
        const float gain = static_cast<float>(0.5 - 0.5 * std::cos(kPi * t));
        const std::size_t base = f * channels_;
        for (std::size_t c = 0; c < channels_; ++c)
            interleaved[base + c] *= gain;
    }
    if (pendingSplicePos_ >= spliceFrames_)
        spliceActive_ = false;
}

} // namespace kanariv::dsp::silence
