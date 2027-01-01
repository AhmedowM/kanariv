#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <expected>
#include <filesystem>
#include <format>
#include <fstream>
#include <ios>
#include <iterator>
#include <kanariv/config/config.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/player/output.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/ring.hpp>
#include <kanariv/utils/status_format.hpp>
#include <optional>
#include <string>
#include <string_view>
#include <system_error>
#include <thread>
#include <utility>
#include <vector>

#include "config/raw.hpp"
#include "service_impl.hpp"
#include "service_paths.hpp"

namespace kanariv::service {

using namespace kanariv::ipc;
using namespace kanariv::config;
using kanariv::ipc::ConfigExport;
using kanariv::ipc::ConfigGet;
using kanariv::ipc::ConfigImport;
using kanariv::ipc::ConfigList;
using kanariv::ipc::ConfigReset;
using kanariv::ipc::ConfigSet;
using kanariv::ipc::DeviceList;
using kanariv::ipc::DeviceSet;
using kanariv::ipc::DeviceTest;
using kanariv::ipc::Shutdown;

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::ConfigGet& cmd) {
    auto p = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    auto vRes = kanariv::config::detail::configGetRaw(p, cmd.key);
    if (!vRes)
        return std::unexpected{vRes.error()};
    return Result{ConfigValue{cmd.key, *vRes}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::ConfigSet& cmd) {
    auto p = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    // logLevel applies live: validate first (garbage is rejected, never
    // stored), canonicalize names to ints on write, then setLevel.
    bool isLevel = (cmd.key == "logLevel" || cmd.key == "log_level");
    kanariv::utils::LogLevel newLevel = kanariv::utils::LogLevel::Info;
    std::string storedValue = cmd.value;
    if (isLevel) {
        auto lvl = kanariv::utils::parseLogLevelValue(cmd.value);
        if (!lvl)
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid logLevel '{}' (expected trace|debug|info|warn|error or 0-4)",
                            cmd.value))};
        newLevel = *lvl;
        storedValue = std::to_string(std::to_underlying(newLevel));
    }
    auto toLower = [](std::string_view s) {
        std::string out;
        out.reserve(s.size());
        for (unsigned char c : s)
            out.push_back(static_cast<char>(std::tolower(c)));
        return out;
    };
    const std::string lowerVal = toLower(cmd.value);
    auto parseBoolValue = [&](std::string_view key,
                              bool& target) -> std::optional<kanariv::utils::Error> {
        if (lowerVal == "true" || lowerVal == "1" || lowerVal == "yes" || lowerVal == "on") {
            target = true;
            storedValue = "true";
            return std::nullopt;
        }
        if (lowerVal == "false" || lowerVal == "0" || lowerVal == "no" || lowerVal == "off") {
            target = false;
            storedValue = "false";
            return std::nullopt;
        }
        return kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg,
            std::format("invalid {} '{}' (expected true|false)", key, cmd.value));
    };
    auto parseMsValue = [&](std::string_view key,
                            int& target) -> std::optional<kanariv::utils::Error> {
        try {
            std::size_t idx = 0;
            const int parsed = std::stoi(cmd.value, &idx);
            if (idx != cmd.value.size() || parsed < 0 || parsed > 30000) {
                return kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg,
                    std::format("invalid {} '{}' (expected integer 0..30000)", key, cmd.value));
            }
            target = parsed;
            storedValue = std::to_string(parsed);
            return std::nullopt;
        } catch (...) {
            return kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid {} '{}' (expected integer 0..30000)", key, cmd.value));
        }
    };
    bool playbackPolicyDirty = false;
    if (cmd.key == "queueActivationPolicy") {
        if (lowerVal == "track_start" || lowerVal == "trackstart") {
            config_.base.queueActivationPolicy = kanariv::types::TrackPosition::TrackStart;
            storedValue = "track_start";
        } else if (lowerVal == "saved_position" || lowerVal == "savedposition") {
            config_.base.queueActivationPolicy = kanariv::types::TrackPosition::SavedPosition;
            storedValue = "saved_position";
        } else {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format(
                    "invalid queueActivationPolicy '{}' (expected track_start|saved_position)",
                    cmd.value))};
        }
    } else if (cmd.key == "playingEntryPolicy") {
        using enum kanariv::types::PlayingEntryPolicy;
        if (lowerVal == "finish_current" || lowerVal == "finishcurrent") {
            config_.base.playingEntryPolicy = FinishCurrent;
            storedValue = "finish_current";
        } else if (lowerVal == "stop_and_advance" || lowerVal == "stopandadvance") {
            config_.base.playingEntryPolicy = StopAndAdvance;
            storedValue = "stop_and_advance";
        } else if (lowerVal == "stop") {
            config_.base.playingEntryPolicy = Stop;
            storedValue = "stop";
        } else if (lowerVal == "reject") {
            config_.base.playingEntryPolicy = Reject;
            storedValue = "reject";
        } else {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid playingEntryPolicy '{}' "
                            "(expected finish_current|stop_and_advance|stop|reject)",
                            cmd.value))};
        }
    } else if (cmd.key == "shuffleMode") {
        using enum kanariv::types::ShuffleMode;
        if (lowerVal == "upcoming") {
            config_.base.shuffleMode = Upcoming;
            storedValue = "upcoming";
        } else if (lowerVal == "all") {
            config_.base.shuffleMode = All;
            storedValue = "all";
        } else if (lowerVal == "next_cycle" || lowerVal == "nextcycle") {
            config_.base.shuffleMode = NextCycle;
            storedValue = "next_cycle";
        } else {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid shuffleMode '{}' (expected upcoming|all|next_cycle)",
                            cmd.value))};
        }
    } else if (cmd.key == "shuffleCyclePolicy") {
        using enum kanariv::types::ShuffleCyclePolicy;
        if (lowerVal == "reshuffle") {
            config_.base.shuffleCyclePolicy = Reshuffle;
            storedValue = "reshuffle";
        } else if (lowerVal == "reuse" || lowerVal == "keep_order" || lowerVal == "keeporder") {
            config_.base.shuffleCyclePolicy = Reuse;
            storedValue = "reuse";
        } else {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid shuffleCyclePolicy '{}' (expected reshuffle|reuse)",
                            cmd.value))};
        }
        if (engine_) {
            (void)engine_->queueManager().setShuffleCyclePolicy(
                engine_->queueManager().activeQueueId(), config_.base.shuffleCyclePolicy);
        }
    } else if (cmd.key == "replayGain") {
        using enum kanariv::types::ReplayGainMode;
        if (lowerVal == "off" || lowerVal == "none") {
            config_.base.replayGain = Off;
            storedValue = "off";
        } else if (lowerVal == "track") {
            config_.base.replayGain = Track;
            storedValue = "track";
        } else if (lowerVal == "album") {
            config_.base.replayGain = Album;
            storedValue = "album";
        } else {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid replayGain '{}' (expected off|track|album)", cmd.value))};
        }
        playbackPolicyDirty = true;
    } else if (cmd.key == "crossfadeMs") {
        if (auto e = parseMsValue(cmd.key, config_.base.crossfadeMs))
            return std::unexpected{*e};
        playbackPolicyDirty = true;
    } else if (cmd.key == "fadeInMs") {
        if (auto e = parseMsValue(cmd.key, config_.base.fadeInMs))
            return std::unexpected{*e};
        playbackPolicyDirty = true;
    } else if (cmd.key == "fadeOutMs") {
        if (auto e = parseMsValue(cmd.key, config_.base.fadeOutMs))
            return std::unexpected{*e};
        playbackPolicyDirty = true;
    } else if (cmd.key == "interTrackGapMs") {
        if (auto e = parseMsValue(cmd.key, config_.base.interTrackGapMs))
            return std::unexpected{*e};
        playbackPolicyDirty = true;
    } else if (cmd.key == "gaplessMs") {
        auto parseRange = [&](int lo, int hi, int& target) -> std::optional<kanariv::utils::Error> {
            try {
                std::size_t idx = 0;
                const int parsed = std::stoi(cmd.value, &idx);
                if (idx != cmd.value.size() || parsed < lo || parsed > hi) {
                    return kanariv::utils::makeError(
                        kanariv::utils::StatusCode::InvalidArg,
                        std::format("invalid {} '{}' (expected integer {}..{})", cmd.key, cmd.value,
                                    lo, hi));
                }
                target = parsed;
                storedValue = std::to_string(parsed);
                return std::nullopt;
            } catch (...) {
                return kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg,
                    std::format("invalid {} '{}' (expected integer {}..{})", cmd.key, cmd.value, lo,
                                hi));
            }
        };
        if (auto e = parseRange(0, 2000, config_.base.gaplessMs))
            return std::unexpected{*e};
        playbackPolicyDirty = true;
    } else if (cmd.key == "historyThresholdPct") {
        try {
            std::size_t idx = 0;
            const int parsed = std::stoi(cmd.value, &idx);
            if (idx != cmd.value.size() || parsed < 1 || parsed > 100) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg,
                    std::format("invalid historyThresholdPct '{}' (expected integer 1..100)",
                                cmd.value))};
            }
            config_.base.historyThresholdPct = parsed;
            storedValue = std::to_string(parsed);
        } catch (...) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid historyThresholdPct '{}' (expected integer 1..100)",
                            cmd.value))};
        }
        playbackPolicyDirty = true;
    } else if (cmd.key == "historyThresholdSecs") {
        try {
            std::size_t idx = 0;
            const int parsed = std::stoi(cmd.value, &idx);
            if (idx != cmd.value.size() || parsed < 1 || parsed > 3600) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg,
                    std::format("invalid historyThresholdSecs '{}' (expected integer 1..3600)",
                                cmd.value))};
            }
            config_.base.historyThresholdSecs = parsed;
            storedValue = std::to_string(parsed);
        } catch (...) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid historyThresholdSecs '{}' (expected integer 1..3600)",
                            cmd.value))};
        }
        playbackPolicyDirty = true;
    } else if (cmd.key == "clearStopsPlayback") {
        if (auto e = parseBoolValue(cmd.key, config_.base.clearStopsPlayback))
            return std::unexpected{*e};
    } else if (cmd.key == "autoResumeOnPlay") {
        if (auto e = parseBoolValue(cmd.key, config_.base.autoResumeOnPlay))
            return std::unexpected{*e};
    } else if (cmd.key == "autostart") {
        if (auto e = parseBoolValue(cmd.key, config_.base.autostart))
            return std::unexpected{*e};
    } else if (cmd.key == "repeatDefault") {
        using enum kanariv::types::RepeatMode;
        if (lowerVal == "off") {
            config_.base.repeatDefault = Off;
            storedValue = "off";
        } else if (lowerVal == "one") {
            config_.base.repeatDefault = One;
            storedValue = "one";
        } else if (lowerVal == "all") {
            config_.base.repeatDefault = All;
            storedValue = "all";
        } else {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                std::format("invalid repeatDefault '{}' (expected off|one|all)", cmd.value))};
        }
    }
    auto sRes = kanariv::config::detail::configSetRaw(p, cmd.key, storedValue);
    if (!sRes)
        return std::unexpected{sRes.error()};
    if (playbackPolicyDirty)
        syncEnginePlaybackPolicy();
    if (isLevel && logger_) {
        logger_->setLevel(newLevel);
        logger_->info("log level set to {}", kanariv::utils::toString(newLevel));
    }
    // Echo the stored value: logLevel names arrive canonicalized to numbers,
    // and a client that only sees "ok" cannot tell a change from a no-op.
    return Result{ConfigValue{cmd.key, storedValue}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::ConfigList&) {
    auto p = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    auto lRes = kanariv::config::detail::configListRaw(p);
    if (!lRes)
        return std::unexpected{lRes.error()};
    ConfigValues cvs{};
    cvs.values.reserve(lRes->size() + 14);
    for (auto& kv : *lRes)
        cvs.values.push_back(ConfigValue{kv.key, kv.value});
    auto ensureDefault = [&](std::string_view key, std::string value) {
        for (const auto& existing : cvs.values) {
            if (existing.key == key)
                return;
        }
        cvs.values.push_back(ConfigValue{std::string{key}, std::move(value)});
    };
    auto repeatStr = [](kanariv::types::RepeatMode m) {
        switch (m) {
        case kanariv::types::RepeatMode::One:
            return std::string{"one"};
        case kanariv::types::RepeatMode::All:
            return std::string{"all"};
        case kanariv::types::RepeatMode::Off:
        default:
            return std::string{"off"};
        }
    };
    auto replayGainStr = [](kanariv::types::ReplayGainMode m) {
        switch (m) {
        case kanariv::types::ReplayGainMode::Track:
            return std::string{"track"};
        case kanariv::types::ReplayGainMode::Album:
            return std::string{"album"};
        case kanariv::types::ReplayGainMode::Off:
        default:
            return std::string{"off"};
        }
    };
    auto activationStr = [](kanariv::types::TrackPosition p) {
        return p == kanariv::types::TrackPosition::SavedPosition ? std::string{"saved_position"}
                                                                 : std::string{"track_start"};
    };
    auto playingPolicyStr = [](kanariv::types::PlayingEntryPolicy p) {
        switch (p) {
        case kanariv::types::PlayingEntryPolicy::StopAndAdvance:
            return std::string{"stop_and_advance"};
        case kanariv::types::PlayingEntryPolicy::Stop:
            return std::string{"stop"};
        case kanariv::types::PlayingEntryPolicy::Reject:
            return std::string{"reject"};
        case kanariv::types::PlayingEntryPolicy::FinishCurrent:
        default:
            return std::string{"finish_current"};
        }
    };
    auto shuffleModeStr = [](kanariv::types::ShuffleMode m) {
        switch (m) {
        case kanariv::types::ShuffleMode::All:
            return std::string{"all"};
        case kanariv::types::ShuffleMode::NextCycle:
            return std::string{"next_cycle"};
        case kanariv::types::ShuffleMode::Upcoming:
        default:
            return std::string{"upcoming"};
        }
    };
    auto cyclePolicyStr = [](kanariv::types::ShuffleCyclePolicy p) {
        return p == kanariv::types::ShuffleCyclePolicy::Reuse ? std::string{"reuse"}
                                                              : std::string{"reshuffle"};
    };
    ensureDefault("device", config_.base.device);
    ensureDefault("logLevel", std::to_string(config_.base.logLevel));
    ensureDefault("autoResumeOnPlay", config_.base.autoResumeOnPlay ? "true" : "false");
    ensureDefault("clearStopsPlayback", config_.base.clearStopsPlayback ? "true" : "false");
    ensureDefault("repeatDefault", repeatStr(config_.base.repeatDefault));
    ensureDefault("autostart", config_.base.autostart ? "true" : "false");
    ensureDefault("replayGain", replayGainStr(config_.base.replayGain));
    ensureDefault("fadeInMs", std::to_string(config_.base.fadeInMs));
    ensureDefault("fadeOutMs", std::to_string(config_.base.fadeOutMs));
    ensureDefault("interTrackGapMs", std::to_string(config_.base.interTrackGapMs));
    ensureDefault("crossfadeMs", std::to_string(config_.base.crossfadeMs));
    ensureDefault("gaplessMs", std::to_string(config_.base.gaplessMs));
    ensureDefault("historyThresholdPct", std::to_string(config_.base.historyThresholdPct));
    ensureDefault("historyThresholdSecs", std::to_string(config_.base.historyThresholdSecs));
    ensureDefault("queueActivationPolicy", activationStr(config_.base.queueActivationPolicy));
    ensureDefault("playingEntryPolicy", playingPolicyStr(config_.base.playingEntryPolicy));
    ensureDefault("shuffleMode", shuffleModeStr(config_.base.shuffleMode));
    ensureDefault("shuffleCyclePolicy", cyclePolicyStr(config_.base.shuffleCyclePolicy));
    return Result{std::move(cvs)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::ConfigExport& cmd) {
    auto src = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    std::filesystem::path dst{cmd.path};
    std::error_code ec;
    if (!std::filesystem::exists(src, ec)) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "config not found")};
    }
    std::filesystem::copy_file(src, dst, std::filesystem::copy_options::overwrite_existing, ec);
    if (ec)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, ec.message())};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::ConfigImport& cmd) {
    std::filesystem::path src{cmd.path};
    auto dst = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    std::error_code ec;
    if (!std::filesystem::exists(src, ec)) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "import path not found")};
    }
    // Validate BEFORE touching the live config: syntax, object shape, and
    // known-key types. Unknown keys are ignored (forward compatibility).
    std::string content;
    {
        std::ifstream ifs(src, std::ios::binary);
        if (!ifs)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                             "import file unreadable")};
        content =
            std::string((std::istreambuf_iterator<char>(ifs)), std::istreambuf_iterator<char>());
    }
    auto parsed = kanariv::utils::Json::tryParse(content);
    if (!parsed)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt,
                                                         "import is not valid JSON")};
    if (!parsed->isObject())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "import must be a JSON object")};
    auto checkString = [&](const char* key) -> std::optional<kanariv::utils::Error> {
        auto v = parsed->at(key);
        if (v && !v->isString())
            return kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                             std::string("import key '") + key +
                                                 "' must be a string");
        return std::nullopt;
    };
    for (const char* k : {"dbPath", "device", "deviceName", "socketPath", "db_path"}) {
        if (auto e = checkString(k))
            return std::unexpected{*e};
    }
    for (const char* k : {"logLevel", "log_level"}) {
        auto v = parsed->at(k);
        if (!v || v->isNull() || v->isNumber())
            continue;
        // Names are tolerated (loadConfig canonicalizes); garbage is not.
        if (v->isString() && kanariv::utils::parseLogLevelValue(v->getOrThrow<std::string>()))
            continue;
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         std::string("import key '") + k +
                                                             "' must be a number or level name")};
    }
    std::filesystem::create_directories(dst.parent_path(), ec);
    std::filesystem::copy_file(src, dst, std::filesystem::copy_options::overwrite_existing, ec);
    if (ec)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, ec.message())};
    if (auto reloaded = kanariv::config::loadConfig(dst); reloaded) {
        reloaded->configPath = config_.base.configPath;
        reloaded->dbPath = config_.base.dbPath;
        reloaded->socketPath = config_.base.socketPath;
        config_.base = std::move(*reloaded);
        syncEnginePlaybackPolicy();
        if (engine_) {
            (void)engine_->queueManager().setShuffleCyclePolicy(
                engine_->queueManager().activeQueueId(), config_.base.shuffleCyclePolicy);
        }
    }
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::ConfigReset& cmd) {
    auto p = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    if (cmd.key.has_value() && !cmd.key->empty()) {
        auto r = kanariv::config::detail::configDeleteRaw(p, *cmd.key);
        if (!r)
            return std::unexpected{r.error()};
    } else if (cmd.key.has_value() && cmd.key->empty()) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "empty key")};
    } else {
        auto r = kanariv::config::detail::configResetAllRaw(p);
        if (!r)
            return std::unexpected{r.error()};
    }
    kanariv::config::Config refreshed{};
    if (auto reloaded = kanariv::config::loadConfig(p); reloaded)
        refreshed = std::move(*reloaded);
    refreshed.configPath = config_.base.configPath;
    refreshed.dbPath = config_.base.dbPath;
    refreshed.socketPath = config_.base.socketPath;
    config_.base = std::move(refreshed);
    syncEnginePlaybackPolicy();
    if (engine_) {
        (void)engine_->queueManager().setShuffleCyclePolicy(engine_->queueManager().activeQueueId(),
                                                            config_.base.shuffleCyclePolicy);
    }
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::Shutdown&) {
    shutdownRequested_.store(true, std::memory_order_release);
    // defer actual shutdown to run loop to avoid deadlock
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DeviceList&) {
    auto devList = kanariv::player::enumerateDevices();
    kanariv::ipc::Devices result;
    result.devices = std::move(devList.devices);
    return Result{std::move(result)};
}

namespace {

/// Resolves a user-supplied device reference: an opaque id from DeviceList,
/// an exact display name, or a legacy enumeration index.
const kanariv::types::DeviceInfo* matchDevice(const kanariv::types::DeviceList& list,
                                              std::string_view key) {
    for (const auto& d : list.devices) {
        if (d.id == key)
            return &d;
    }
    if (!key.empty()) {
        for (const auto& d : list.devices) {
            if (d.name == key)
                return &d;
        }
    }
    if (const auto idx = kanariv::player::legacyDeviceIndex(key); idx && *idx < list.devices.size())
        return &list.devices[*idx];
    return nullptr;
}

} // namespace

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DeviceSet& cmd) {
    // Persist the stable id and the display name together: the id survives
    // re-enumeration on backends with stable ids, the name covers the ones
    // whose id changes (and reports honestly when neither resolves).
    auto devList = kanariv::player::enumerateDevices();
    const auto* device = matchDevice(devList, cmd.id);
    if (!device) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::NotFound, std::format("device not found: {}", cmd.id))};
    }
    auto cfgPath = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
    if (auto res = kanariv::config::detail::configSetRaw(cfgPath, "device", device->id); !res)
        return std::unexpected{res.error()};
    if (auto res = kanariv::config::detail::configSetRaw(cfgPath, "deviceName", device->name); !res)
        return std::unexpected{res.error()};
    // Update engine's device if running - the engine will pick it up on next playback
    // For now, just persist the config
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DeviceTest& cmd) {
    // Get device ID to test
    std::string testId;
    if (cmd.id.has_value()) {
        testId = *cmd.id;
    } else {
        // Use current config device
        auto cfgPath = detail::resolveConfigPath(config_.base.configPath, config_.base.dbPath);
        auto devRes = kanariv::config::detail::configGetRaw(cfgPath, "device");
        if (devRes) {
            testId = *devRes;
        } else {
            testId = "auto";
        }
    }
    // Enumeration check: verify the id resolves against listed devices.
    auto devList = kanariv::player::enumerateDevices();
    const bool found = testId == "auto" || matchDevice(devList, testId) != nullptr;
    if (!found) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::NotFound, std::format("device not found: {}", testId))};
    }
    // Tone test: generate and play an audible sine wave through the device.
    if (cmd.tone) {
        constexpr std::uint32_t sampleRate = 48000;
        constexpr std::uint32_t channels = 2;
        constexpr double frequency = 440.0; // A4 concert pitch
        constexpr double durationSec = 1.0;
        constexpr std::size_t ringCapacity = 2048; // ~42 ms of audio

        kanariv::utils::SpscRing<float> ring(ringCapacity, channels);
        kanariv::player::AudioOutputConfig outCfg{};
        outCfg.sampleRate = sampleRate;
        outCfg.channels = channels;
        outCfg.ring = &ring;
        outCfg.volume = 0.3f;
        // Route the tone through the tested device, so "device available"
        // means the configured one actually opens, not just enumerates.
        outCfg.deviceId = testId;
        auto out = kanariv::player::AudioOutput::create(outCfg);
        if (!out)
            return std::unexpected{out.error()};

        if (auto startRes = (*out)->start(); !startRes) {
            (*out)->shutdown();
            return std::unexpected{startRes.error()};
        }

        const std::size_t totalFrames = sampleRate * static_cast<std::size_t>(durationSec);
        double phase = 0.0;
        const double phaseStep = 2.0 * 3.14159265358979323846 * frequency / sampleRate;
        std::array<float, 2> frameBuf{};
        std::size_t framesWritten = 0;
        const auto writeDeadline = std::chrono::steady_clock::now() + std::chrono::seconds(3);
        while (framesWritten < totalFrames) {
            const std::size_t framesToWrite =
                std::min<std::size_t>(ring.availableWrite(), totalFrames - framesWritten);
            if (framesToWrite == 0) {
                if (std::chrono::steady_clock::now() >= writeDeadline) {
                    (void)(*out)->stop();
                    (*out)->shutdown();
                    return std::unexpected{kanariv::utils::makeError(
                        kanariv::utils::StatusCode::Timeout, "audio device stalled during test")};
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(1));
                continue;
            }
            for (std::size_t f = 0; f < framesToWrite; ++f) {
                const float sample = static_cast<float>(0.3 * std::sin(phase));
                frameBuf[0] = sample;
                frameBuf[1] = sample;
                ring.write(frameBuf.data(), 1);
                phase += phaseStep;
                if (phase > 2.0 * 3.14159265358979323846)
                    phase -= 2.0 * 3.14159265358979323846;
            }
            framesWritten += framesToWrite;
        }

        // Wait for the tone to finish playing through the device.
        std::this_thread::sleep_for(
            std::chrono::milliseconds(static_cast<int>(durationSec * 1000) + 500));
        (void)(*out)->stop();
        (*out)->shutdown();
    }
    return Result{Empty{}};
}

} // namespace kanariv::service
