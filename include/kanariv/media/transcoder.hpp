#pragma once

/**
 * @file transcoder.hpp
 * @brief Offline audio converter and A-B clip/ringtone exporter.
 * @ingroup kanariv_media
 *
 * Decodes via Kanariv's FFmpeg decoder (`FFmpegDecoder`) over an optional `[start_ms, end_ms]`
 * segment with smooth fade-in/out and writes:
 * - Lossless 16-bit PCM WAV (always available with zero encoder dependencies), and
 * - FLAC / AAC / Opus when the linked FFmpeg includes those encoders/muxers.
 */

#include <cstdint>
#include <filesystem>
#include <functional>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <string>

namespace kanariv::media {

enum class TranscodeFormat : std::uint8_t {
    Wav = 0,
    Flac = 1,
    Aac = 2,
    Opus = 3,
};

struct TranscodeRequest {
    std::filesystem::path input_path{};
    std::filesystem::path output_path{};
    TranscodeFormat format{TranscodeFormat::Wav};
    int32_t bitrate_kbps{192}; ///< Used for AAC / Opus.
    int64_t start_ms{0};       ///< Segment start in ms (0 = track start).
    int64_t end_ms{0};         ///< Segment end in ms (0 = track end).
    int32_t fade_in_ms{0};
    int32_t fade_out_ms{0};
};

struct TranscodeResult {
    std::filesystem::path output_path{};
    int64_t frames_written{0};
    int64_t bytes_written{0};
    uint32_t sample_rate{0};
    uint32_t channels{0};
};

/**
 * @brief Transcode a full audio file or A-B clip segment offline.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<TranscodeResult>
transcodeAudio(const TranscodeRequest& req,
               const std::function<void(double progress01)>& onProgress = {});

} // namespace kanariv::media
