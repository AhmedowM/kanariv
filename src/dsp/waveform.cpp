#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <kanariv/dsp/waveform.hpp>
#include <kanariv/utils/error.hpp>

namespace kanariv::dsp::waveform {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

} // namespace

std::vector<std::uint8_t> WaveformOverview::normalizedPeaks() const {
    std::vector<std::uint8_t> out(buckets.size(), 0);
    if (globalPeak <= 1.0e-7f)
        return out;
    const float inv = 1.0f / globalPeak;
    for (std::size_t i = 0; i < buckets.size(); ++i) {
        const float peak = std::max(std::fabs(buckets[i].min), std::fabs(buckets[i].max));
        const float norm = std::clamp(peak * inv, 0.0f, 1.0f);
        out[i] = static_cast<std::uint8_t>(std::lround(norm * 255.0f));
    }
    return out;
}

kanariv::utils::Expected<WaveformOverview> computeOverview(std::span<const float> interleaved,
                                                           std::size_t channels,
                                                           std::size_t bucketCount) {
    if (channels == 0)
        return std::unexpected(Error{StatusCode::InvalidArg, "channels must be >= 1"});
    if (bucketCount == 0)
        return std::unexpected(Error{StatusCode::InvalidArg, "bucketCount must be >= 1"});

    const std::size_t totalFrames = interleaved.size() / channels;
    WaveformOverview overview{};
    overview.totalFrames = totalFrames;
    overview.buckets.resize(bucketCount);
    if (totalFrames == 0)
        return overview;

    const float invCh = 1.0f / static_cast<float>(channels);
    for (std::size_t b = 0; b < bucketCount; ++b) {
        const std::size_t start = (b * totalFrames) / bucketCount;
        const std::size_t end = std::max(start + 1, ((b + 1) * totalFrames) / bucketCount);
        const std::size_t clampedEnd = std::min(end, totalFrames);
        if (start >= totalFrames) {
            overview.buckets[b] = WaveformBucket{};
            continue;
        }
        float bMin = 1.0e9f;
        float bMax = -1.0e9f;
        double sumSq = 0.0;
        const std::size_t count = clampedEnd - start;
        for (std::size_t f = start; f < clampedEnd; ++f) {
            const std::size_t base = f * channels;
            float mono = 0.0f;
            for (std::size_t c = 0; c < channels; ++c)
                mono += interleaved[base + c];
            mono *= invCh;
            bMin = std::min(bMin, mono);
            bMax = std::max(bMax, mono);
            sumSq += static_cast<double>(mono) * static_cast<double>(mono);
        }
        overview.globalPeak = std::max({overview.globalPeak, std::fabs(bMin), std::fabs(bMax)});
        overview.buckets[b] = WaveformBucket{
            .min = bMin,
            .max = bMax,
            .rms = static_cast<float>(std::sqrt(sumSq / static_cast<double>(count))),
        };
    }
    return overview;
}

} // namespace kanariv::dsp::waveform
