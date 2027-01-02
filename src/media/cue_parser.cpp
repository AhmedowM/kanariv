#include <cctype>
#include <cstdlib>
#include <fstream>
#include <kanariv/media/cue_parser.hpp>
#include <kanariv/utils/error.hpp>
#include <sstream>
#include <string>
#include <string_view>

namespace kanariv::media {

namespace {

using kanariv::utils::makeError;
using kanariv::utils::StatusCode;

std::string_view trimSv(std::string_view sv) noexcept {
    while (!sv.empty() && std::isspace(static_cast<unsigned char>(sv.front())))
        sv.remove_prefix(1);
    while (!sv.empty() && std::isspace(static_cast<unsigned char>(sv.back())))
        sv.remove_suffix(1);
    return sv;
}

std::string unquote(std::string_view sv) {
    sv = trimSv(sv);
    if (sv.size() >= 2 && sv.front() == '"' && sv.back() == '"')
        sv = sv.substr(1, sv.size() - 2);
    return std::string(sv);
}

std::string toUpperAscii(std::string_view sv) {
    std::string out(sv);
    for (char& c : out)
        c = static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
    return out;
}

// Parse CUE MM:SS:FF (75 frames/sec CD audio) into milliseconds.
int64_t parseCueTimestampMs(std::string_view ts) noexcept {
    ts = trimSv(ts);
    const std::size_t c1 = ts.find(':');
    if (c1 == std::string_view::npos)
        return -1;
    const std::size_t c2 = ts.find(':', c1 + 1);
    if (c2 == std::string_view::npos)
        return -1;
    const int mins = std::atoi(std::string(ts.substr(0, c1)).c_str());
    const int secs = std::atoi(std::string(ts.substr(c1 + 1, c2 - c1 - 1)).c_str());
    const int frames = std::atoi(std::string(ts.substr(c2 + 1)).c_str());
    if (mins < 0 || secs < 0 || secs >= 60 || frames < 0 || frames >= 75)
        return -1;
    return static_cast<int64_t>(mins) * 60000LL + static_cast<int64_t>(secs) * 1000LL +
           (static_cast<int64_t>(frames) * 1000LL) / 75LL;
}

} // namespace

kanariv::utils::Expected<CueSheet> parseCueText(std::string_view text,
                                                const std::filesystem::path& baseDir) {
    CueSheet sheet{};
    std::string currentFile{};
    bool inTrack = false;
    CueTrack current{};

    auto flushTrack = [&]() {
        if (!inTrack)
            return;
        if (current.performer.empty())
            current.performer = sheet.album_performer;
        sheet.tracks.push_back(std::move(current));
        current = CueTrack{};
        inTrack = false;
    };

    std::size_t start = 0;
    while (start < text.size()) {
        std::size_t nl = text.find('\n', start);
        if (nl == std::string_view::npos)
            nl = text.size();
        std::string_view line = trimSv(text.substr(start, nl - start));
        start = (nl < text.size()) ? (nl + 1) : text.size();
        if (line.empty())
            continue;
        // Strip UTF-8 BOM if present on first line.
        if (line.size() >= 3 && static_cast<unsigned char>(line[0]) == 0xEF &&
            static_cast<unsigned char>(line[1]) == 0xBB &&
            static_cast<unsigned char>(line[2]) == 0xBF) {
            line.remove_prefix(3);
            line = trimSv(line);
        }

        const std::size_t sp = line.find_first_of(" \t");
        const std::string cmd = toUpperAscii(sp == std::string_view::npos ? line : line.substr(0, sp));
        const std::string_view rest = (sp == std::string_view::npos) ? std::string_view{} : trimSv(line.substr(sp + 1));

        if (cmd == "REM") {
            const std::size_t rsp = rest.find_first_of(" \t");
            if (rsp != std::string_view::npos) {
                const std::string sub = toUpperAscii(rest.substr(0, rsp));
                const std::string val = unquote(rest.substr(rsp + 1));
                if (sub == "GENRE")
                    sheet.genre = val;
                else if (sub == "DATE")
                    sheet.year = std::atoi(val.c_str());
            }
        } else if (cmd == "FILE") {
            std::string fileName;
            if (!rest.empty() && rest.front() == '"') {
                const std::size_t q2 = rest.find('"', 1);
                if (q2 != std::string_view::npos)
                    fileName = std::string(rest.substr(1, q2 - 1));
            } else {
                const std::size_t fsp = rest.find_first_of(" \t");
                fileName = std::string(fsp == std::string_view::npos ? rest : rest.substr(0, fsp));
            }
            if (!fileName.empty()) {
                currentFile = baseDir.empty() ? fileName : (baseDir / fileName).string();
            }
        } else if (cmd == "TRACK") {
            flushTrack();
            inTrack = true;
            current = CueTrack{};
            current.track_num = std::atoi(std::string(rest).c_str());
            current.audio_file = currentFile;
        } else if (cmd == "TITLE") {
            if (inTrack)
                current.title = unquote(rest);
            else
                sheet.album_title = unquote(rest);
        } else if (cmd == "PERFORMER") {
            if (inTrack)
                current.performer = unquote(rest);
            else
                sheet.album_performer = unquote(rest);
        } else if (cmd == "INDEX" && inTrack) {
            const std::size_t isp = rest.find_first_of(" \t");
            if (isp != std::string_view::npos) {
                const int idxNum = std::atoi(std::string(rest.substr(0, isp)).c_str());
                if (idxNum == 1) {
                    const int64_t ms = parseCueTimestampMs(rest.substr(isp + 1));
                    if (ms >= 0)
                        current.start_ms = ms;
                }
            }
        }
    }
    flushTrack();

    if (sheet.tracks.empty())
        return std::unexpected{makeError(StatusCode::InvalidArg, "CUE sheet contains no tracks")};

    // Populate end_ms for consecutive tracks sharing the same backing audio file.
    for (std::size_t i = 0; i + 1 < sheet.tracks.size(); ++i) {
        if (sheet.tracks[i].audio_file == sheet.tracks[i + 1].audio_file &&
            sheet.tracks[i + 1].start_ms > sheet.tracks[i].start_ms) {
            sheet.tracks[i].end_ms = sheet.tracks[i + 1].start_ms;
        }
    }
    return sheet;
}

kanariv::utils::Expected<CueSheet> parseCueFile(const std::filesystem::path& cuePath) {
    std::ifstream in(cuePath, std::ios::binary);
    if (!in)
        return std::unexpected{
            makeError(StatusCode::NotFound, "unable to open CUE file: " + cuePath.string())};
    std::ostringstream ss;
    ss << in.rdbuf();
    return parseCueText(ss.str(), cuePath.parent_path());
}

} // namespace kanariv::media
