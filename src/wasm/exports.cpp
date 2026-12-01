#include <emscripten/emscripten.h>

#include <cstddef>
#include <cstdint>
#include <format>
#include <kanariv/db/database.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/source.hpp>
#include <kanariv/version.hpp>
#include <memory>
#include <span>
#include <string>
#include <utility>

namespace {

struct WasmState {
    std::shared_ptr<kanariv::db::Database> db;
    std::unique_ptr<kanariv::engine::Engine> engine;
    std::string lastJson;
};

WasmState& wasmState() {
    static WasmState state;
    return state;
}

} // namespace

extern "C" {

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_init() {
    auto& st = wasmState();
    if (st.engine) {
        return 0;
    }
    auto dbRes = kanariv::db::Database::open(":memory:");
    if (!dbRes) {
        return 1;
    }
    auto engRes = kanariv::engine::Engine::create();
    if (!engRes) {
        return 2;
    }
    auto dbShared = std::shared_ptr<kanariv::db::Database>(std::move(dbRes.value()));
    if (auto att = engRes.value()->attachStorage(kanariv::db::makeStorage(dbShared)); !att) {
        return 3;
    }
    st.db = std::move(dbShared);
    st.engine = std::move(engRes.value());
    return 0;
}

EMSCRIPTEN_KEEPALIVE void kanariv_wasm_shutdown() {
    auto& st = wasmState();
    st.engine.reset();
    st.db.reset();
}

EMSCRIPTEN_KEEPALIVE const char* kanariv_wasm_probe_memory(const std::uint8_t* ptr,
                                                           std::size_t len,
                                                           const char* name) {
    auto& st = wasmState();
    if (!ptr && len > 0) {
        st.lastJson = R"({"ok":false,"error":"null buffer"})";
        return st.lastJson.c_str();
    }
    std::span<const std::byte> bytes(reinterpret_cast<const std::byte*>(ptr), len);
    kanariv::media::MemorySource src(bytes, name ? std::string(name) : std::string("memory"));
    auto readerRes = src.open();
    if (!readerRes) {
        st.lastJson =
            std::format(R"({{"ok":false,"error":"{}"}})", readerRes.error().message);
        return st.lastJson.c_str();
    }
    auto reader = std::move(readerRes.value());
    auto decRes = kanariv::media::Decoder::open(*reader);
    if (!decRes) {
        st.lastJson =
            std::format(R"({{"ok":false,"error":"{}"}})", decRes.error().message);
        return st.lastJson.c_str();
    }
    const auto& dec = decRes.value();
    st.lastJson = std::format(
        R"({{"ok":true,"sample_rate":{},"channels":{},"total_frames":{}}})",
        dec->sampleRate(), dec->channels(), dec->totalFrames());
    return st.lastJson.c_str();
}

EMSCRIPTEN_KEEPALIVE const char* kanariv_wasm_status_json() {
    auto& st = wasmState();
    if (!st.engine) {
        st.lastJson = R"({"initialized":false})";
        return st.lastJson.c_str();
    }
    const auto& eng = st.engine;
    st.lastJson = std::format(
        R"({{"initialized":true,"state":{},"volume":{:.3f},"position":{:.3f},"duration":{:.3f},"current_track_id":{},"shuffle":{},"repeat":{}}})",
        static_cast<int>(eng->state()), eng->volume(), eng->position(), eng->duration(),
        eng->currentTrackId(), eng->shuffle() ? "true" : "false",
        static_cast<int>(eng->repeat()));
    return st.lastJson.c_str();
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_play() {
    auto& st = wasmState();
    if (!st.engine)
        return 1;
    return st.engine->play() ? 0 : 2;
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_pause() {
    auto& st = wasmState();
    if (!st.engine)
        return 1;
    return st.engine->pause() ? 0 : 2;
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_stop() {
    auto& st = wasmState();
    if (!st.engine)
        return 1;
    return st.engine->stop() ? 0 : 2;
}

EMSCRIPTEN_KEEPALIVE int kanariv_wasm_set_volume(float vol) {
    auto& st = wasmState();
    if (!st.engine)
        return 1;
    return st.engine->setVolume(vol) ? 0 : 2;
}

} // extern "C"
