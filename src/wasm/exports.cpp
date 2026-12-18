#include <emscripten/emscripten.h>

#include <cmath>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <format>
#include <kanariv/engine/engine.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/command.hpp>
#ifdef KANARIV_ENABLE_IPC
#include <kanariv/ipc/protocol.hpp>
#endif
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/media/source.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/version.hpp>
#include <memory>
#include <mutex>
#include <span>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace {

struct WasmState {
    std::mutex stateMtx;
    std::shared_ptr<kanariv::storage::Storage> db;
    std::unique_ptr<kanariv::service::Service> service;
    std::mutex memMtx;
    std::unordered_map<std::string, std::shared_ptr<std::vector<std::byte>>> memTracks;
    std::string lastJson;
};

WasmState& wasmState() {
    static WasmState state;
    return state;
}

std::string jsonError(std::string_view msg) {
    auto j = kanariv::utils::Json::object();
    j["ok"] = false;
    j["error"] = std::string(msg);
    return j.dump();
}

double finiteOrZero(double v) noexcept {
    return std::isfinite(v) ? v : 0.0;
}

} // namespace

extern "C" {

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_init(const char* db_path) {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (st.service) {
            return 0;
        }
        const std::string resolvedPath = (db_path && *db_path) ? std::string(db_path) : ":memory:";
        auto dbRes = kanariv::storage::Storage::open(resolvedPath);
        if (!dbRes) {
            return 1;
        }
        auto dbShared = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

        kanariv::service::ServiceConfig cfg;
        cfg.inProcess = true;
        cfg.runtime.database = resolvedPath;
        auto svcRes =
            kanariv::service::Service::create(cfg, kanariv::storage::makeStorage(dbShared));
        if (!svcRes) {
            return 2;
        }
        svcRes.value()->engine().setSourceResolver(
            [](const kanariv::types::TrackRow& track)
                -> kanariv::utils::Expected<std::unique_ptr<kanariv::media::Reader>> {
                auto& s = wasmState();
                std::shared_ptr<std::vector<std::byte>> buf;
                {
                    std::lock_guard<std::mutex> lk(s.memMtx);
                    auto it =
                        s.memTracks.find(track.source.key.empty() ? track.path : track.source.key);
                    if (it != s.memTracks.end()) {
                        buf = it->second;
                    }
                }
                if (!buf) {
                    return std::unexpected(kanariv::utils::makeError(
                        kanariv::utils::StatusCode::NotFound, "memory track not registered"));
                }
                return kanariv::media::MemoryReader::open(*buf);
            });
        st.db = std::move(dbShared);
        st.service = std::move(svcRes.value());
        return 0;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE void kanariv_wasm_shutdown() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (st.service) {
            st.service->shutdown();
            st.service.reset();
        }
        {
            std::lock_guard<std::mutex> lk(st.memMtx);
            st.memTracks.clear();
        }
        st.db.reset();
    } catch (...) {
    }
}

EMSCRIPTEN_KEEPALIVE const char* kanariv_wasm_register_memory_track(const std::uint8_t* ptr,
                                                                    std::size_t len,
                                                                    const char* key,
                                                                    const char* title) {
    auto& st = wasmState();
    std::lock_guard<std::mutex> stateLk(st.stateMtx);
    try {
        if (!st.service || !st.db) {
            st.lastJson = jsonError("not initialized");
            return st.lastJson.c_str();
        }
        if (!ptr && len > 0) {
            st.lastJson = jsonError("null buffer");
            return st.lastJson.c_str();
        }
        const std::string trackKey = (key && *key) ? std::string(key) : "mem://track";
        const auto* raw = reinterpret_cast<const std::byte*>(ptr);
        auto buf = std::make_shared<std::vector<std::byte>>(raw, raw + len);

        auto readerRes = kanariv::media::MemoryReader::open(*buf);
        if (!readerRes) {
            st.lastJson = jsonError(readerRes.error().message);
            return st.lastJson.c_str();
        }
        auto reader = std::move(readerRes.value());
        auto decRes = kanariv::media::Decoder::open(*reader);
        if (!decRes) {
            st.lastJson = jsonError(decRes.error().message);
            return st.lastJson.c_str();
        }
        const auto& dec = decRes.value();
        const double dur =
            finiteOrZero(dec->sampleRate() > 0 ? static_cast<double>(dec->totalFrames()) /
                                                     static_cast<double>(dec->sampleRate())
                                               : 0.0);
        const auto fp = kanariv::media::internal::computeFingerprint(*buf);
        {
            std::lock_guard<std::mutex> lk(st.memMtx);
            st.memTracks[trackKey] = std::move(buf);
        }

        kanariv::types::TrackRow row;
        row.path = trackKey;
        row.title = (title && *title) ? std::string(title) : trackKey;
        row.duration = dur;
        row.sample_rate = dec->sampleRate();
        row.channels = dec->channels();
        row.fingerprint = fp;
        row.source.kind = kanariv::types::SourceKind::External;
        row.source.key = trackKey;
        row.source.display_name = row.title;
        row.source.available = true;
        auto ins = st.db->tracks().insertTrack(row);
        if (!ins) {
            std::lock_guard<std::mutex> lk(st.memMtx);
            st.memTracks.erase(trackKey);
            st.lastJson = jsonError(ins.error().message);
            return st.lastJson.c_str();
        }
        const int64_t trackId = *ins;
        if (auto eq = st.db->queues().queueEnqueue(1, trackId); !eq) {
            st.lastJson = jsonError(eq.error().message);
            return st.lastJson.c_str();
        }
        auto out = kanariv::utils::Json::object();
        out["ok"] = true;
        out["track_id"] = trackId;
        out["sample_rate"] = static_cast<int64_t>(dec->sampleRate());
        out["channels"] = static_cast<int64_t>(dec->channels());
        out["total_frames"] = static_cast<int64_t>(dec->totalFrames());
        out["duration"] = dur;
        st.lastJson = out.dump();
        return st.lastJson.c_str();
    } catch (const std::exception& e) {
        st.lastJson = jsonError(e.what());
        return st.lastJson.c_str();
    } catch (...) {
        st.lastJson = jsonError("internal error");
        return st.lastJson.c_str();
    }
}

#ifdef KANARIV_ENABLE_IPC
EMSCRIPTEN_KEEPALIVE const char* kanariv_wasm_dispatch_json(const char* cmd_json) {
    auto& st = wasmState();
    std::lock_guard<std::mutex> stateLk(st.stateMtx);
    try {
        if (!cmd_json) {
            st.lastJson = jsonError("null command");
            return st.lastJson.c_str();
        }
        if (!st.service) {
            st.lastJson = jsonError("not initialized");
            return st.lastJson.c_str();
        }
        auto jsonRes = kanariv::utils::Json::tryParse(cmd_json);
        if (!jsonRes) {
            st.lastJson = jsonError(jsonRes.error().message);
            return st.lastJson.c_str();
        }
        auto cmdRes = kanariv::ipc::fromJson<kanariv::ipc::Command>(*jsonRes);
        if (!cmdRes) {
            st.lastJson = jsonError(cmdRes.error().message);
            return st.lastJson.c_str();
        }
        auto outRes = st.service->dispatchCommand(*cmdRes);
        if (!outRes) {
            st.lastJson = jsonError(outRes.error().message);
            return st.lastJson.c_str();
        }
        st.lastJson = kanariv::ipc::toJsonString(*outRes);
        return st.lastJson.c_str();
    } catch (const std::exception& e) {
        st.lastJson = jsonError(e.what());
        return st.lastJson.c_str();
    } catch (...) {
        st.lastJson = jsonError("internal error");
        return st.lastJson.c_str();
    }
}
#endif

EMSCRIPTEN_KEEPALIVE const char* kanariv_wasm_probe_memory(const std::uint8_t* ptr, std::size_t len,
                                                           const char* name) {
    auto& st = wasmState();
    std::lock_guard<std::mutex> stateLk(st.stateMtx);
    try {
        if (!ptr && len > 0) {
            st.lastJson = jsonError("null buffer");
            return st.lastJson.c_str();
        }
        std::span<const std::byte> bytes(reinterpret_cast<const std::byte*>(ptr), len);
        kanariv::media::MemorySource src(bytes, name ? std::string(name) : std::string("memory"));
        auto readerRes = src.open();
        if (!readerRes) {
            st.lastJson = jsonError(readerRes.error().message);
            return st.lastJson.c_str();
        }
        auto reader = std::move(readerRes.value());
        auto decRes = kanariv::media::Decoder::open(*reader);
        if (!decRes) {
            st.lastJson = jsonError(decRes.error().message);
            return st.lastJson.c_str();
        }
        const auto& dec = decRes.value();
        auto out = kanariv::utils::Json::object();
        out["ok"] = true;
        out["sample_rate"] = static_cast<int64_t>(dec->sampleRate());
        out["channels"] = static_cast<int64_t>(dec->channels());
        out["total_frames"] = static_cast<int64_t>(dec->totalFrames());
        st.lastJson = out.dump();
        return st.lastJson.c_str();
    } catch (const std::exception& e) {
        st.lastJson = jsonError(e.what());
        return st.lastJson.c_str();
    } catch (...) {
        st.lastJson = jsonError("internal error");
        return st.lastJson.c_str();
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_tick() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->engine().tick() ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE const char* kanariv_wasm_status_json() {
    auto& st = wasmState();
    std::lock_guard<std::mutex> stateLk(st.stateMtx);
    try {
        if (!st.service) {
            st.lastJson = R"({"initialized":false})";
            return st.lastJson.c_str();
        }
        auto& eng = st.service->engine();
        const double vol = finiteOrZero(eng.volume());
        const double pos = finiteOrZero(eng.currentTrack().positionSeconds());
        const double dur = finiteOrZero(eng.currentTrack().durationSeconds());
        st.lastJson = std::format(
            R"({{"initialized":true,"state":{},"volume":{:.3f},"position":{:.3f},"duration":{:.3f},"current_track_id":{},"shuffle":{},"repeat":{}}})",
            static_cast<int>(eng.playbackState()), vol, pos, dur, eng.currentTrack().id(),
            eng.queueManager().activeShuffle() ? "true" : "false",
            static_cast<int>(eng.queueManager().activeRepeat()));
        return st.lastJson.c_str();
    } catch (const std::exception& e) {
        st.lastJson = jsonError(e.what());
        return st.lastJson.c_str();
    } catch (...) {
        st.lastJson = jsonError("internal error");
        return st.lastJson.c_str();
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_play() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->engine().play() ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_pause() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->engine().pause() ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_stop() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->engine().stop() ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_set_volume(float vol) {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->engine().setVolume(vol) ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_resume() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->dispatchCommand(kanariv::ipc::Resume{}) ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_next() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->dispatchCommand(kanariv::ipc::Next{}) ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_prev() {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->dispatchCommand(kanariv::ipc::Prev{}) ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_seek(double seconds) {
    try {
        auto& st = wasmState();
        std::lock_guard<std::mutex> stateLk(st.stateMtx);
        if (!st.service)
            return 1;
        return st.service->dispatchCommand(kanariv::ipc::Seek{seconds}) ? 0 : 2;
    } catch (...) {
        return 3;
    }
}

struct KanarivWasmStatus {
    std::int32_t initialized;
    std::int32_t state;
    double volume;
    double position;
    double duration;
    std::int64_t current_track_id;
    std::int32_t shuffle;
    std::int32_t repeat;
};

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_status_struct(KanarivWasmStatus* out) {
    if (!out)
        return 1;
    auto& st = wasmState();
    std::lock_guard<std::mutex> stateLk(st.stateMtx);
    if (!st.service) {
        *out = KanarivWasmStatus{};
        return 1;
    }
    auto& eng = st.service->engine();
    out->initialized = 1;
    out->state = static_cast<std::int32_t>(eng.playbackState());
    out->volume = finiteOrZero(eng.volume());
    out->position = finiteOrZero(eng.currentTrack().positionSeconds());
    out->duration = finiteOrZero(eng.currentTrack().durationSeconds());
    out->current_track_id = eng.currentTrack().id();
    out->shuffle = eng.queueManager().activeShuffle() ? 1 : 0;
    out->repeat = static_cast<std::int32_t>(eng.queueManager().activeRepeat());
    return 0;
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_spectrum(std::uint8_t* out_bands, int max_bands) {
    if (!out_bands || max_bands <= 0)
        return 0;
    auto& st = wasmState();
    std::lock_guard<std::mutex> stateLk(st.stateMtx);
    if (!st.service)
        return 0;
    const auto reqCount = static_cast<std::uint16_t>(max_bands > 128 ? 128 : max_bands);
    auto res = st.service->dispatchCommand(kanariv::ipc::SpectrumReq{reqCount, std::nullopt, true});
    if (!res)
        return 0;
    const auto* sp = std::get_if<kanariv::ipc::Spectrum>(&*res);
    if (!sp || !sp->active)
        return 0;
    const int n = static_cast<int>(sp->bands.size() < static_cast<std::size_t>(max_bands)
                                       ? sp->bands.size()
                                       : static_cast<std::size_t>(max_bands));
    for (int i = 0; i < n; ++i)
        out_bands[i] = sp->bands[static_cast<std::size_t>(i)];
    return n;
}

} // extern "C"
