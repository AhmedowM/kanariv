/**
 * @file store.cpp
 * @brief Loading and saving the JSON config file.
 * @ingroup kanariv_config
 * @details Lenient, forward-compatible parsing (unknown keys are recorded, not
 * rejected) and an atomic save that never truncates the live file. Canonical
 * paths and the endpoint digest live in `paths.cpp`.
 */

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cstddef>
#include <exception>
#include <expected>
#include <filesystem>
#include <format>
#include <fstream>
#include <iterator>
#include <kanariv/config/config.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/status_format.hpp>
#include <string>
#include <string_view>
#include <system_error>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

#ifdef _WIN32
#include <process.h>
#else
#include <unistd.h>
#endif

#include "config/detail.hpp"

namespace {

using kanariv::types::RepeatMode;
using kanariv::types::ReplayGainMode;

/// Lowercases ASCII text; the config vocabulary is ASCII.
std::string lowerAscii(std::string_view text) {
    std::string out;
    out.reserve(text.size());
    for (const char ch : text)
        out.push_back(static_cast<char>(std::tolower(static_cast<unsigned char>(ch))));
    return out;
}

/// Parses the config spelling of a repeat default (case-insensitive).
/// Unknown text is tolerated and means Off, matching the lenient loader.
RepeatMode parseRepeatDefault(std::string_view text) {
    const std::string lower = lowerAscii(text);
    if (lower == "all")
        return RepeatMode::All;
    if (lower == "one")
        return RepeatMode::One;
    return RepeatMode::Off;
}

/// Canonical (lowercase) config spelling written by saveConfig.
std::string_view repeatDefaultName(RepeatMode mode) noexcept {
    using enum RepeatMode;
    switch (mode) {
    case All:
        return "all";
    case One:
        return "one";
    case Off:
        break;
    }
    return "off";
}

/// Parses the config spelling of a ReplayGain mode (case-insensitive).
/// Unknown text is tolerated and means Off, matching the lenient loader.
ReplayGainMode parseReplayGain(std::string_view text) {
    const std::string lower = lowerAscii(text);
    if (lower == "track")
        return ReplayGainMode::Track;
    if (lower == "album")
        return ReplayGainMode::Album;
    return ReplayGainMode::Off;
}

/// Canonical (lowercase) config spelling written by saveConfig.
std::string_view replayGainName(ReplayGainMode mode) noexcept {
    using enum ReplayGainMode;
    switch (mode) {
    case Track:
        return "track";
    case Album:
        return "album";
    case Off:
        break;
    }
    return "off";
}

kanariv::types::TrackPosition parseQueueActivationPolicy(std::string_view s) noexcept {
    std::string lower = lowerAscii(s);
    if (lower == "saved_position" || lower == "savedposition")
        return kanariv::types::TrackPosition::SavedPosition;
    return kanariv::types::TrackPosition::TrackStart;
}

std::string_view queueActivationPolicyName(kanariv::types::TrackPosition p) noexcept {
    return p == kanariv::types::TrackPosition::SavedPosition ? "saved_position" : "track_start";
}

kanariv::types::PlayingEntryPolicy parsePlayingEntryPolicy(std::string_view s) noexcept {
    using enum kanariv::types::PlayingEntryPolicy;
    std::string lower = lowerAscii(s);
    if (lower == "stop_and_advance" || lower == "stopandadvance")
        return StopAndAdvance;
    if (lower == "stop")
        return Stop;
    if (lower == "reject")
        return Reject;
    return FinishCurrent;
}

std::string_view playingEntryPolicyName(kanariv::types::PlayingEntryPolicy p) noexcept {
    using enum kanariv::types::PlayingEntryPolicy;
    switch (p) {
    case StopAndAdvance:
        return "stop_and_advance";
    case Stop:
        return "stop";
    case Reject:
        return "reject";
    case FinishCurrent:
    default:
        return "finish_current";
    }
}

kanariv::types::ShuffleMode parseShuffleMode(std::string_view s) noexcept {
    using enum kanariv::types::ShuffleMode;
    std::string lower = lowerAscii(s);
    if (lower == "all")
        return All;
    if (lower == "next_cycle" || lower == "nextcycle")
        return NextCycle;
    return Upcoming;
}

std::string_view shuffleModeName(kanariv::types::ShuffleMode m) noexcept {
    using enum kanariv::types::ShuffleMode;
    switch (m) {
    case All:
        return "all";
    case NextCycle:
        return "next_cycle";
    case Upcoming:
    default:
        return "upcoming";
    }
}

kanariv::types::ShuffleCyclePolicy parseShuffleCyclePolicy(std::string_view s) noexcept {
    std::string lower = lowerAscii(s);
    if (lower == "reuse" || lower == "keep_order" || lower == "keeporder")
        return kanariv::types::ShuffleCyclePolicy::Reuse;
    return kanariv::types::ShuffleCyclePolicy::Reshuffle;
}

std::string_view shuffleCyclePolicyName(kanariv::types::ShuffleCyclePolicy p) noexcept {
    return p == kanariv::types::ShuffleCyclePolicy::Reuse ? "reuse" : "reshuffle";
}

/// Every key loadConfig understands, including the legacy spellings.
/// Anything else is reported through Config::unknownKeys.
constexpr std::string_view knownConfigKeys[] = {
    "dbPath",                "configPath",         "device",
    "deviceName",            "logLevel",           "socketPath",
    "autoResumeOnPlay",      "clearStopsPlayback", "repeatDefault",
    "autostart",             "replayGain",         "fadeInMs",
    "fadeOutMs",             "interTrackGapMs",    "crossfadeMs",
    "gaplessMs",             "sleepFadeOutSec",    "excludedFolders",     "minTrackDurationSec",
    "autoResumeMinDurationSec", "historyThresholdPct", "historyThresholdSecs",
    "queueActivationPolicy", "playingEntryPolicy", "shuffleMode",
    "shuffleCyclePolicy",    "eqEnabled",          "limiterEnabled",
    "eqPreampDb",            "eqBands",            "balance",
    "mono",                  "crossfeedPreset",    "db_path",
    "log_level",
};

/// Maps filesystem failures to the public status codes.
kanariv::utils::StatusCode statusForFsError(const std::error_code& ec) noexcept {
    if (ec == std::errc::no_space_on_device)
        return kanariv::utils::StatusCode::NoSpace;
    return kanariv::utils::StatusCode::Io;
}

} // namespace

namespace kanariv::config::detail {

kanariv::utils::Expected<std::string> readFileString(const std::filesystem::path& p) {
    std::ifstream in(p);
    if (!in) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "cannot open config")};
    }
    std::string content((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    return content;
}

} // namespace kanariv::config::detail

namespace kanariv::config {

using kanariv::utils::Json;

kanariv::utils::Expected<Config> loadConfig(const std::filesystem::path& path) {
    Config cfg{};
    cfg.dbPath = detail::defaultDbPath();
    cfg.configPath = path.empty() ? detail::defaultConfigPath() : path;
    cfg.device = "auto";
    cfg.logLevel = 2;

    std::filesystem::path cfgFile = cfg.configPath;
    std::error_code ec;
    if (path.empty() && !std::filesystem::exists(cfgFile, ec)) {
        // Older Windows installs kept the config next to $HOME/.config.
        // Keep reading it (and keep writing there) rather than silently
        // starting from defaults; fresh installs use the new default path.
        auto legacy = detail::legacyConfigPath();
        if (!legacy.empty()) {
            std::error_code legacyEc;
            if (std::filesystem::exists(legacy, legacyEc)) {
                cfg.configPath = legacy;
                cfgFile = legacy;
            }
        }
    }
    if (!std::filesystem::exists(cfgFile, ec)) {
        // no config file -> return defaults
        return cfg;
    }

    auto fileRes = detail::readFileString(cfgFile);
    if (!fileRes)
        return std::unexpected{fileRes.error()};
    std::string content = std::move(*fileRes);
    if (content.empty()) {
        return cfg;
    }
    try {
        const Json j = Json::parse(content);
        if (!j.isObject()) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt,
                                                             "config is not a JSON object")};
        }
        if (j.contains("dbPath") && j["dbPath"].isString()) {
            std::string s = j["dbPath"].getOrThrow<std::string>();
            if (!s.empty())
                cfg.dbPath = kanariv::utils::detail::pathFromUtf8(s);
        }
        if (j.contains("configPath") && j["configPath"].isString()) {
            // ignore - already set
        }
        if (j.contains("device") && j["device"].isString()) {
            cfg.device = j["device"].getOrThrow<std::string>();
        }
        if (j.contains("deviceName") && j["deviceName"].isString()) {
            cfg.deviceName = j["deviceName"].getOrThrow<std::string>();
        }
        if (j.contains("logLevel") && j["logLevel"].isInteger()) {
            // Clamp instead of rejecting: 9 must not silence logging.
            cfg.logLevel =
                std::to_underlying(kanariv::utils::clampLogLevel(j["logLevel"].getOrThrow<int>()));
        } else if (j.contains("logLevel") && j["logLevel"].isString()) {
            // Tolerate hand-written names ("info"); canonical form is numeric.
            if (auto lvl =
                    kanariv::utils::parseLogLevelValue(j["logLevel"].getOrThrow<std::string>()))
                cfg.logLevel = std::to_underlying(*lvl);
        }
        if (j.contains("socketPath") && j["socketPath"].isString()) {
            std::string s = j["socketPath"].getOrThrow<std::string>();
            if (!s.empty())
                cfg.socketPath = s;
        }
        if (j.contains("autoResumeOnPlay") && j["autoResumeOnPlay"].isBoolean()) {
            cfg.autoResumeOnPlay = j["autoResumeOnPlay"].getOrThrow<bool>();
        }
        if (j.contains("clearStopsPlayback") && j["clearStopsPlayback"].isBoolean()) {
            cfg.clearStopsPlayback = j["clearStopsPlayback"].getOrThrow<bool>();
        }
        if (j.contains("repeatDefault") && j["repeatDefault"].isString()) {
            cfg.repeatDefault = parseRepeatDefault(j["repeatDefault"].getOrThrow<std::string>());
        }
        if (j.contains("autostart") && j["autostart"].isBoolean()) {
            cfg.autostart = j["autostart"].getOrThrow<bool>();
        }
        if (j.contains("replayGain") && j["replayGain"].isString()) {
            cfg.replayGain = parseReplayGain(j["replayGain"].getOrThrow<std::string>());
        }
        if (j.contains("fadeInMs") && j["fadeInMs"].isInteger()) {
            cfg.fadeInMs = j["fadeInMs"].getOrThrow<int>();
        }
        if (j.contains("fadeOutMs") && j["fadeOutMs"].isInteger()) {
            cfg.fadeOutMs = j["fadeOutMs"].getOrThrow<int>();
        }
        if (j.contains("interTrackGapMs") && j["interTrackGapMs"].isInteger()) {
            cfg.interTrackGapMs = j["interTrackGapMs"].getOrThrow<int>();
        }
        if (j.contains("crossfadeMs") && j["crossfadeMs"].isInteger()) {
            cfg.crossfadeMs = j["crossfadeMs"].getOrThrow<int>();
        } else if (cfg.interTrackGapMs > 0) {
            // Legacy meaning: before the split, interTrackGapMs configured the
            // crossfade overlap. A config without crossfadeMs keeps the
            // audible behaviour it had; the key now means real silence.
            cfg.crossfadeMs = cfg.interTrackGapMs;
            cfg.interTrackGapMs = 0;
        }
        if (j.contains("gaplessMs") && j["gaplessMs"].isInteger()) {
            cfg.gaplessMs = std::clamp(j["gaplessMs"].getOrThrow<int>(), 0, 2000);
        }
        if (j.contains("sleepFadeOutSec") && j["sleepFadeOutSec"].isInteger()) {
            cfg.sleepFadeOutSec = std::clamp(j["sleepFadeOutSec"].getOrThrow<int>(), 0, 120);
        }
        if (j.contains("excludedFolders") && j["excludedFolders"].isArray()) {
            cfg.excludedFolders.clear();
            const auto arr = j["excludedFolders"];
            for (std::size_t i = 0, n = arr.size(); i < n; ++i) {
                if (auto e = arr.at(i); e && e->isString())
                    cfg.excludedFolders.push_back(e->getOrThrow<std::string>());
            }
        }
        if (j.contains("minTrackDurationSec") && j["minTrackDurationSec"].isInteger()) {
            cfg.minTrackDurationSec =
                std::clamp(j["minTrackDurationSec"].getOrThrow<int>(), 0, 3600);
        }
        if (j.contains("autoResumeMinDurationSec") && j["autoResumeMinDurationSec"].isInteger()) {
            cfg.autoResumeMinDurationSec =
                std::clamp(j["autoResumeMinDurationSec"].getOrThrow<int>(), 0, 86400);
        }
        if (j.contains("historyThresholdPct") && j["historyThresholdPct"].isInteger()) {
            cfg.historyThresholdPct =
                std::clamp(j["historyThresholdPct"].getOrThrow<int>(), 1, 100);
        }
        if (j.contains("historyThresholdSecs") && j["historyThresholdSecs"].isInteger()) {
            cfg.historyThresholdSecs =
                std::clamp(j["historyThresholdSecs"].getOrThrow<int>(), 1, 3600);
        }
        if (j.contains("queueActivationPolicy") && j["queueActivationPolicy"].isString()) {
            cfg.queueActivationPolicy =
                parseQueueActivationPolicy(j["queueActivationPolicy"].getOrThrow<std::string>());
        }
        if (j.contains("playingEntryPolicy") && j["playingEntryPolicy"].isString()) {
            cfg.playingEntryPolicy =
                parsePlayingEntryPolicy(j["playingEntryPolicy"].getOrThrow<std::string>());
        }
        if (j.contains("shuffleMode") && j["shuffleMode"].isString()) {
            cfg.shuffleMode = parseShuffleMode(j["shuffleMode"].getOrThrow<std::string>());
        }
        if (j.contains("shuffleCyclePolicy") && j["shuffleCyclePolicy"].isString()) {
            cfg.shuffleCyclePolicy =
                parseShuffleCyclePolicy(j["shuffleCyclePolicy"].getOrThrow<std::string>());
        }
        if (j.contains("eqEnabled") && j["eqEnabled"].isBoolean())
            cfg.eqEnabled = j["eqEnabled"].getOrThrow<bool>();
        if (j.contains("limiterEnabled") && j["limiterEnabled"].isBoolean())
            cfg.limiterEnabled = j["limiterEnabled"].getOrThrow<bool>();
        if (j.contains("eqPreampDb") && j["eqPreampDb"].isNumber())
            cfg.eqPreampDb = std::clamp(j["eqPreampDb"].getOrThrow<double>(), -36.0, 24.0);
        if (j.contains("eqBands") && j["eqBands"].isArray()) {
            const auto arr = j["eqBands"];
            const std::size_t n = std::min<std::size_t>(arr.size(), cfg.eqBands.size());
            for (std::size_t i = 0; i < n; ++i) {
                if (auto e = arr.at(i); e && e->isNumber())
                    cfg.eqBands[i] = std::clamp(e->getOrThrow<double>(), -24.0, 24.0);
            }
        }
        if (j.contains("balance") && j["balance"].isNumber())
            cfg.balance = std::clamp(static_cast<float>(j["balance"].getOrThrow<double>()), -1.0f,
                                     1.0f);
        if (j.contains("mono") && j["mono"].isBoolean())
            cfg.mono = j["mono"].getOrThrow<bool>();
        if (j.contains("crossfeedPreset") && j["crossfeedPreset"].isInteger())
            cfg.crossfeedPreset = std::clamp(j["crossfeedPreset"].getOrThrow<int>(), 0, 3);
        // legacy keys: db_path, log_level (applied only when modern keys are absent)
        if (!j.contains("dbPath") && j.contains("db_path") && j["db_path"].isString()) {
            std::string s = j["db_path"].getOrThrow<std::string>();
            if (!s.empty())
                cfg.dbPath = kanariv::utils::detail::pathFromUtf8(s);
        }
        if (!j.contains("logLevel") && j.contains("log_level") && j["log_level"].isInteger()) {
            cfg.logLevel =
                std::to_underlying(kanariv::utils::clampLogLevel(j["log_level"].getOrThrow<int>()));
        } else if (!j.contains("logLevel") && j.contains("log_level") &&
                   j["log_level"].isString()) {
            if (auto lvl =
                    kanariv::utils::parseLogLevelValue(j["log_level"].getOrThrow<std::string>()))
                cfg.logLevel = std::to_underlying(*lvl);
        }
        // Unknown keys are a typo signal, not an error: keep loading, but record
        // them so an owner with a logger (the daemon) can warn at startup.
        for (std::size_t i = 0, n = j.size(); i < n; ++i) {
            auto key = j.keyAt(i);
            if (!key)
                continue;
            if (std::find(std::begin(knownConfigKeys), std::end(knownConfigKeys), *key) ==
                std::end(knownConfigKeys))
                cfg.unknownKeys.push_back(std::move(*key));
        }
    } catch (const std::exception& e) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt, e.what())};
    }
    return cfg;
}

namespace detail {

kanariv::utils::Expected<void> writeFileAtomic(const std::filesystem::path& target,
                                               std::string_view payload) {
    namespace fs = std::filesystem;
    static std::atomic<std::uint64_t> seq{0};
    fs::path tmp{};
    try {
        const fs::path dir = target.parent_path();
        if (!dir.empty()) {
            std::error_code ec;
            fs::create_directories(dir, ec);
            if (ec) {
                return std::unexpected{kanariv::utils::makeError(
                    statusForFsError(ec), "cannot create config directory '" +
                                              kanariv::utils::detail::pathToUtf8(dir) +
                                              "': " + ec.message())};
            }
        }
#ifdef _WIN32
        const unsigned long pid = static_cast<unsigned long>(_getpid());
#else
        const unsigned long pid = static_cast<unsigned long>(::getpid());
#endif
        const std::uint64_t id = seq.fetch_add(1, std::memory_order_relaxed);
        tmp = target;
        tmp += std::format(".tmp.{}.{}", pid, id);
        {
            std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
            if (!out) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::Io,
                    "cannot write config '" + kanariv::utils::detail::pathToUtf8(tmp) + "'")};
            }
            out.write(payload.data(), static_cast<std::streamsize>(payload.size()));
            out.flush();
            if (!out.good()) {
                out.close();
                std::error_code rmEc;
                fs::remove(tmp, rmEc);
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::Io,
                    "cannot write config '" + kanariv::utils::detail::pathToUtf8(tmp) + "'")};
            }
            out.close();
            if (out.fail()) {
                std::error_code rmEc;
                fs::remove(tmp, rmEc);
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::Io,
                    "cannot close config '" + kanariv::utils::detail::pathToUtf8(tmp) + "'")};
            }
        }

        std::error_code renameEc;
        fs::rename(tmp, target, renameEc);
        if (renameEc) {
            std::error_code copyEc;
            fs::copy_file(tmp, target, fs::copy_options::overwrite_existing, copyEc);
            std::error_code rmEc;
            fs::remove(tmp, rmEc);
            if (copyEc) {
                return std::unexpected{kanariv::utils::makeError(
                    statusForFsError(copyEc),
                    "cannot replace config '" + kanariv::utils::detail::pathToUtf8(target) +
                        "': " + renameEc.message() + " (copy fallback: " + copyEc.message() + ")")};
            }
        }
        return {};
    } catch (const std::exception& e) {
        std::error_code rmEc;
        if (!tmp.empty())
            fs::remove(tmp, rmEc);
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt, e.what())};
    }
}

} // namespace detail

kanariv::utils::Expected<void> saveConfig(const Config& cfg) {
    try {
        Json j;
        j["dbPath"] = kanariv::utils::detail::pathToUtf8(cfg.dbPath);
        j["device"] = cfg.device;
        j["deviceName"] = cfg.deviceName;
        j["logLevel"] = cfg.logLevel;
        j["autoResumeOnPlay"] = cfg.autoResumeOnPlay;
        j["clearStopsPlayback"] = cfg.clearStopsPlayback;
        j["repeatDefault"] = repeatDefaultName(cfg.repeatDefault);
        j["autostart"] = cfg.autostart;
        j["replayGain"] = replayGainName(cfg.replayGain);
        j["fadeInMs"] = cfg.fadeInMs;
        j["fadeOutMs"] = cfg.fadeOutMs;
        j["interTrackGapMs"] = cfg.interTrackGapMs;
        j["crossfadeMs"] = cfg.crossfadeMs;
        j["gaplessMs"] = cfg.gaplessMs;
        j["sleepFadeOutSec"] = cfg.sleepFadeOutSec;
        j["excludedFolders"] = kanariv::utils::Json::array();
        for (const auto& f : cfg.excludedFolders) {
            kanariv::utils::Json jf;
            jf = f;
            j["excludedFolders"].push_back(jf);
        }
        j["minTrackDurationSec"] = cfg.minTrackDurationSec;
        j["autoResumeMinDurationSec"] = cfg.autoResumeMinDurationSec;
        j["historyThresholdPct"] = cfg.historyThresholdPct;
        j["historyThresholdSecs"] = cfg.historyThresholdSecs;
        j["queueActivationPolicy"] = queueActivationPolicyName(cfg.queueActivationPolicy);
        j["playingEntryPolicy"] = playingEntryPolicyName(cfg.playingEntryPolicy);
        j["shuffleMode"] = shuffleModeName(cfg.shuffleMode);
        j["shuffleCyclePolicy"] = shuffleCyclePolicyName(cfg.shuffleCyclePolicy);
        j["eqEnabled"] = cfg.eqEnabled;
        j["limiterEnabled"] = cfg.limiterEnabled;
        j["eqPreampDb"] = cfg.eqPreampDb;
        j["eqBands"] = kanariv::utils::Json::array();
        for (const double g : cfg.eqBands) {
            kanariv::utils::Json jg;
            jg = g;
            j["eqBands"].push_back(jg);
        }
        j["balance"] = static_cast<double>(cfg.balance);
        j["mono"] = cfg.mono;
        j["crossfeedPreset"] = cfg.crossfeedPreset;
        if (!cfg.socketPath.empty())
            j["socketPath"] = cfg.socketPath;
        return detail::writeFileAtomic(cfg.configPath, j.dump(2));
    } catch (const std::exception& e) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt, e.what())};
    }
}

} // namespace kanariv::config
