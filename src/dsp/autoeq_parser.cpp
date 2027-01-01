#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <kanariv/dsp/autoeq_parser.hpp>
#include <kanariv/utils/error.hpp>
#include <optional>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::dsp::eq {

namespace {

using kanariv::utils::Error;
using kanariv::utils::StatusCode;

std::string_view trim(std::string_view sv) noexcept {
    while (!sv.empty() && std::isspace(static_cast<unsigned char>(sv.front())))
        sv.remove_prefix(1);
    while (!sv.empty() && std::isspace(static_cast<unsigned char>(sv.back())))
        sv.remove_suffix(1);
    return sv;
}

std::string toUpper(std::string_view sv) {
    std::string out(sv);
    for (char& c : out)
        c = static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
    return out;
}

std::optional<double> parseDouble(std::string_view sv) noexcept {
    sv = trim(sv);
    if (sv.empty() || sv.size() >= 64)
        return std::nullopt;
    char buf[64];
    for (std::size_t i = 0; i < sv.size(); ++i)
        buf[i] = sv[i];
    buf[sv.size()] = '\0';
    char* endPtr = nullptr;
    const double val = std::strtod(buf, &endPtr);
    if (endPtr != buf + sv.size() || !std::isfinite(val))
        return std::nullopt;
    return val;
}

std::optional<BiquadType> parseFilterType(std::string_view token) {
    const std::string up = toUpper(token);
    if (up == "PK" || up == "PEAKING")
        return BiquadType::Peaking;
    if (up == "LSC" || up == "LS" || up == "LOWSHELF")
        return BiquadType::LowShelf;
    if (up == "HSC" || up == "HS" || up == "HIGHSHELF")
        return BiquadType::HighShelf;
    if (up == "LP" || up == "LOWPASS")
        return BiquadType::LowPass;
    if (up == "HP" || up == "HIGHPASS")
        return BiquadType::HighPass;
    if (up == "NO" || up == "NOTCH")
        return BiquadType::Notch;
    if (up == "BP" || up == "BANDPASS")
        return BiquadType::BandPass;
    return std::nullopt;
}

std::vector<std::string_view> splitWhitespace(std::string_view line) {
    std::vector<std::string_view> tokens;
    std::size_t i = 0;
    while (i < line.size()) {
        while (i < line.size() && std::isspace(static_cast<unsigned char>(line[i])))
            ++i;
        if (i >= line.size())
            break;
        std::size_t start = i;
        while (i < line.size() && !std::isspace(static_cast<unsigned char>(line[i])))
            ++i;
        tokens.push_back(line.substr(start, i - start));
    }
    return tokens;
}

} // namespace

kanariv::utils::Expected<AutoEqProfile> parseAutoEqText(std::string_view text,
                                                        std::string_view defaultName) {
    AutoEqProfile profile;
    profile.name = defaultName.empty() ? std::string("AutoEQ") : std::string(defaultName);

    std::size_t pos = 0;
    while (pos < text.size()) {
        std::size_t eol = text.find('\n', pos);
        if (eol == std::string_view::npos)
            eol = text.size();
        std::string_view line = text.substr(pos, eol - pos);
        pos = (eol < text.size()) ? eol + 1 : text.size();

        if (!line.empty() && line.back() == '\r')
            line.remove_suffix(1);
        line = trim(line);
        if (line.empty() || line.front() == '#')
            continue;

        const std::string upLine = toUpper(line);
        if (upLine.rfind("PREAMP:", 0) == 0) {
            auto rest = trim(line.substr(7));
            auto tokens = splitWhitespace(rest);
            if (!tokens.empty()) {
                if (auto v = parseDouble(tokens[0])) {
                    profile.preampDb = std::clamp(*v, -36.0, 24.0);
                }
            }
            continue;
        }

        if (upLine.rfind("FILTER", 0) == 0) {
            const auto colon = line.find(':');
            if (colon == std::string_view::npos)
                continue;
            auto tokens = splitWhitespace(line.substr(colon + 1));
            if (tokens.size() < 2)
                continue;

            const std::string stateUp = toUpper(tokens[0]);
            bool enabled = true;
            if (stateUp == "ON") {
                enabled = true;
            } else if (stateUp == "OFF") {
                enabled = false;
            } else {
                continue;
            }

            auto ftype = parseFilterType(tokens[1]);
            if (!ftype.has_value())
                continue;

            std::optional<double> freqHz;
            double gainDb = 0.0;
            double q = 0.7071067811865476;

            for (std::size_t i = 2; i + 1 < tokens.size(); ++i) {
                const std::string keyUp = toUpper(tokens[i]);
                if (keyUp == "FC") {
                    if (auto v = parseDouble(tokens[i + 1]))
                        freqHz = std::clamp(*v, 10.0, 24000.0);
                } else if (keyUp == "GAIN") {
                    if (auto v = parseDouble(tokens[i + 1]))
                        gainDb = std::clamp(*v, -24.0, 24.0);
                } else if (keyUp == "Q") {
                    if (auto v = parseDouble(tokens[i + 1]))
                        q = std::clamp(*v, 0.05, 30.0);
                }
            }

            if (!freqHz.has_value())
                continue;

            EqBand band;
            band.enabled = enabled;
            band.params.type = *ftype;
            band.params.frequencyHz = *freqHz;
            band.params.gainDb = gainDb;
            band.params.q = q;
            profile.bands.push_back(band);
        }
    }

    if (profile.bands.empty()) {
        return std::unexpected(
            Error{StatusCode::InvalidArg, "no valid AutoEQ filter lines found"});
    }
    return profile;
}

} // namespace kanariv::dsp::eq
