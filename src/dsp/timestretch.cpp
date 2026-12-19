#include <algorithm>
#include <cmath>
#include <cstddef>
#include <kanariv/dsp/fft.hpp>
#include <kanariv/dsp/timestretch.hpp>
#include <kanariv/utils/error.hpp>
#include <vector>

namespace kanariv::dsp::timestretch {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

inline constexpr double kMinSampleRate = 8000.0;
inline constexpr double kMaxSampleRate = 384000.0;
inline constexpr std::size_t kMaxChannels = 8;

} // namespace

WsolaStretcher::WsolaStretcher(double sampleRate, std::size_t channels) noexcept
    : sampleRate_(sampleRate), channels_(channels) {
    // ~40 ms analysis window, 50% overlap (20 ms hop), +/-10 ms similarity search.
    winFrames_ = std::max<std::size_t>(256, static_cast<std::size_t>(std::lround(sampleRate * 0.04)));
    if ((winFrames_ & 1U) != 0U)
        ++winFrames_;
    synHop_ = winFrames_ / 2;
    searchFrames_ = std::max<std::size_t>(32, static_cast<std::size_t>(std::lround(sampleRate * 0.01)));
    window_ = fft::window::hann(winFrames_);
}

kanariv::utils::Expected<WsolaStretcher> WsolaStretcher::create(double sampleRate,
                                                                std::size_t channels) {
    if (!std::isfinite(sampleRate) || sampleRate < kMinSampleRate || sampleRate > kMaxSampleRate)
        return std::unexpected(Error{StatusCode::InvalidArg, "invalid sample rate for WSOLA"});
    if (channels == 0 || channels > kMaxChannels)
        return std::unexpected(Error{StatusCode::InvalidArg, "channels must be in 1..8"});
    return WsolaStretcher(sampleRate, channels);
}

void WsolaStretcher::setRate(double rate) noexcept {
    if (!std::isfinite(rate)) {
        rate_ = 1.0;
        return;
    }
    rate_ = std::clamp(rate, kMinRate, kMaxRate);
}

std::vector<float> WsolaStretcher::process(std::span<const float> input) {
    if (input.empty() || std::fabs(rate_ - 1.0) < 1.0e-4)
        return std::vector<float>(input.begin(), input.end());

    const std::size_t inFrames = input.size() / channels_;
    if (inFrames <= winFrames_)
        return std::vector<float>(input.begin(), input.end());

    const auto outFrames = std::max<std::size_t>(
        winFrames_, static_cast<std::size_t>(std::llround(static_cast<double>(inFrames) / rate_)));
    std::vector<float> out(outFrames * channels_, 0.0f);
    std::vector<float> weight(outFrames, 0.0f);

    // Seed first frame directly.
    for (std::size_t i = 0; i < winFrames_ && i < inFrames; ++i) {
        const float w = window_[i];
        weight[i] += w;
        for (std::size_t c = 0; c < channels_; ++c)
            out[i * channels_ + c] += input[i * channels_ + c] * w;
    }

    std::size_t prevInPos = 0;
    std::size_t outPos = synHop_;
    while (outPos + winFrames_ <= outFrames) {
        const auto idealIn =
            static_cast<std::size_t>(std::llround(static_cast<double>(outPos) * rate_));
        if (idealIn >= inFrames)
            break;

        const std::size_t lo = (idealIn > searchFrames_) ? (idealIn - searchFrames_) : 0;
        const std::size_t hi =
            std::min(idealIn + searchFrames_, inFrames > winFrames_ ? inFrames - winFrames_ : 0);

        // Reference tail: the natural continuation of the previous input frame.
        const std::size_t refPos = std::min(prevInPos + synHop_, inFrames > synHop_ ? inFrames - synHop_ : 0);

        std::size_t bestPos = std::clamp(idealIn, lo, std::max(lo, hi));
        double bestScore = -1.0e30;
        const std::size_t cmpLen = std::min<std::size_t>(synHop_, inFrames - refPos);

        // Normalized cross-correlation search (mono-summed for phase coherence across channels).
        for (std::size_t cand = lo; cand <= hi && cand + cmpLen <= inFrames; cand += 2) {
            double num = 0.0;
            double denA = 0.0;
            double denB = 0.0;
            for (std::size_t i = 0; i < cmpLen; i += 2) {
                float a = 0.0f;
                float b = 0.0f;
                for (std::size_t c = 0; c < channels_; ++c) {
                    a += input[(refPos + i) * channels_ + c];
                    b += input[(cand + i) * channels_ + c];
                }
                num += static_cast<double>(a) * static_cast<double>(b);
                denA += static_cast<double>(a) * static_cast<double>(a);
                denB += static_cast<double>(b) * static_cast<double>(b);
            }
            const double denom = std::sqrt(denA * denB);
            const double score = (denom > 1.0e-12) ? (num / denom) : 0.0;
            if (score > bestScore) {
                bestScore = score;
                bestPos = cand;
            }
        }

        // Overlap-add best matching frame with Hann window.
        for (std::size_t i = 0; i < winFrames_ && (bestPos + i) < inFrames; ++i) {
            const float w = window_[i];
            weight[outPos + i] += w;
            for (std::size_t c = 0; c < channels_; ++c)
                out[(outPos + i) * channels_ + c] += input[(bestPos + i) * channels_ + c] * w;
        }
        prevInPos = bestPos;
        outPos += synHop_;
    }

    // Normalize by accumulated Hann window weights (COLAs cleanly to unity).
    for (std::size_t f = 0; f < outFrames; ++f) {
        if (weight[f] > 1.0e-4f) {
            const float invW = 1.0f / weight[f];
            for (std::size_t c = 0; c < channels_; ++c)
                out[f * channels_ + c] *= invW;
        }
    }
    return out;
}

} // namespace kanariv::dsp::timestretch
