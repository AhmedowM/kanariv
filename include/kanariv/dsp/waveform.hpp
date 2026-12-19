#pragma once

/**
 * @file waveform.hpp
 * @brief Offline downsampled waveform overview peak extraction for seekbars.
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp_waveform kanariv.dsp.waveform
 */

#include <cstddef>
#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <span>
#include <vector>

namespace kanariv::dsp::waveform {

/**
 * @brief Aggregated amplitude summary for one horizontal waveform bucket.
 * @ingroup kanariv_dsp_waveform
 */
struct WaveformBucket {
    float min{0.0f}; ///< Minimum sample value in bucket.
    float max{0.0f}; ///< Maximum sample value in bucket.
    float rms{0.0f}; ///< Root-mean-square energy in bucket.
};

/**
 * @brief Complete overview waveform computed from a decoded track.
 * @ingroup kanariv_dsp_waveform
 */
struct WaveformOverview {
    std::vector<WaveformBucket> buckets;
    std::uint64_t totalFrames{0};
    float globalPeak{0.0f};

    /// Compact `0..255` peak envelope normalized to `globalPeak` (ready for IPC/SQLite/UI).
    [[nodiscard]] KANARIV_API std::vector<std::uint8_t> normalizedPeaks() const;
};

/**
 * @brief Compute a downsampled `WaveformOverview` from interleaved float PCM.
 * @ingroup kanariv_dsp_waveform
 * @param interleaved Interleaved PCM samples.
 * @param channels Channel count (>= 1).
 * @param bucketCount Number of output buckets (>= 1).
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<WaveformOverview>
computeOverview(std::span<const float> interleaved, std::size_t channels, std::size_t bucketCount);

} // namespace kanariv::dsp::waveform
