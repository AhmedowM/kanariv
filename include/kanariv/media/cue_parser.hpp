#pragma once

/**
 * @file cue_parser.hpp
 * @brief CUE sheet (`.cue`) parser producing virtual track ranges (`start_ms`, `end_ms`).
 * @ingroup kanariv_media
 */

#include <cstdint>
#include <filesystem>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::media {

/**
 * @brief Single virtual track entry defined inside a `.cue` sheet.
 * @ingroup kanariv_media
 */
struct CueTrack {
    int32_t track_num{0};
    std::string title{};
    std::string performer{};
    std::string audio_file{};
    int64_t start_ms{0};
    int64_t end_ms{0}; ///< 0 for the final track (extends to EOF of backing audio file).
};

/**
 * @brief Parsed CUE sheet album header and virtual track list.
 * @ingroup kanariv_media
 */
struct CueSheet {
    std::string album_title{};
    std::string album_performer{};
    std::string genre{};
    int32_t year{0};
    std::vector<CueTrack> tracks{};
};

/**
 * @brief Parse `.cue` sheet text directly.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<CueSheet>
parseCueText(std::string_view text, const std::filesystem::path& baseDir = {});

/**
 * @brief Read and parse a `.cue` file from disk, resolving `FILE` entries relative to its folder.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<CueSheet>
parseCueFile(const std::filesystem::path& cuePath);

} // namespace kanariv::media
