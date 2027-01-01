#pragma once

/**
 * @file filename_pattern.hpp
 * @brief Token-based tag extraction from filenames and safe filename generation from tags.
 * @ingroup kanariv_media
 *
 * Supported tokens: `%track%`, `%disc%`, `%artist%`, `%album_artist%`, `%album%`,
 * `%title%`, `%year%`, `%genre%`.
 */

#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <optional>
#include <string>
#include <string_view>

namespace kanariv::media {

/**
 * @brief Tag fields extracted from a filename stem using a pattern template.
 * @ingroup kanariv_media
 */
struct ParsedFilenameTags {
    std::optional<std::string> title{};
    std::optional<std::string> artist{};
    std::optional<std::string> album_artist{};
    std::optional<std::string> album{};
    std::optional<std::string> genre{};
    std::optional<int32_t> track_num{};
    std::optional<int32_t> disc_num{};
    std::optional<int32_t> year{};
};

/**
 * @brief Parse tags from a file path's stem (extension stripped) using @p pattern.
 * @details Example pattern: `"%track% - %artist% - %title%"`.
 * @return Extracted tag fields, or `InvalidArg` if pattern is empty or does not match.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<ParsedFilenameTags>
parseTagsFromFilename(std::string_view filePath, std::string_view pattern);

/**
 * @brief Format a sanitized filename stem from @p track metadata using @p pattern.
 * @details Replaces OS-forbidden filename characters (`/\:*?"<>|`) with `_`.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<std::string>
formatFilenameFromTags(const kanariv::types::TrackRow& track, std::string_view pattern);

} // namespace kanariv::media
