#include <signalsmith-stretch.h>

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <kanariv/dsp/timestretch.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <vector>

namespace kanariv::dsp::timestretch {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

inline constexpr double kMinSampleRate = 8000.0;
inline constexpr double kMaxSampleRate = 384000.0;
inline constexpr std::size_t kMaxChannels = 8;

struct PlanarView {
    float* data{nullptr};
    std::size_t stride{0};

    float* operator[](int ch) noexcept { return data + static_cast<std::size_t>(ch) * stride; }
    const float* operator[](int ch) const noexcept {
        return data + static_cast<std::size_t>(ch) * stride;
    }
};

} // namespace

struct TimeStretcher::Impl {
    signalsmith::stretch::SignalsmithStretch<float> stretch;
    std::size_t channels{2};
    std::vector<float> inPlanar;
    std::vector<float> outPlanar;
    double fracOutFrames{0.0};
    bool active{false};
    int pendingLatency{0};

    Impl(double sampleRate, std::size_t ch) : channels(ch) {
        // Default preset (~120 ms block, 30 ms interval) gives strong polyphonic
        // and transient quality without excessive latency on seek/speed changes.
        stretch.presetDefault(static_cast<int>(ch), static_cast<float>(sampleRate));
        stretch.setTransposeSemitones(0.0f);
    }

    void reset() noexcept {
        stretch.reset();
        fracOutFrames = 0.0;
        active = false;
        pendingLatency = 0;
    }

    void deinterleave(std::span<const float> interleaved, std::size_t frames) {
        inPlanar.resize(frames * channels);
        for (std::size_t f = 0; f < frames; ++f) {
            const std::size_t base = f * channels;
            for (std::size_t c = 0; c < channels; ++c) {
                inPlanar[c * frames + f] = interleaved[base + c];
            }
        }
    }

    std::vector<float> interleave(std::size_t frames) const {
        std::vector<float> out(frames * channels);
        for (std::size_t f = 0; f < frames; ++f) {
            const std::size_t base = f * channels;
            for (std::size_t c = 0; c < channels; ++c) {
                out[base + c] = outPlanar[c * frames + f];
            }
        }
        return out;
    }
};

TimeStretcher::TimeStretcher(double sampleRate, std::size_t channels)
    : sampleRate_(sampleRate),
      channels_(channels),
      impl_(std::make_unique<Impl>(sampleRate, channels)) {}

TimeStretcher::TimeStretcher(TimeStretcher&&) noexcept = default;
TimeStretcher& TimeStretcher::operator=(TimeStretcher&&) noexcept = default;
TimeStretcher::~TimeStretcher() = default;

kanariv::utils::Expected<TimeStretcher> TimeStretcher::create(double sampleRate,
                                                              std::size_t channels) {
    if (!std::isfinite(sampleRate) || sampleRate < kMinSampleRate || sampleRate > kMaxSampleRate)
        return std::unexpected(Error{StatusCode::InvalidArg, "invalid sample rate for time-stretcher"});
    if (channels == 0 || channels > kMaxChannels)
        return std::unexpected(Error{StatusCode::InvalidArg, "channels must be in 1..8"});
    return TimeStretcher(sampleRate, channels);
}

void TimeStretcher::setRate(double rate) noexcept {
    if (!std::isfinite(rate)) {
        rate_ = 1.0;
        return;
    }
    rate_ = std::clamp(rate, kMinRate, kMaxRate);
}

void TimeStretcher::setPitchSemitones(double semitones) noexcept {
    if (!std::isfinite(semitones)) {
        pitchSemitones_ = 0.0;
    } else {
        pitchSemitones_ = std::clamp(semitones, kMinPitchSemitones, kMaxPitchSemitones);
    }
    if (impl_)
        impl_->stretch.setTransposeSemitones(static_cast<float>(pitchSemitones_));
}

void TimeStretcher::reset() noexcept {
    if (impl_)
        impl_->reset();
}

std::vector<float> TimeStretcher::processStreaming(std::span<const float> input) {
    if (!impl_)
        return {};
    if (std::fabs(rate_ - 1.0) < 1.0e-4 && std::fabs(pitchSemitones_) < 1.0e-4 && !impl_->active)
        return std::vector<float>(input.begin(), input.end());

    const std::size_t inFrames = input.size() / channels_;
    if (inFrames == 0)
        return {};

    // Track fractional output frames so long-term speed ratio has zero drift.
    const double exactOut = static_cast<double>(inFrames) / rate_ + impl_->fracOutFrames;
    const auto outFrames = static_cast<std::size_t>(std::max(0.0, std::floor(exactOut)));
    impl_->fracOutFrames = exactOut - static_cast<double>(outFrames);

    impl_->deinterleave(input, inFrames);
    impl_->outPlanar.resize(outFrames * channels_);

    PlanarView inView{impl_->inPlanar.data(), inFrames};
    PlanarView outView{impl_->outPlanar.data(), outFrames};

    if (!impl_->active) {
        impl_->active = true;
        impl_->pendingLatency = impl_->stretch.outputLatency();
    }

    if (outFrames > 0) {
        impl_->stretch.process(inView, static_cast<int>(inFrames), outView,
                               static_cast<int>(outFrames));
    }

    // Trim initial synthesis latency so streamed output matches audio timeline closely.
    if (impl_->pendingLatency > 0 && outFrames > 0) {
        const auto drop = std::min<std::size_t>(static_cast<std::size_t>(impl_->pendingLatency),
                                                outFrames);
        impl_->pendingLatency -= static_cast<int>(drop);
        const std::size_t keep = outFrames - drop;
        if (keep == 0)
            return {};
        std::vector<float> trimmed(keep * channels_);
        for (std::size_t f = 0; f < keep; ++f) {
            const std::size_t base = f * channels_;
            const std::size_t src = f + drop;
            for (std::size_t c = 0; c < channels_; ++c) {
                trimmed[base + c] = impl_->outPlanar[c * outFrames + src];
            }
        }
        return trimmed;
    }

    return impl_->interleave(outFrames);
}

std::vector<float> TimeStretcher::flush() {
    if (!impl_ || !impl_->active) {
        reset();
        return {};
    }
    const auto tailFrames =
        static_cast<std::size_t>(std::max(0, impl_->stretch.outputLatency() - impl_->pendingLatency));
    if (tailFrames == 0) {
        reset();
        return {};
    }
    // Feed silence to drain the synthesis overlap tail cleanly.
    const std::size_t padIn =
        static_cast<std::size_t>(std::max<long>(1L, std::lround(static_cast<double>(tailFrames) * rate_)));
    impl_->inPlanar.assign(padIn * channels_, 0.0f);
    impl_->outPlanar.resize(tailFrames * channels_);
    PlanarView inView{impl_->inPlanar.data(), padIn};
    PlanarView outView{impl_->outPlanar.data(), tailFrames};
    impl_->stretch.process(inView, static_cast<int>(padIn), outView, static_cast<int>(tailFrames));
    auto out = impl_->interleave(tailFrames);
    reset();
    return out;
}

std::vector<float> TimeStretcher::process(std::span<const float> input) {
    if (!impl_ || input.empty() ||
        (std::fabs(rate_ - 1.0) < 1.0e-4 && std::fabs(pitchSemitones_) < 1.0e-4))
        return std::vector<float>(input.begin(), input.end());

    const std::size_t inFrames = input.size() / channels_;
    if (inFrames == 0)
        return {};

    const auto outFrames =
        std::max<std::size_t>(1, static_cast<std::size_t>(std::llround(static_cast<double>(inFrames) / rate_)));

    // Use a dedicated local stretcher state so standalone calls never disturb streaming state.
    Impl local(sampleRate_, channels_);
    local.stretch.setTransposeSemitones(static_cast<float>(pitchSemitones_));
    local.deinterleave(input, inFrames);
    local.outPlanar.resize(outFrames * channels_);

    PlanarView inView{local.inPlanar.data(), inFrames};
    PlanarView outView{local.outPlanar.data(), outFrames};

    const auto preRoll =
        static_cast<std::size_t>(std::clamp(local.stretch.outputSeekLength(static_cast<float>(rate_)),
                                            0, static_cast<int>(inFrames)));
    if (preRoll > 0 && preRoll < inFrames) {
        local.stretch.outputSeek(inView, static_cast<int>(preRoll));
        const std::size_t remIn = inFrames - preRoll;
        PlanarView remView{local.inPlanar.data() + preRoll, inFrames};
        local.stretch.process(remView, static_cast<int>(remIn), outView,
                              static_cast<int>(outFrames));
    } else {
        local.stretch.process(inView, static_cast<int>(inFrames), outView,
                              static_cast<int>(outFrames));
    }

    return local.interleave(outFrames);
}

} // namespace kanariv::dsp::timestretch
