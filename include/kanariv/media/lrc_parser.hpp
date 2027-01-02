#pragma once

/**
 * @file lrc_parser.hpp
 * @brief Local standard LRC and Enhanced LRC (ELRC) word-by-word synced lyrics parser.
 * @ingroup kanariv_media
 *
 * Parses both classic line-timed LRC (`[00:12.34]Hello world`) and Enhanced LRC
 * inline word timestamps (`[00:12.34]<00:12.34>Hello <00:12.75>world`).
 */

#include <cstdint>
#include <kanariv/fwd.hpp>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::media {

/**
 * @brief Single word/syllable span inside an Enhanced LRC (ELRC) line.
 * @ingroup kanariv_media
 */
struct LrcWord {
    int64_t start_ms{0};
    int64_t end_ms{0};
    std::string text{};
};

/**
 * @brief Single timed lyrics line, optionally carrying ELRC word-level spans.
 * @ingroup kanariv_media
 */
struct LrcLine {
    int64_t start_ms{0};
    std::string text{};
    std::vector<LrcWord> words{};
};

/**
 * @brief Parse standard LRC or Enhanced LRC (ELRC) text into chronologically sorted lines.
 */
[[nodiscard]] KANARIV_API std::vector<LrcLine> parseLrc(std::string_view text);

} // namespace kanariv::media
