#include <algorithm>
#include <atomic>
#include <catch2/catch_approx.hpp>
#include <catch2/catch_test_macros.hpp>
#include <catch2/generators/catch_generators.hpp>
#include <chrono>
#include <cmath>
#include <common.hpp>
#include <cstdint>
#include <engine/fade.hpp>
#include <filesystem>
#include <fstream>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <memory>
#include <mutex>
#include <span>
#include <string>
#include <support/engine_test_helpers.hpp>
#include <system_error>
#include <thread>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>
using namespace kanariv::storage;
using namespace kanariv::engine;
using namespace kanariv::utils;
using namespace kanariv::test_helpers;

namespace {
int64_t steadyMsNow() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}
} // namespace

TEST_CASE("gapless CAS arms once via Engine", "[engine_gapless]") {
    std::string dbPath = tempDbPath("gapless_cas").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("cas" + std::to_string(i) + "_2s.wav", 2.0);
        t.duration = 2.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xC8 + i * 16 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    // Count transitions rather than sleeping a fixed window after observing
    // one: a starved test thread would otherwise sample past the end of the
    // second track and see currentTrackId() == 0.
    std::atomic<int> starts{0};
    std::atomic<int64_t> lastStarted{0};
    std::atomic<int64_t> secondStartMs{0};
    cfg.callbacks.on_track_started = [&starts, &lastStarted, &secondStartMs](int64_t id) {
        if (starts.fetch_add(1, std::memory_order_relaxed) == 1)
            secondStartMs.store(steadyMsNow(), std::memory_order_relaxed);
        lastStarted.store(id, std::memory_order_relaxed);
    };
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                   std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                .has_value());
    REQUIRE(eng->play().has_value());
    // gapless should arm once when remaining <=0.3 (pos>=0.5) and trigger next via engineTick
    busyWaitUntil([&] { return starts.load(std::memory_order_relaxed) >= 2; },
                  std::chrono::milliseconds(3000), std::chrono::milliseconds(10));
    REQUIRE(starts.load(std::memory_order_relaxed) == 2);
    const int64_t second = lastStarted.load(std::memory_order_relaxed);
    REQUIRE(eng->currentTrack().id() == second);
    // End of queue (repeat Off): the second track reaches its end and the
    // engine stops without starting anything else (the CAS armed exactly once).
    busyWaitUntil([&] { return eng->currentTrack().id() == 0; }, std::chrono::milliseconds(3000),
                  std::chrono::milliseconds(10));
    const int64_t stopMs = steadyMsNow();
    REQUIRE(eng->currentTrack().id() == 0);
    // A stale armed flag would stop the second track on the first tick instead
    // of waiting for its own preroll point (remaining <= gaplessMs, i.e. at
    // least ~400 ms for this 0.8 s track). Only a lower bound: starving the
    // test thread can delay the observation but never shorten the interval.
    REQUIRE(stopMs - secondStartMs.load(std::memory_order_relaxed) >= 400);
    REQUIRE(starts.load(std::memory_order_relaxed) == 2);
    eng.reset();
    {
        std::error_code ec;
        std::filesystem::remove(dbPath, ec);
        std::filesystem::remove(dbPath + "-wal", ec);
        std::filesystem::remove(dbPath + "-shm", ec);
    }
}

TEST_CASE("gapless 300ms lookahead triggers next once", "[engine_gapless]") {
    std::string dbPath = tempDbPath("gapless").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("gap" + std::to_string(i) + "_2s.wav", 2.0);
        t.duration = 2.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xC0 + i * 16 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    std::atomic<int> starts{0};
    std::atomic<int64_t> lastStarted{0};
    std::atomic<int64_t> secondStartMs{0};
    cfg.callbacks.on_track_started = [&starts, &lastStarted, &secondStartMs](int64_t id) {
        if (starts.fetch_add(1, std::memory_order_relaxed) == 1)
            secondStartMs.store(steadyMsNow(), std::memory_order_relaxed);
        lastStarted.store(id, std::memory_order_relaxed);
    };
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                   std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                .has_value());
    REQUIRE(eng->play().has_value());
    // duration 0.8, gap 0.3 -> when remaining <=0.3 (pos>=0.5) should arm and trigger next
    busyWaitUntil([&] { return starts.load(std::memory_order_relaxed) >= 2; },
                  std::chrono::milliseconds(3000), std::chrono::milliseconds(10));
    REQUIRE(starts.load(std::memory_order_relaxed) == 2);
    REQUIRE(eng->currentTrack().id() == lastStarted.load(std::memory_order_relaxed));
    // End of queue (repeat Off): the second track ends and no third start fires.
    busyWaitUntil([&] { return eng->currentTrack().id() == 0; }, std::chrono::milliseconds(3000),
                  std::chrono::milliseconds(10));
    const int64_t stopMs = steadyMsNow();
    REQUIRE(eng->currentTrack().id() == 0);
    // Lower bound only: a stale armed flag would stop the second track on the
    // first tick, while scheduling delays can only lengthen the interval.
    REQUIRE(stopMs - secondStartMs.load(std::memory_order_relaxed) >= 400);
    REQUIRE(starts.load(std::memory_order_relaxed) == 2);
    eng.reset();
    {
        std::error_code ec;
        std::filesystem::remove(dbPath, ec);
        std::filesystem::remove(dbPath + "-wal", ec);
        std::filesystem::remove(dbPath + "-shm", ec);
    }
}

TEST_CASE("gapless not triggered when remaining > gap", "[engine_gapless]") {
    std::string dbPath = tempDbPath("gapless_notrig").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("gap_n" + std::to_string(i) + ".wav", 5.0);
        t.duration = 5.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xD0 + i * 16 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                   std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                .has_value());
    REQUIRE(eng->play().has_value());
    int64_t first = eng->currentTrack().id();
    // duration 5s, gap 0.3 -> remaining 4.8 > gap, should not trigger within 200ms
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    REQUIRE(eng->currentTrack().id() == first);
    // seek near end then gapless should trigger
    REQUIRE(eng->seek(4.8).has_value());
    busyWaitUntil([&] { return eng->currentTrack().id() != first; },
                  std::chrono::milliseconds(2000), std::chrono::milliseconds(50));
    REQUIRE(eng->currentTrack().id() != first);
    eng.reset();
    {
        std::error_code ec;
        std::filesystem::remove(dbPath, ec);
        std::filesystem::remove(dbPath + "-wal", ec);
        std::filesystem::remove(dbPath + "-shm", ec);
    }
}

namespace {

/// Chunks in these tests run at a fixed rate so frame counts are exact.
constexpr double fadeRate = 48000.0;

/// @brief Interleaved buffer with a trailing canary region.
/// @details `applyFadeEnvelope()` only sees the first `used` floats as its
/// span, so a write past that (the E1 `frames*ch`-as-sample-count mix-up) lands
/// in the canary and is detected even when no sanitizer is available. The
/// canary is sized for the worst case: the pre-fix loop addressed up to
/// `frames*ch*ch` floats (ch <= 6 in these tests), i.e. six times the payload.
class CanaryBuffer {
  public:
    static constexpr float sentinel = -12345.0f;

    explicit CanaryBuffer(std::size_t used, float value)
        : used_(used), data_(used * 6 + guard, value) {
        for (std::size_t i = used_; i < data_.size(); ++i)
            data_[i] = sentinel;
    }

    std::span<float> span() {
        return std::span<float>(data_.data(), used_);
    }
    float& operator[](std::size_t i) {
        return data_[i];
    }
    const float& operator[](std::size_t i) const {
        return data_[i];
    }
    [[nodiscard]] bool canaryIntact() const {
        for (std::size_t i = used_; i < data_.size(); ++i)
            if (data_[i] != sentinel)
                return false;
        return true;
    }

  private:
    static constexpr std::size_t guard = 64;
    std::size_t used_;
    std::vector<float> data_;
};

} // namespace

TEST_CASE("fade envelope applies one gain per frame at mono, stereo and 5.1", "[engine_fade]") {
    using kanariv::engine::detail::applyFadeEnvelope;
    using kanariv::engine::detail::FadeParams;
    const std::uint32_t ch = GENERATE(1u, 2u, 6u);
    constexpr std::size_t frames = 512;
    const std::size_t samples = frames * ch;

    SECTION("fade-in and fade-out attenuate the first and last frame") {
        CanaryBuffer out(samples, 1.0f);
        FadeParams p;
        p.startFrame = 0;
        p.fadeInFrames = 256;
        p.fadeOutFrames = 256;
        p.fadeOutStartSec = 256.0 / fadeRate;
        p.sampleRate = fadeRate;
        REQUIRE(applyFadeEnvelope(out.span(), frames, ch, p) == samples);
        REQUIRE(out.canaryIntact());
        for (std::uint32_t c = 0; c < ch; ++c) {
            // Frame 0 is fully attenuated by the fade-in; frame 1 is one step in.
            REQUIRE(out[c] == Catch::Approx(0.0).margin(1e-6));
            REQUIRE(out[ch + c] == Catch::Approx(1.0 / 256.0).margin(1e-6));
            // Fade-out starts at frame 256, where the gain is back to 1.0 ...
            REQUIRE(out[256 * ch + c] == Catch::Approx(1.0).margin(1e-6));
            // ... and the last frame is one step short of fully faded out.
            REQUIRE(out[(frames - 1) * ch + c] == Catch::Approx(1.0 / 256.0).margin(1e-6));
        }
        // One envelope value per frame: equal input yields bit-equal channels.
        for (std::size_t f = 0; f < frames; ++f)
            for (std::uint32_t c = 1; c < ch; ++c)
                REQUIRE(out[f * ch + c] == out[f * ch]);
        for (std::size_t i = 0; i < samples; ++i) {
            REQUIRE(std::isfinite(out[i]));
            REQUIRE(out[i] >= 0.0f);
            REQUIRE(out[i] <= 1.0f);
        }
    }

    SECTION("full-scale audio after the fade passes through untouched") {
        CanaryBuffer out(samples, 1.0f);
        FadeParams p;
        p.startFrame = 1000; // past the fade-in ramp; no fade-out configured
        p.fadeInFrames = 256;
        p.sampleRate = fadeRate;
        REQUIRE(applyFadeEnvelope(out.span(), frames, ch, p) == samples);
        REQUIRE(out.canaryIntact());
        for (std::size_t i = 0; i < samples; ++i) {
            REQUIRE(out[i] == 1.0f);
            REQUIRE(std::isfinite(out[i]));
        }
    }

    // A gain of 1.0 is the identity, so an overrun into the canary would be
    // invisible; this section ramps the gain to 0 across the chunk so any write
    // past `frames*ch` alters the canary and fails `canaryIntact()`.
    SECTION("envelope stops at exactly frames*ch samples") {
        CanaryBuffer out(samples, 1.0f);
        FadeParams p;
        p.startFrame = 0;
        p.fadeOutFrames = 256;
        p.fadeOutStartSec = 0.0; // fade out over the first 256 frames, then silence
        p.sampleRate = fadeRate;
        REQUIRE(applyFadeEnvelope(out.span(), frames, ch, p) == samples);
        REQUIRE(out.canaryIntact());
        for (std::uint32_t c = 0; c < ch; ++c) {
            REQUIRE(out[(frames - 1) * ch + c] == 0.0f);
        }
        for (std::size_t i = 0; i < samples; ++i) {
            REQUIRE(std::isfinite(out[i]));
            REQUIRE(out[i] >= 0.0f);
            REQUIRE(out[i] <= 1.0f);
        }
    }

    SECTION("crossfade blends the incoming track per channel") {
        CanaryBuffer out(samples, 1.0f);
        CanaryBuffer in(samples, 0.0f);
        for (std::size_t f = 0; f < frames; ++f)
            for (std::uint32_t c = 0; c < ch; ++c)
                in[f * ch + c] = 0.04f * static_cast<float>(c + 1);
        FadeParams p;
        p.startFrame = 1000; // no envelope gain, isolates the mix
        p.sampleRate = fadeRate;
        constexpr double progress = 0.25;
        REQUIRE(applyFadeEnvelope(out.span(), frames, ch, p, in.span(), progress) == samples);
        REQUIRE(out.canaryIntact());
        REQUIRE(in.canaryIntact());
        const double outWeight = std::sqrt(1.0 - progress);
        const double inWeight = std::sqrt(progress);
        for (std::size_t f = 0; f < frames; ++f) {
            for (std::uint32_t c = 0; c < ch; ++c) {
                const double expected =
                    1.0 * outWeight + (0.04 * static_cast<double>(c + 1)) * inWeight;
                REQUIRE(out[f * ch + c] == Catch::Approx(expected).margin(1e-6));
                REQUIRE(std::isfinite(out[f * ch + c]));
                REQUIRE(out[f * ch + c] <= 1.0f);
            }
        }
    }
}

TEST_CASE("crossfade mixes incoming tracks with their own channel count", "[engine_fade]") {
    using kanariv::engine::detail::applyFadeEnvelope;
    using kanariv::engine::detail::FadeParams;
    constexpr std::size_t frames = 64;
    constexpr double progress = 0.5;
    const double outWeight = std::sqrt(1.0 - progress);
    const double inWeight = std::sqrt(progress);
    FadeParams p;
    p.startFrame = 1000; // past any envelope ramp, isolates the mix
    p.sampleRate = fadeRate;

    SECTION("mono incoming feeds every outgoing channel") {
        constexpr std::uint32_t outCh = 2;
        CanaryBuffer out(frames * outCh, 1.0f);
        CanaryBuffer in(frames, 0.0f);
        for (std::size_t f = 0; f < frames; ++f)
            in[f] = 0.5f;
        REQUIRE(applyFadeEnvelope(out.span(), frames, outCh, p, in.span(), progress, 1) ==
                frames * outCh);
        REQUIRE(out.canaryIntact());
        REQUIRE(in.canaryIntact());
        for (std::size_t f = 0; f < frames; ++f)
            for (std::uint32_t c = 0; c < outCh; ++c)
                REQUIRE(out[f * outCh + c] ==
                        Catch::Approx(1.0 * outWeight + 0.5 * inWeight).margin(1e-6));
    }

    SECTION("stereo incoming into a mono chunk uses its left channel") {
        CanaryBuffer out(frames, 1.0f);
        CanaryBuffer in(frames * 2, 0.0f);
        for (std::size_t f = 0; f < frames; ++f) {
            in[f * 2] = 0.25f;
            in[f * 2 + 1] = 0.75f;
        }
        REQUIRE(applyFadeEnvelope(out.span(), frames, 1, p, in.span(), progress, 2) == frames);
        REQUIRE(out.canaryIntact());
        REQUIRE(in.canaryIntact());
        for (std::size_t f = 0; f < frames; ++f)
            REQUIRE(out[f] == Catch::Approx(1.0 * outWeight + 0.25 * inWeight).margin(1e-6));
    }

    SECTION("a short incoming chunk only covers the frames it decoded") {
        constexpr std::uint32_t outCh = 2;
        constexpr std::size_t shortFrames = 16;
        CanaryBuffer out(frames * outCh, 1.0f);
        CanaryBuffer in(shortFrames * outCh, 0.0f);
        for (std::size_t i = 0; i < shortFrames * outCh; ++i)
            in[i] = 0.5f;
        REQUIRE(applyFadeEnvelope(out.span(), frames, outCh, p, in.span(), progress, outCh) ==
                frames * outCh);
        REQUIRE(out.canaryIntact());
        REQUIRE(in.canaryIntact());
        for (std::size_t f = 0; f < frames; ++f) {
            const double expected =
                f < shortFrames ? 1.0 * outWeight + 0.5 * inWeight : 1.0 * outWeight;
            for (std::uint32_t c = 0; c < outCh; ++c)
                REQUIRE(out[f * outCh + c] == Catch::Approx(expected).margin(1e-6));
        }
    }
}

namespace {

/// @brief Writes a 16-bit PCM WAV of silence.
/// @details Silence keeps the crossfade tests quiet while still giving the
/// engine a real file to decode (so its Source is driven and the
/// preload/completion paths are exercised) without needing an audio device:
/// `allowSimulatedPlayback` covers a missing `AudioOutput` (silent null
/// backend). Fractional lengths let a test make the incoming track shorter
/// than the crossfade window; `channels`/`rate` let a test build a seam whose
/// layout differs from the outgoing track's.
bool writeSilentWav(const std::filesystem::path& path, double seconds, std::uint16_t channels = 1,
                    std::uint32_t rate = 8000) {
    const std::uint32_t frames = static_cast<std::uint32_t>(rate * seconds);
    const std::uint16_t blockAlign = static_cast<std::uint16_t>(channels * 2);
    const std::uint32_t bytes = frames * blockAlign;
    std::ofstream f(path, std::ios::binary);
    if (!f)
        return false;
    const auto put16 = [&f](std::uint16_t v) {
        f.put(static_cast<char>(v & 0xFF));
        f.put(static_cast<char>((v >> 8) & 0xFF));
    };
    const auto put32 = [&f](std::uint32_t v) {
        f.put(static_cast<char>(v & 0xFF));
        f.put(static_cast<char>((v >> 8) & 0xFF));
        f.put(static_cast<char>((v >> 16) & 0xFF));
        f.put(static_cast<char>((v >> 24) & 0xFF));
    };
    f.write("RIFF", 4);
    put32(36 + bytes);
    f.write("WAVEfmt ", 8);
    put32(16);
    put16(1); // PCM
    put16(channels);
    put32(rate);
    put32(rate * blockAlign);
    put16(blockAlign);
    put16(16);
    f.write("data", 4);
    put32(bytes);
    for (std::uint32_t i = 0; i < frames * channels; ++i)
        put16(0); // silence
    f.close();
    return static_cast<bool>(f);
}

} // namespace

TEST_CASE("failed crossfade preload keeps the cursor on the unreadable track",
          "[engine_gapless][crossfade]") {
    namespace fs = std::filesystem;
    const fs::path dir = tempDirPath("xf_preload");
    const fs::path wav = dir / "silence0.wav";
    REQUIRE(writeSilentWav(wav, 2));

    const std::string dbPath = tempDbPath("xf_preload").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<Storage>(std::move(dbRes.value()));
    int64_t ids[3] = {0, 0, 0};
    const std::string paths[3] = {kanariv::utils::detail::pathToUtf8(wav),
                                  kanariv::utils::detail::pathToUtf8(dir / "missing1.wav"),
                                  kanariv::utils::detail::pathToUtf8(dir / "missing2.wav")};
    for (int i = 0; i < 3; ++i) {
        kanariv::types::TrackRow t;
        t.path = paths[i];
        t.duration = i == 0 ? 2.0 : 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<std::uint8_t>(0xE8 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        ids[i] = *r;
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }

    std::mutex logMutex;
    std::vector<std::string> logs;
    Logger logger(
        [&](LogLevel, std::string_view msg) {
            std::lock_guard<std::mutex> lk(logMutex);
            logs.emplace_back(msg);
        },
        LogLevel::Trace);
    const auto sawLog = [&](std::string_view needle) {
        std::lock_guard<std::mutex> lk(logMutex);
        for (const auto& line : logs)
            if (line.find(needle) != std::string::npos)
                return true;
        return false;
    };

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.crossfadeMs = 300; // crossfade window; its preload is what we test
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    cfg.logger = &logger;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == ids[0]);
    const double dur = eng->currentTrack().durationSeconds();
    REQUIRE(dur > 1.0);
    // Enter the crossfade window so engineTick arms the preload of the
    // unreadable second entry.
    REQUIRE(eng->seek(dur - 0.1).has_value());
    busyWaitUntil([&] { return sawLog("crossfade preload failed"); },
                  std::chrono::milliseconds(3000), std::chrono::milliseconds(20));
    REQUIRE(sawLog("crossfade preload failed"));
    REQUIRE(!sawLog("crossfade armed"));

    // The preload failed, so nothing was committed: still on the outgoing
    // track and the persisted current_entry_id still points at the first entry.
    REQUIRE(eng->currentTrack().id() == ids[0]);
    const auto persisted = sharedDb->queues().getQueueState(1);
    REQUIRE(persisted.has_value());
    REQUIRE(persisted->current_entry_id > 0);
    const auto persistedEntry = sharedDb->queues().getQueueEntry(1, persisted->current_entry_id);
    REQUIRE(persistedEntry.has_value());
    REQUIRE(persistedEntry->track_id == ids[0]);

    // The next explicit advance targets the unreadable entry and fails with
    // NotFound instead of skipping to the third one.
    auto nextRes = eng->next();
    REQUIRE(!nextRes.has_value());
    REQUIRE(nextRes.error().code == StatusCode::NotFound);
    eng.reset();
    safeRemoveDb(dbPath);
}

namespace {

/// @brief Builds a DB with two silent WAV tracks and returns their ids.
/// @details Also returns the shared DB so a test can read the persisted engine
/// state while the engine is still running (WAL allows concurrent readers).
struct TwoSilentTracks {
    std::shared_ptr<Storage> db;
    int64_t ids[2]{0, 0};
};

TwoSilentTracks makeTwoSilentTracks(const std::filesystem::path& dir, const std::string& dbPath,
                                    double firstSec, double secondSec,
                                    std::uint8_t fingerprintBase) {
    TwoSilentTracks out;
    auto dbRes = Storage::open(dbPath);
    INFO("open Storage");
    REQUIRE(dbRes.has_value());
    out.db = std::shared_ptr<Storage>(std::move(dbRes.value()));
    REQUIRE(writeSilentWav(dir / "first.wav", firstSec));
    REQUIRE(writeSilentWav(dir / "second.wav", secondSec));
    const std::string paths[2] = {kanariv::utils::detail::pathToUtf8(dir / "first.wav"),
                                  kanariv::utils::detail::pathToUtf8(dir / "second.wav")};
    const double durations[2] = {firstSec, secondSec};
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = paths[i];
        t.duration = durations[i];
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<std::uint8_t>(fingerprintBase + i * 16 + b);
        auto r = out.db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        out.ids[i] = *r;
        REQUIRE(out.db->queues().queueEnqueue(1, *r, -1).has_value());
    }
    return out;
}

} // namespace

TEST_CASE("crossfade completion publishes the incoming track", "[engine_gapless][crossfade]") {
    namespace fs = std::filesystem;
    const fs::path dir = tempDirPath("xf_publish");
    const std::string dbPath = tempDbPath("xf_publish").string();
    TwoSilentTracks tracks = makeTwoSilentTracks(dir, dbPath, 1.0, 2.0, 0x10);
    const int64_t* ids = tracks.ids;

    std::mutex startedMutex;
    std::vector<int64_t> started;
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.crossfadeMs = 100; // crossfade window
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    cfg.callbacks.on_track_started = [&](int64_t id) {
        std::lock_guard<std::mutex> lk(startedMutex);
        started.push_back(id);
    };
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(tracks.db)).has_value());
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == ids[0]);
    const double dur = eng->currentTrack().durationSeconds();
    REQUIRE(dur == Catch::Approx(1.0).margin(0.01));
    // Enter the crossfade window (remaining <= crossfadeMs).
    REQUIRE(eng->seek(dur - 0.05).has_value());
    busyWaitUntil([&] { return eng->currentTrack().id() == ids[1]; },
                  std::chrono::milliseconds(5000), std::chrono::milliseconds(20));
    // E3: completion publishes the incoming track instead of leaving
    // currentTrack_/duration_ describing the outgoing one.
    REQUIRE(eng->currentTrack().id() == ids[1]);
    REQUIRE(eng->currentTrack().durationSeconds() == Catch::Approx(2.0).margin(0.01));
    // The published id is visible before the decode thread pushes TrackStarted
    // (callback dispatch is a later step), so wait for the event instead of
    // racing it.
    busyWaitUntil(
        [&] {
            std::lock_guard<std::mutex> lk(startedMutex);
            return std::find(started.begin(), started.end(), ids[1]) != started.end();
        },
        std::chrono::milliseconds(3000), std::chrono::milliseconds(20));
    {
        std::lock_guard<std::mutex> lk(startedMutex);
        REQUIRE(std::find(started.begin(), started.end(), ids[1]) != started.end());
    }
    // The same publication persists the new current_entry_id in queue state.
    const auto persistedIncoming = [&]() {
        const auto st = tracks.db->queues().getQueueState(1);
        if (!st || st->current_entry_id == 0)
            return false;
        const auto e = tracks.db->queues().getQueueEntry(1, st->current_entry_id);
        return e && e->track_id == ids[1];
    };
    busyWaitUntil(persistedIncoming, std::chrono::milliseconds(3000),
                  std::chrono::milliseconds(20));
    const auto persisted = tracks.db->queues().getQueueState(1);
    REQUIRE(persisted.has_value());
    REQUIRE(persisted->current_entry_id > 0);
    const auto persistedEntry = tracks.db->queues().getQueueEntry(1, persisted->current_entry_id);
    REQUIRE(persistedEntry.has_value());
    REQUIRE(persistedEntry->track_id == ids[1]);
    REQUIRE(persistedEntry->position == 1000000000);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("crossfade publishes when the incoming track ends before the overlap",
          "[engine_gapless][crossfade]") {
    namespace fs = std::filesystem;
    const fs::path dir = tempDirPath("xf_earlyeof");
    const std::string dbPath = tempDbPath("xf_earlyeof").string();
    // 0.2 s incoming is shorter than the 500 ms crossfade window, so the
    // incoming decoder hits EOF while the outgoing track still has frames:
    // the early-EOF completion path must publish it all the same.
    TwoSilentTracks tracks = makeTwoSilentTracks(dir, dbPath, 2.5, 0.2, 0x30);
    const int64_t* ids = tracks.ids;

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.crossfadeMs = 500;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(tracks.db)).has_value());
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == ids[0]);
    const double dur = eng->currentTrack().durationSeconds();
    REQUIRE(dur == Catch::Approx(2.5).margin(0.01));
    REQUIRE(eng->seek(dur - 0.45).has_value()); // remaining 0.45 s < window
    // The incoming track is only 0.2 s long, so under load playback can publish
    // it and finish to Stopped (currentTrackId() == 0) between poll ticks.
    // Observe the TrackStarted event instead of racing the post-EOF reset.
    std::optional<kanariv::engine::EngineEvent> startedIncoming;
    busyWaitUntil(
        [&] {
            for (const auto& ev : eng->events().drainAll()) {
                if (ev.type == kanariv::engine::EngineEventType::TrackStarted &&
                    ev.track_id == ids[1]) {
                    startedIncoming = ev;
                    return true;
                }
            }
            return false;
        },
        std::chrono::milliseconds(8000), std::chrono::milliseconds(10));
    REQUIRE(startedIncoming.has_value());
    REQUIRE(startedIncoming->track_id == ids[1]);
    REQUIRE(startedIncoming->duration == Catch::Approx(0.2).margin(0.01));
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("crossfade refuses a seam whose incoming layout differs", "[engine_gapless][crossfade]") {
    namespace fs = std::filesystem;
    const fs::path dir = tempDirPath("xf_layout");
    const std::string dbPath = tempDbPath("xf_layout").string();
    // Two mismatch kinds: channel count at the same rate, and rate at the same
    // channel count. Either one would publish frames at a stride/clock the live
    // ring was not opened for.
    const bool byChannels = GENERATE(true, false);
    const fs::path firstWav = dir / "first.wav";
    const fs::path secondWav = dir / "second.wav";
    REQUIRE(writeSilentWav(firstWav, 1.0));
    REQUIRE(writeSilentWav(secondWav, 1.0, byChannels ? 2 : 1, byChannels ? 8000 : 16000));

    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<Storage>(std::move(dbRes.value()));
    int64_t ids[2]{0, 0};
    const fs::path wavs[2] = {firstWav, secondWav};
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = kanariv::utils::detail::pathToUtf8(wavs[i]);
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<std::uint8_t>(0x90 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        ids[i] = *r;
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }

    // One ordered log makes the assertion race-free: the refusal is logged by
    // the producer, the incoming start by the monitor, and the test thread may
    // run long after both. Ordering proves the refusal happened before the
    // normal advance, and the marker proves the advance did happen (a held
    // cursor would stall at end of stream instead).
    std::mutex logMutex;
    std::vector<std::string> logs;
    Logger logger(
        [&](LogLevel, std::string_view msg) {
            std::lock_guard<std::mutex> lk(logMutex);
            logs.emplace_back(msg);
        },
        LogLevel::Trace);
    const auto indexOf = [&](std::string_view needle) -> std::ptrdiff_t {
        std::lock_guard<std::mutex> lk(logMutex);
        for (std::size_t i = 0; i < logs.size(); ++i)
            if (logs[i].find(needle) != std::string::npos)
                return static_cast<std::ptrdiff_t>(i);
        return -1;
    };

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.crossfadeMs = 300;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    cfg.logger = &logger;
    cfg.callbacks.on_track_started = [&](int64_t id) {
        if (id != ids[1])
            return;
        std::lock_guard<std::mutex> lk(logMutex);
        logs.emplace_back("incoming started");
    };
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == ids[0]);
    const double dur = eng->currentTrack().durationSeconds();
    REQUIRE(dur == Catch::Approx(1.0).margin(0.01));
    // Enter the crossfade window (remaining 0.2 s <= 300 ms).
    REQUIRE(eng->seek(dur - 0.2).has_value());
    busyWaitUntil([&] { return indexOf("crossfade refused") >= 0; },
                  std::chrono::milliseconds(3000), std::chrono::milliseconds(10));
    REQUIRE(indexOf("crossfade refused") >= 0);
    REQUIRE(indexOf("crossfade armed") < 0);
    // A refusal is a policy outcome, not a preload failure: the entry is
    // readable, so the cursor may not be left behind for a retry.
    REQUIRE(indexOf("crossfade preload failed") < 0);

    // The seam completes through the normal advance, which reopens the graph
    // at the incoming track's own layout (the refused overlap never publishes).
    busyWaitUntil([&] { return indexOf("incoming started") >= 0; }, std::chrono::milliseconds(5000),
                  std::chrono::milliseconds(10));
    REQUIRE(indexOf("incoming started") >= 0);
    REQUIRE(indexOf("crossfade refused") < indexOf("incoming started"));
    REQUIRE(eng->currentTrack().id() == ids[1]);
    REQUIRE(eng->currentTrack().durationSeconds() == Catch::Approx(1.0).margin(0.01));
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("inter-track gap holds real silence before the next track", "[engine_gapless][gap]") {
    namespace fs = std::filesystem;
    const fs::path dir = tempDirPath("gap_silence");
    const std::string dbPath = tempDbPath("gap_silence").string();
    // 1 s outgoing, 5 s incoming. The gap must delay the transition past the
    // outgoing tail; a gapless pre-roll would start the next track ~300 ms
    // before EOF instead, so the lower bound is what distinguishes them.
    TwoSilentTracks tracks = makeTwoSilentTracks(dir, dbPath, 1.0, 5.0, 0x70);
    const int64_t* ids = tracks.ids;

    std::mutex startedMutex;
    std::vector<int64_t> started;
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    cfg.crossfadeMs = 0;
    cfg.interTrackGapMs = 1200;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    cfg.callbacks.on_track_started = [&](int64_t id) {
        std::lock_guard<std::mutex> lk(startedMutex);
        started.push_back(id);
    };
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(tracks.db)).has_value());
    const auto t0 = std::chrono::steady_clock::now();
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == ids[0]);
    // currentTrackId is published a few instructions before on_track_started
    // fires, so polling the atomic alone can return early under load; wait on
    // the callback and then read the clock.
    const auto incomingStarted = [&]() {
        std::lock_guard<std::mutex> lk(startedMutex);
        return std::find(started.begin(), started.end(), ids[1]) != started.end();
    };
    busyWaitUntil(incomingStarted, std::chrono::milliseconds(8000), std::chrono::milliseconds(10));
    const auto elapsed = std::chrono::steady_clock::now() - t0;
    REQUIRE(incomingStarted());
    REQUIRE(eng->currentTrack().id() == ids[1]);
    // 1.0 s of audio + 1.2 s of silence, minus scheduling slack.
    REQUIRE(elapsed >= std::chrono::milliseconds(1900));
    REQUIRE(eng->currentTrack().durationSeconds() == Catch::Approx(5.0).margin(0.01));
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("a track change cancels an armed crossfade", "[engine_gapless][crossfade]") {
    namespace fs = std::filesystem;
    const fs::path dir = tempDirPath("xf_cancel");
    const std::string dbPath = tempDbPath("xf_cancel").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<Storage>(std::move(dbRes.value()));
    int64_t ids[3] = {0, 0, 0};
    // Lengths: outgoing 3 s, preloaded 8 s, skipped-to 8 s. The preloaded and
    // skipped-to tracks must not enter their own crossfade window (remaining
    // <= 2 s) during the 2.5 s observation, so a stale publication is stable
    // and cannot self-correct.
    const double secs[3] = {3.0, 8.0, 8.0};
    for (int i = 0; i < 3; ++i) {
        const fs::path wav = dir / ("track" + std::to_string(i) + ".wav");
        REQUIRE(writeSilentWav(wav, secs[i]));
        kanariv::types::TrackRow t;
        t.path = kanariv::utils::detail::pathToUtf8(wav);
        t.duration = secs[i];
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<std::uint8_t>(0x58 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        ids[i] = *r;
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }

    std::mutex logMutex;
    std::vector<std::string> logs;
    Logger logger(
        [&](LogLevel, std::string_view msg) {
            std::lock_guard<std::mutex> lk(logMutex);
            logs.emplace_back(msg);
        },
        LogLevel::Trace);
    const auto sawLog = [&](std::string_view needle) {
        std::lock_guard<std::mutex> lk(logMutex);
        for (const auto& line : logs)
            if (line.find(needle) != std::string::npos)
                return true;
        return false;
    };

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.gaplessMs = 300;
    // A 2 s overlap cannot finish quickly: the decode thread may only run
    // ~1 s (8192 frames at 8 kHz) ahead of the consuming output, so the
    // transition stays in flight for roughly a second after it is armed.
    cfg.crossfadeMs = 2000;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    cfg.logger = &logger;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == ids[0]);
    // Remaining 2.5 s: an engine tick arms the overlap ~0.5 s from now.
    REQUIRE(eng->seek(eng->currentTrack().durationSeconds() - 2.5).has_value());
    busyWaitUntil([&] { return sawLog("crossfade armed"); }, std::chrono::milliseconds(3000),
                  std::chrono::milliseconds(10));
    REQUIRE(sawLog("crossfade armed"));
    REQUIRE(eng->currentTrack().id() == ids[0]);

    // Skip forward while the overlap is in flight: the preloaded track must not
    // survive into the new track or be published over it later. A stale
    // preload would complete its remaining ~2 s of mixing and publish ids[1].
    REQUIRE(eng->next().has_value());
    REQUIRE(eng->currentTrack().id() == ids[2]);
    // A stale preload would finish its remaining ~2 s of mixing and publish
    // ids[1]; the real track keeps playing for the whole observation.
    busyWaitUntil(
        [&] {
            return eng->currentTrack().positionSeconds() >= 2.0 ||
                   eng->currentTrack().id() != ids[2];
        },
        std::chrono::milliseconds(5000), std::chrono::milliseconds(10));
    REQUIRE(eng->currentTrack().id() == ids[2]);
    REQUIRE(eng->currentTrack().positionSeconds() >= 2.0);
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Playing);
    eng.reset();
    safeRemoveDb(dbPath);
}
