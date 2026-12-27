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

void WsolaStretcher::reset() noexcept {
    streamIn_.clear();
    overlapTail_.clear();
    prevRef_.clear();
    hasOverlap_ = false;
    nextIdealIn_ = 0.0;
}

std::vector<float> WsolaStretcher::processStreaming(std::span<const float> input) {
    if (std::fabs(rate_ - 1.0) < 1.0e-4 && streamIn_.empty() && !hasOverlap_)
        return std::vector<float>(input.begin(), input.end());

    if (!input.empty())
        streamIn_.insert(streamIn_.end(), input.begin(), input.end());

    const std::size_t inFrames = streamIn_.size() / channels_;
    std::vector<float> out;

    // Seed initial overlap state once we have at least one full window.
    if (!hasOverlap_) {
        if (inFrames < winFrames_)
            return out;
        out.resize(synHop_ * channels_);
        overlapTail_.resize(synHop_ * channels_);
        prevRef_.resize(synHop_ * channels_);
        for (std::size_t i = 0; i < synHop_; ++i) {
            const float wTail = window_[synHop_ + i];
            for (std::size_t c = 0; c < channels_; ++c) {
                out[i * channels_ + c] = streamIn_[i * channels_ + c];
                const float tailSample = streamIn_[(synHop_ + i) * channels_ + c];
                overlapTail_[i * channels_ + c] = tailSample * wTail;
                prevRef_[i * channels_ + c] = tailSample;
            }
        }
        hasOverlap_ = true;
        nextIdealIn_ = static_cast<double>(synHop_) * rate_;
    }

    // Emit COLA-exact 50%-overlap Hann hops while enough lookahead is buffered.
    while (true) {
        const auto idealIn = static_cast<std::size_t>(std::max<long long>(
            0LL, static_cast<long long>(std::llround(nextIdealIn_))));
        if (idealIn + searchFrames_ + winFrames_ > inFrames)
            break;

        const std::size_t lo = (idealIn > searchFrames_) ? (idealIn - searchFrames_) : 0;
        const std::size_t hi =
            std::min(idealIn + searchFrames_, inFrames - winFrames_);

        std::size_t bestPos = std::clamp(idealIn, lo, std::max(lo, hi));
        double bestScore = -1.0e30;

        for (std::size_t cand = lo; cand <= hi; cand += 2) {
            double num = 0.0;
            double denA = 0.0;
            double denB = 0.0;
            for (std::size_t i = 0; i < synHop_; i += 2) {
                float a = 0.0f;
                float b = 0.0f;
                for (std::size_t c = 0; c < channels_; ++c) {
                    a += prevRef_[i * channels_ + c];
                    b += streamIn_[(cand + i) * channels_ + c];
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

        const std::size_t outOff = out.size();
        out.resize(outOff + synHop_ * channels_);
        for (std::size_t i = 0; i < synHop_; ++i) {
            const float wHead = window_[i];
            const float wTail = window_[synHop_ + i];
            const float norm = wHead + wTail;
            const float invNorm = (norm > 1.0e-5f) ? (1.0f / norm) : 1.0f;
            for (std::size_t c = 0; c < channels_; ++c) {
                const float headSample = streamIn_[(bestPos + i) * channels_ + c];
                out[outOff + i * channels_ + c] =
                    (overlapTail_[i * channels_ + c] + headSample * wHead) * invNorm;
                const float tailSample = streamIn_[(bestPos + synHop_ + i) * channels_ + c];
                overlapTail_[i * channels_ + c] = tailSample * wTail;
                prevRef_[i * channels_ + c] = tailSample;
            }
        }
        nextIdealIn_ += static_cast<double>(synHop_) * rate_;
    }

    // Compact consumed prefix while keeping `searchFrames_` of lookbehind.
    const std::size_t floorIdeal =
        nextIdealIn_ > 0.0 ? static_cast<std::size_t>(std::floor(nextIdealIn_)) : 0;
    if (floorIdeal > searchFrames_ + synHop_) {
        const std::size_t dropFrames = floorIdeal - searchFrames_;
        const std::size_t dropSamples = std::min(streamIn_.size(), dropFrames * channels_);
        streamIn_.erase(streamIn_.begin(),
                        streamIn_.begin() + static_cast<std::ptrdiff_t>(dropSamples));
        nextIdealIn_ = std::max(0.0, nextIdealIn_ - static_cast<double>(dropFrames));
    }
    return out;
}

std::vector<float> WsolaStretcher::flush() {
    std::vector<float> out;
    if (hasOverlap_) {
        // Emit the decaying tail smoothly with zero-padded second half.
        out = overlapTail_;
    } else if (!streamIn_.empty()) {
        out = streamIn_;
    }
    reset();
    return out;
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
