#pragma once

/**
 * @file lrc.hpp
 * @brief Canonical LRC synced lyrics parser shared across C++ SDK and all frontends.
 * @ingroup kanariv_utils
 */

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <kanariv/types/result.hpp>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::utils {

namespace detail {

inline std::string_view trimView(std::string_view s) noexcept {
    while (!s.empty() && std::isspace(static_cast<unsigned char>(s.front())))
        s.remove_prefix(1);
    while (!s.empty() && std::isspace(static_cast<unsigned char>(s.back())))
        s.remove_suffix(1);
    return s;
}

inline bool isMetadataTag(std::string_view tag) noexcept {
    // Matches [ar:...], [ti:...], [al:...], [by:...], [offset:...], [length:...], [re:...], [ve:...]
    const auto colon = tag.find(':');
    if (colon == std::string_view::npos || colon == 0)
        return false;
    std::string key;
    key.reserve(colon);
    for (std::size_t i = 0; i < colon; ++i)
        key.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(tag[i]))));
    return key == "ar" || key == "ti" || key == "al" || key == "by" || key == "offset" ||
           key == "length" || key == "re" || key == "ve";
}

inline std::optional<int64_t> parseTimestampMs(std::string_view tag) noexcept {
    const auto colon = tag.find(':');
    if (colon == std::string_view::npos || colon == 0 || colon + 1 >= tag.size())
        return std::nullopt;
    int64_t minutes = 0;
    for (std::size_t i = 0; i < colon; ++i) {
        if (!std::isdigit(static_cast<unsigned char>(tag[i])))
            return std::nullopt;
        minutes = minutes * 10 + (tag[i] - '0');
    }
    const std::string_view secPart = tag.substr(colon + 1);
    const auto dot = secPart.find_first_of(".:");
    const std::string_view wholeStr = (dot == std::string_view::npos) ? secPart : secPart.substr(0, dot);
    if (wholeStr.empty())
        return std::nullopt;
    int64_t seconds = 0;
    for (char c : wholeStr) {
        if (!std::isdigit(static_cast<unsigned char>(c)))
            return std::nullopt;
        seconds = seconds * 10 + (c - '0');
    }
    int64_t millis = 0;
    if (dot != std::string_view::npos) {
        const std::string_view fracStr = secPart.substr(dot + 1);
        if (fracStr.empty() || fracStr.size() > 3)
            return std::nullopt;
        int64_t f = 0;
        for (char c : fracStr) {
            if (!std::isdigit(static_cast<unsigned char>(c)))
                return std::nullopt;
            f = f * 10 + (c - '0');
        }
        if (fracStr.size() == 1)
            millis = f * 100;
        else if (fracStr.size() == 2)
            millis = f * 10;
        else
            millis = f;
    }
    return minutes * 60'000 + seconds * 1'000 + millis;
}

} // namespace detail

/**
 * @brief Parses raw LRC or plain-text lyrics into structured [LyricLine] entries.
 *
 * Supports `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, and multi-timestamp lines such as
 * `[01:00.00][00:10.00]Chorus`. Standard LRC metadata headers (`[ar:]`, `[ti:]`, etc.)
 * are skipped; timestamped lines are sorted chronologically while preserving order.
 */
inline std::vector<kanariv::ipc::LyricLine> parseLrcLines(std::string_view raw) {
    std::vector<kanariv::ipc::LyricLine> timed;
    std::vector<kanariv::ipc::LyricLine> plain;

    std::size_t pos = 0;
    while (pos <= raw.size()) {
        const auto nl = raw.find('\n', pos);
        std::string_view line = (nl == std::string_view::npos) ? raw.substr(pos) : raw.substr(pos, nl - pos);
        pos = (nl == std::string_view::npos) ? raw.size() + 1 : nl + 1;
        line = detail::trimView(line);
        if (line.empty())
            continue;

        // Extract leading [mm:ss...] tags
        std::vector<int64_t> times;
        std::size_t cursor = 0;
        bool skippedMeta = false;
        while (cursor < line.size() && line[cursor] == '[') {
            const auto close = line.find(']', cursor + 1);
            if (close == std::string_view::npos)
                break;
            const std::string_view inside = line.substr(cursor + 1, close - cursor - 1);
            if (auto ms = detail::parseTimestampMs(inside)) {
                times.push_back(*ms);
                cursor = close + 1;
            } else if (times.empty() && detail::isMetadataTag(inside) && close + 1 == line.size()) {
                skippedMeta = true;
                break;
            } else {
                break;
            }
        }
        if (skippedMeta)
            continue;

        if (!times.empty()) {
            const std::string_view body = detail::trimView(line.substr(cursor));
            if (body.empty())
                continue;
            for (int64_t ms : times) {
                timed.push_back(kanariv::ipc::LyricLine{ms, std::string{body}});
            }
        } else {
            plain.push_back(kanariv::ipc::LyricLine{std::nullopt, std::string{line}});
        }
    }

    std::stable_sort(timed.begin(), timed.end(), [](const auto& a, const auto& b) {
        return a.time_ms.value_or(0) < b.time_ms.value_or(0);
    });

    std::vector<kanariv::ipc::LyricLine> out;
    out.reserve(timed.size() + plain.size());
    for (auto& l : timed)
        out.push_back(std::move(l));
    for (auto& l : plain)
        out.push_back(std::move(l));
    return out;
}

} // namespace kanariv::utils
