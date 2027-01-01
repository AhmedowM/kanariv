#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <filesystem>
#include <kanariv/media/filename_pattern.hpp>
#include <kanariv/utils/error.hpp>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::media {

namespace {

using kanariv::utils::makeError;
using kanariv::utils::StatusCode;

struct PatternPart {
    bool isToken{false};
    std::string text;
};

std::string_view trimSv(std::string_view sv) noexcept {
    while (!sv.empty() && std::isspace(static_cast<unsigned char>(sv.front())))
        sv.remove_prefix(1);
    while (!sv.empty() && std::isspace(static_cast<unsigned char>(sv.back())))
        sv.remove_suffix(1);
    return sv;
}

bool isKnownToken(std::string_view tok) noexcept {
    return tok == "track" || tok == "disc" || tok == "artist" || tok == "album_artist" ||
           tok == "album" || tok == "title" || tok == "year" || tok == "genre";
}

std::vector<PatternPart> tokenizePattern(std::string_view pattern) {
    std::vector<PatternPart> parts;
    std::size_t i = 0;
    std::string lit;
    while (i < pattern.size()) {
        if (pattern[i] == '%') {
            const std::size_t end = pattern.find('%', i + 1);
            if (end != std::string_view::npos && end > i + 1) {
                const std::string_view tok = pattern.substr(i + 1, end - i - 1);
                if (isKnownToken(tok)) {
                    if (!lit.empty()) {
                        parts.push_back(PatternPart{false, std::move(lit)});
                        lit.clear();
                    }
                    parts.push_back(PatternPart{true, std::string(tok)});
                    i = end + 1;
                    continue;
                }
            }
        }
        lit.push_back(pattern[i]);
        ++i;
    }
    if (!lit.empty())
        parts.push_back(PatternPart{false, std::move(lit)});
    return parts;
}

std::optional<int32_t> parsePositiveInt(std::string_view sv) noexcept {
    sv = trimSv(sv);
    if (sv.empty() || sv.size() >= 16)
        return std::nullopt;
    char buf[16];
    for (std::size_t i = 0; i < sv.size(); ++i) {
        if (!std::isdigit(static_cast<unsigned char>(sv[i])))
            return std::nullopt;
        buf[i] = sv[i];
    }
    buf[sv.size()] = '\0';
    char* endPtr = nullptr;
    const long val = std::strtol(buf, &endPtr, 10);
    if (endPtr != buf + sv.size() || val < 0 || val > 99999)
        return std::nullopt;
    return static_cast<int32_t>(val);
}

std::string sanitizeFilenameComponent(std::string_view raw) {
    std::string out;
    out.reserve(raw.size());
    for (char c : raw) {
        const unsigned char uc = static_cast<unsigned char>(c);
        if (uc < 32 || c == '/' || c == '\\' || c == ':' || c == '*' || c == '?' || c == '"' ||
            c == '<' || c == '>' || c == '|') {
            out.push_back('_');
        } else {
            out.push_back(c);
        }
    }
    // Trim leading/trailing spaces and trailing dots (Windows safety).
    while (!out.empty() && std::isspace(static_cast<unsigned char>(out.front())))
        out.erase(out.begin());
    while (!out.empty() &&
           (std::isspace(static_cast<unsigned char>(out.back())) || out.back() == '.'))
        out.pop_back();
    return out;
}

} // namespace

kanariv::utils::Expected<ParsedFilenameTags>
parseTagsFromFilename(std::string_view filePath, std::string_view pattern) {
    if (pattern.empty())
        return std::unexpected{makeError(StatusCode::InvalidArg, "pattern must not be empty")};

    const auto parts = tokenizePattern(pattern);
    bool hasToken = false;
    for (const auto& p : parts) {
        if (p.isToken) {
            hasToken = true;
            break;
        }
    }
    if (!hasToken)
        return std::unexpected{
            makeError(StatusCode::InvalidArg, "pattern contains no recognized tokens")};

    const std::filesystem::path p(filePath);
    const std::string stem = p.stem().string();
    if (stem.empty())
        return std::unexpected{makeError(StatusCode::InvalidArg, "filename stem is empty")};

    ParsedFilenameTags out{};
    std::size_t pos = 0;
    for (std::size_t idx = 0; idx < parts.size(); ++idx) {
        const auto& part = parts[idx];
        if (!part.isToken) {
            if (stem.compare(pos, part.text.size(), part.text) != 0) {
                return std::unexpected{
                    makeError(StatusCode::InvalidArg, "filename does not match pattern")};
            }
            pos += part.text.size();
            continue;
        }

        // Capture until the next literal delimiter (or end of stem).
        std::size_t nextPos = stem.size();
        if (idx + 1 < parts.size() && !parts[idx + 1].isToken) {
            const std::size_t found = stem.find(parts[idx + 1].text, pos);
            if (found == std::string::npos) {
                return std::unexpected{
                    makeError(StatusCode::InvalidArg, "filename does not match pattern")};
            }
            nextPos = found;
        }
        const std::string_view value = trimSv(std::string_view(stem).substr(pos, nextPos - pos));
        pos = nextPos;

        if (part.text == "title") {
            if (!value.empty())
                out.title = std::string(value);
        } else if (part.text == "artist") {
            if (!value.empty())
                out.artist = std::string(value);
        } else if (part.text == "album_artist") {
            if (!value.empty())
                out.album_artist = std::string(value);
        } else if (part.text == "album") {
            if (!value.empty())
                out.album = std::string(value);
        } else if (part.text == "genre") {
            if (!value.empty())
                out.genre = std::string(value);
        } else if (part.text == "track") {
            if (auto n = parsePositiveInt(value))
                out.track_num = *n;
        } else if (part.text == "disc") {
            if (auto n = parsePositiveInt(value))
                out.disc_num = *n;
        } else if (part.text == "year") {
            if (auto n = parsePositiveInt(value))
                out.year = *n;
        }
    }

    return out;
}

kanariv::utils::Expected<std::string>
formatFilenameFromTags(const kanariv::types::TrackRow& track, std::string_view pattern) {
    if (pattern.empty())
        return std::unexpected{makeError(StatusCode::InvalidArg, "pattern must not be empty")};

    const auto parts = tokenizePattern(pattern);
    std::string out;
    for (const auto& part : parts) {
        if (!part.isToken) {
            out += part.text;
            continue;
        }
        if (part.text == "title") {
            out += track.title;
        } else if (part.text == "artist") {
            out += track.artist;
        } else if (part.text == "album_artist") {
            out += track.album_artist.empty() ? track.artist : track.album_artist;
        } else if (part.text == "album") {
            out += track.album;
        } else if (part.text == "genre") {
            out += track.genre;
        } else if (part.text == "track") {
            if (track.track_num > 0) {
                if (track.track_num < 10)
                    out.push_back('0');
                out += std::to_string(track.track_num);
            }
        } else if (part.text == "disc") {
            if (track.disc_num > 0)
                out += std::to_string(track.disc_num);
        } else if (part.text == "year") {
            if (track.year > 0)
                out += std::to_string(track.year);
        }
    }
    std::string clean = sanitizeFilenameComponent(out);
    if (clean.empty())
        return std::unexpected{
            makeError(StatusCode::InvalidArg, "formatted filename is empty after sanitization")};
    return clean;
}

} // namespace kanariv::media
