#include <algorithm>
#include <cctype>
#include <cstdlib>
#include <kanariv/media/lrc_parser.hpp>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::media {

namespace {

// Parses "mm:ss.xx" or "mm:ss.xxx" or "mm:ss" into milliseconds; returns -1 on error.
int64_t parseLrcTimeMs(std::string_view ts) noexcept {
    const std::size_t colon = ts.find(':');
    if (colon == std::string_view::npos || colon == 0)
        return -1;
    for (std::size_t i = 0; i < colon; ++i)
        if (!std::isdigit(static_cast<unsigned char>(ts[i])))
            return -1;
    const int mins = std::atoi(std::string(ts.substr(0, colon)).c_str());
    const std::string_view secPart = ts.substr(colon + 1);
    const std::size_t dot = secPart.find('.');
    const std::string_view secStr = (dot == std::string_view::npos) ? secPart : secPart.substr(0, dot);
    if (secStr.empty())
        return -1;
    for (char c : secStr)
        if (!std::isdigit(static_cast<unsigned char>(c)))
            return -1;
    const int secs = std::atoi(std::string(secStr).c_str());
    int ms = 0;
    if (dot != std::string_view::npos) {
        const std::string_view frac = secPart.substr(dot + 1);
        if (!frac.empty()) {
            for (char c : frac)
                if (!std::isdigit(static_cast<unsigned char>(c)))
                    return -1;
            const int v = std::atoi(std::string(frac.substr(0, 3)).c_str());
            if (frac.size() == 1)
                ms = v * 100;
            else if (frac.size() == 2)
                ms = v * 10;
            else
                ms = v;
        }
    }
    if (mins < 0 || secs < 0 || secs >= 60)
        return -1;
    return static_cast<int64_t>(mins) * 60000LL + static_cast<int64_t>(secs) * 1000LL + ms;
}

void parseEnhancedWords(std::string_view raw, int64_t lineStartMs, std::string& plainOut,
                        std::vector<LrcWord>& wordsOut) {
    plainOut.clear();
    wordsOut.clear();
    std::size_t pos = 0;
    bool hasInlineTags = false;
    int64_t curStart = lineStartMs;
    while (pos < raw.size()) {
        const std::size_t lt = raw.find('<', pos);
        if (lt == std::string_view::npos) {
            const std::string_view tail = raw.substr(pos);
            if (!tail.empty()) {
                plainOut.append(tail);
                if (hasInlineTags)
                    wordsOut.push_back(LrcWord{.start_ms = curStart, .end_ms = 0, .text = std::string(tail)});
            }
            break;
        }
        const std::size_t gt = raw.find('>', lt + 1);
        if (gt == std::string_view::npos) {
            plainOut.append(raw.substr(pos));
            break;
        }
        const int64_t wordMs = parseLrcTimeMs(raw.substr(lt + 1, gt - lt - 1));
        if (wordMs < 0) {
            plainOut.append(raw.substr(pos, gt - pos + 1));
            pos = gt + 1;
            continue;
        }
        if (lt > pos) {
            const std::string_view chunk = raw.substr(pos, lt - pos);
            plainOut.append(chunk);
            wordsOut.push_back(LrcWord{.start_ms = curStart, .end_ms = wordMs, .text = std::string(chunk)});
        }
        hasInlineTags = true;
        curStart = wordMs;
        pos = gt + 1;
    }
    if (!hasInlineTags) {
        wordsOut.clear();
    } else {
        for (std::size_t i = 0; i + 1 < wordsOut.size(); ++i) {
            if (wordsOut[i].end_ms <= 0)
                wordsOut[i].end_ms = wordsOut[i + 1].start_ms;
        }
    }
}

} // namespace

std::vector<LrcLine> parseLrc(std::string_view text) {
    std::vector<LrcLine> lines;
    std::size_t start = 0;
    while (start < text.size()) {
        std::size_t nl = text.find('\n', start);
        if (nl == std::string_view::npos)
            nl = text.size();
        std::string_view line = text.substr(start, nl - start);
        start = (nl < text.size()) ? (nl + 1) : text.size();
        if (!line.empty() && line.back() == '\r')
            line.remove_suffix(1);

        std::vector<int64_t> timestamps;
        std::size_t p = 0;
        while (p < line.size() && line[p] == '[') {
            const std::size_t close = line.find(']', p + 1);
            if (close == std::string_view::npos)
                break;
            const int64_t ms = parseLrcTimeMs(line.substr(p + 1, close - p - 1));
            if (ms < 0)
                break;
            timestamps.push_back(ms);
            p = close + 1;
        }
        if (timestamps.empty())
            continue;
        while (p < line.size() && line[p] == ' ')
            ++p;
        const std::string_view body = line.substr(p);
        for (int64_t ts : timestamps) {
            LrcLine entry{};
            entry.start_ms = ts;
            parseEnhancedWords(body, ts, entry.text, entry.words);
            lines.push_back(std::move(entry));
        }
    }
    std::stable_sort(lines.begin(), lines.end(),
                     [](const LrcLine& a, const LrcLine& b) { return a.start_ms < b.start_ms; });
    return lines;
}

} // namespace kanariv::media
