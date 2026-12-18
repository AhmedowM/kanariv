#include <sqlite3.h>

#include <atomic>
#include <catch2/catch_test_macros.hpp>
#include <chrono>
#include <common.hpp>
#include <cstdint>
#include <engine/engine_access.hpp>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <memory>
#include <string>
#include <string_view>
#include <support/engine_test_helpers.hpp>
#include <thread>
#include <utility>
#include <vector>
using namespace kanariv::storage;
using namespace kanariv::engine;
using namespace kanariv::utils;
using namespace kanariv::test_helpers;

TEST_CASE("engine state save and load roundtrip", "[engine_state]") {
    std::string dbPath = tempDbPath("eng_state_rt").string();
    {
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());
        for (int i = 0; i < 2; ++i) {
            kanariv::types::TrackRow t;
            t.path = ensureSilentWav("state" + std::to_string(i) + ".wav");
            t.duration = 1.0;
            for (int b = 0; b < 32; ++b)
                t.fingerprint[b] = (uint8_t)(0xA0 + i * 16 + b);
            auto r = db->tracks().insertTrack(t);
            REQUIRE(r.has_value());
            REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
        }
        kanariv::engine::EngineConfig cfg;
        cfg.enableMonitorThread = false;
        cfg.useNullBackend = true;
        auto eRes = Engine::create(cfg);
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                       std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                    .has_value());
        REQUIRE(
            eng->queueManager().setShuffle(eng->queueManager().activeQueueId(), true).has_value());
        REQUIRE(eng->queueManager()
                    .setRepeat(eng->queueManager().activeQueueId(), kanariv::types::RepeatMode::All)
                    .has_value());
        REQUIRE(eng->setVolume(0.42f).has_value());
        REQUIRE(eng->play().has_value());
        // state should be persisted on shutdown
        eng->shutdown();
    }
    // verify the JSON sidecar record (v2 global state)
    const auto doc = readStateSidecar(dbPath);
    REQUIRE(doc.has_value());
    REQUIRE((*doc)["version"].getOrThrow<int>() == 2);
    const double vol = (*doc)["volume"].getOrThrow<double>();
    REQUIRE(vol > 0.41);
    REQUIRE(vol < 0.43);
    // verify per-queue state in SQLite
    {
        auto dbCheck = Storage::open(dbPath);
        REQUIRE(dbCheck.has_value());
        auto qState = (*dbCheck)->queues().getQueueState(1);
        REQUIRE(qState.has_value());
        REQUIRE(qState->shuffle_enabled);
        REQUIRE(qState->repeat_mode == kanariv::types::RepeatMode::All);
        REQUIRE(qState->current_entry_id > 0);
        REQUIRE(qState->shuffle_perm.size() == 2);
    }
    // reopen via Engine::open and verify loaded
    auto e2Res =
        openEngineWithDatabase(dbPath, kanariv::engine::EngineConfig{.enableMonitorThread = false,
                                                                     .useNullBackend = true});
    REQUIRE(e2Res.has_value());
    auto eng2 = std::move(e2Res.value());
    REQUIRE(eng2->volume() > 0.41f);
    REQUIRE(eng2->volume() < 0.43f);
    REQUIRE(eng2->queueManager().activeRepeat() == kanariv::types::RepeatMode::All);
    eng2.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine state open without file creates default", "[engine_state]") {
    std::string dbPath = tempDbPath("eng_state_default").string();
    auto eRes =
        openEngineWithDatabase(dbPath, kanariv::engine::EngineConfig{.enableMonitorThread = false,
                                                                     .useNullBackend = true});
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->volume() == 1.0f);
    // default repeat Off
    REQUIRE(eng->queueManager()
                .setRepeat(eng->queueManager().activeQueueId(), kanariv::types::RepeatMode::Off)
                .has_value());
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine state volume clamped 0-1", "[engine_state]") {
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->setVolume(2.0f).has_value());
    REQUIRE(eng->volume() == 1.0f);
    REQUIRE(eng->setVolume(-1.0f).has_value());
    REQUIRE(eng->volume() == 0.0f);
}

TEST_CASE("engine create emits lifecycle log", "[engine_state]") {
    std::vector<std::pair<LogLevel, std::string>> out;
    Logger logger(
        [&](LogLevel lvl, std::string_view msg) { out.emplace_back(lvl, std::string(msg)); },
        LogLevel::Trace);
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    cfg.logger = &logger;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    REQUIRE(out.size() == 1);
    REQUIRE(out[0].first == LogLevel::Debug);
    REQUIRE(out[0].second.find("engine created") != std::string::npos);
}

TEST_CASE("engine state shuffle toggle clears perm", "[engine_state]") {
    std::string dbPath = tempDbPath("eng_state_toggle").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("tog" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xB0 + i * 16 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                   std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                .has_value());
    REQUIRE(eng->queueManager().setShuffle(eng->queueManager().activeQueueId(), true).has_value());
    // the queue snapshot records the permutation for the two queued tracks
    const auto snap = eng->queueManager().inspectQueue(eng->queueManager().activeQueueId());
    REQUIRE(snap.has_value());
    REQUIRE(snap->state.shuffle_perm.size() == 2);
    REQUIRE(eng->queueManager().setShuffle(eng->queueManager().activeQueueId(), false).has_value());
    const auto cleared = eng->queueManager().inspectQueue(eng->queueManager().activeQueueId());
    REQUIRE(cleared.has_value());
    REQUIRE(cleared->state.shuffle_enabled == false);
    REQUIRE(cleared->state.shuffle_perm.empty());
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine persists resume position across restart", "[engine_state]") {
    std::string dbPath = tempDbPath("eng_state_pos").string();
    int64_t trackId = 0;
    {
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("pos.wav");
        t.duration = 10.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xC0 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        trackId = *r;
        REQUIRE(db->queues().queueEnqueue(1, trackId, -1).has_value());

        kanariv::engine::EngineConfig cfg;
        cfg.enableMonitorThread = false;
        cfg.useNullBackend = true;
        auto eRes = Engine::create(cfg);
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                       std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                    .has_value());
        REQUIRE(eng->play().has_value());
        REQUIRE(eng->seek(4.0).has_value());
        REQUIRE(eng->currentTrack().positionSeconds() > 3.9);
        eng->shutdown();
    }
    {
        auto dbCheck = Storage::open(dbPath);
        REQUIRE(dbCheck.has_value());
        auto qState = (*dbCheck)->queues().getQueueState(1);
        REQUIRE(qState.has_value());
        REQUIRE(qState->position_ms >= 3900);
        REQUIRE(qState->position_ms <= 4500);
        REQUIRE(qState->current_entry_id > 0);
        auto entry = (*dbCheck)->queues().getQueueEntry(1, qState->current_entry_id);
        REQUIRE(entry.has_value());
        REQUIRE(entry->track_id == trackId);
    }
    {
        auto eRes = openEngineWithDatabase(
            dbPath,
            kanariv::engine::EngineConfig{.enableMonitorThread = false, .useNullBackend = true});
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
        REQUIRE(eng->currentTrack().id() == trackId);
        REQUIRE(eng->currentTrack().positionSeconds() > 3.9);
        REQUIRE(eng->currentTrack().positionSeconds() <= 4.5);
    }
    safeRemoveDb(dbPath);
}

TEST_CASE("concurrent transport commands keep the engine usable", "[engine_state][concurrency]") {
    // E2 stress: every public transport/state call must stay safe when racing
    // the monitor and decode threads. Results are ignored per call (Busy is a
    // documented outcome under contention); the contract checked here is
    // liveness -- the engine still accepts a stop and a fresh play afterwards.
    std::string dbPath = tempDbPath("eng_state_stress").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<Storage>(std::move(dbRes.value()));
    for (int i = 0; i < 3; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("stress" + std::to_string(i) + ".wav");
        t.duration = 30.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<uint8_t>(0xE0 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }
    // Simulated playback keeps the stress test headless: nonexistent files
    // exercise the timer path, the locking is the same as with audio.
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = true;
    cfg.pollMs = 10;
    cfg.useNullBackend = true;
    cfg.historyThresholdPct = 100;
    cfg.historyThresholdSecs = 100;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());

    constexpr int threadCount = 4;
    constexpr int iterations = 100;
    std::atomic<bool> go{false};
    std::atomic<int> calls{0};
    std::vector<std::thread> threads;
    threads.reserve(threadCount);
    for (int t = 0; t < threadCount; ++t) {
        threads.emplace_back([&, t] {
            while (!go.load(std::memory_order_acquire))
                std::this_thread::yield();
            for (int i = 0; i < iterations; ++i) {
                switch ((i + t * 3) % 11) {
                case 0:
                    (void)eng->play();
                    break;
                case 1:
                    (void)eng->next();
                    break;
                case 2:
                    (void)eng->prev();
                    break;
                case 3:
                    (void)eng->stop();
                    break;
                case 4:
                    (void)eng->pause();
                    break;
                case 5:
                    (void)eng->resume();
                    break;
                case 6:
                    (void)eng->setVolume((i % 10) / 10.0f);
                    break;
                case 7:
                    (void)eng->queueManager().setShuffle(eng->queueManager().activeQueueId(),
                                                         (i % 2) == 0);
                    break;
                case 8:
                    (void)eng->queueManager().setRepeat(eng->queueManager().activeQueueId(),
                                                        i % 3 == 0 ? kanariv::types::RepeatMode::Off
                                                        : i % 3 == 1
                                                            ? kanariv::types::RepeatMode::All
                                                            : kanariv::types::RepeatMode::One);
                    break;
                case 9:
                    (void)eng->currentTrack().positionSeconds();
                    (void)eng->currentTrack().durationSeconds();
                    break;
                default:
                    (void)eng->currentTrack().id();
                    (void)eng->playbackState();
                    break;
                }
                calls.fetch_add(1, std::memory_order_relaxed);
                // Read-side calls run concurrently with every writer above.
                (void)eng->playbackState();
                (void)eng->currentTrack().id();
            }
        });
    }
    go.store(true, std::memory_order_release);
    for (auto& th : threads)
        th.join();
    REQUIRE(calls.load() == threadCount * iterations);
    // Still usable after the storm: stop, start again, stop again.
    REQUIRE(eng->stop().has_value());
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Playing);
    REQUIRE(eng->stop().has_value());
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("explicit stop clears the resume position", "[engine_state]") {
    std::string dbPath = tempDbPath("eng_state_stop_pos").string();
    {
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("stop_pos.wav");
        t.duration = 10.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xD0 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());

        kanariv::engine::EngineConfig cfg;
        cfg.enableMonitorThread = false;
        cfg.useNullBackend = true;
        auto eRes = Engine::create(cfg);
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                       std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                    .has_value());
        REQUIRE(eng->play().has_value());
        REQUIRE(eng->seek(4.0).has_value());
        REQUIRE(eng->stop().has_value());
        REQUIRE(eng->currentTrack().positionSeconds() == 0.0);
        eng->shutdown();
    }
    {
        auto eRes = openEngineWithDatabase(
            dbPath,
            kanariv::engine::EngineConfig{.enableMonitorThread = false, .useNullBackend = true});
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        REQUIRE(eng->currentTrack().positionSeconds() == 0.0);
    }
    safeRemoveDb(dbPath);
}

TEST_CASE("suspended track rejects resume play and seek", "[engine_state]") {
    std::string dbPath = tempDbPath("eng_state_suspended").string();
    {
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("suspended.wav");
        t.duration = 10.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xE0 + b);
        auto r = db->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        t.id = *r;
        REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());

        kanariv::engine::EngineConfig cfg;
        cfg.enableMonitorThread = false;
        cfg.useNullBackend = true;
        auto eRes = Engine::create(cfg);
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                       std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                    .has_value());
        REQUIRE(eng->play().has_value());
        REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Playing);
        busyWaitUntil([&] { return eng->currentTrack().positionSeconds() > 0.05; },
                      std::chrono::milliseconds(1500), std::chrono::milliseconds(20));
        const double before = eng->currentTrack().positionSeconds();
        REQUIRE(before > 0.05);

        // A tag write releases the file: transport keeps reporting Paused, the
        // position freezes at the live value, and nothing may claim playback.
        REQUIRE(kanariv::engine::detail::EngineAccess::suspendCurrentTrack(*eng).has_value());
        REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Paused);
        const double frozen = eng->currentTrack().positionSeconds();
        REQUIRE(frozen >= before);
        std::this_thread::sleep_for(std::chrono::milliseconds(80));
        REQUIRE(eng->currentTrack().positionSeconds() == frozen);

        auto resumed = eng->resume();
        REQUIRE(!resumed.has_value());
        REQUIRE(resumed.error().code == StatusCode::State);
        auto played = eng->play();
        REQUIRE(!played.has_value());
        REQUIRE(played.error().code == StatusCode::State);
        auto sought = eng->seek(1.0);
        REQUIRE(!sought.has_value());
        REQUIRE(sought.error().code == StatusCode::State);
        REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Paused);
        REQUIRE(eng->currentTrack().positionSeconds() == frozen);

        // The reopen ends the suspension and restores playback at the captured
        // offset (the service's resumeAfterTagWrite path).
        REQUIRE(kanariv::engine::detail::EngineAccess::resumeAfterTagWrite(*eng, t, 2.0, false)
                    .has_value());
        REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Playing);
        REQUIRE(eng->currentTrack().positionSeconds() >= 2.0);
        // The suspension ended with the reopen: an ordinary pause/resume pair
        // works again.
        REQUIRE(eng->pause().has_value());
        REQUIRE(eng->resume().has_value());
        REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Playing);
        eng->shutdown();
    }
    safeRemoveDb(dbPath);
}

TEST_CASE("QueueManager rolls back in-memory state when storage update fails",
          "[engine_state][rollback]") {
    const std::string dbPath = tempDbPath("eng_q_rollback").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    kanariv::types::TrackRow t;
    t.path = ensureSilentWav("rb.wav");
    t.duration = 2.0;
    for (int b = 0; b < 32; ++b)
        t.fingerprint[b] = static_cast<uint8_t>(0x51 + b);
    auto tid = sharedDb->tracks().insertTrack(t);
    REQUIRE(tid.has_value());
    REQUIRE(sharedDb->queues().queueEnqueue(1, *tid, -1).has_value());

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());

    REQUIRE_FALSE(eng->queueManager().activeShuffle());
    REQUIRE(eng->queueManager().activeRepeat() == kanariv::types::RepeatMode::Off);

    // Inject a SQLite trigger that aborts any UPDATE on queues.
    {
        sqlite3* raw = nullptr;
        REQUIRE(sqlite3_open(dbPath.c_str(), &raw) == SQLITE_OK);
        char* err = nullptr;
        const int rc = sqlite3_exec(raw,
                                    "CREATE TRIGGER fail_queues_update BEFORE UPDATE ON queues "
                                    "BEGIN SELECT RAISE(ABORT, 'injected storage error'); END;",
                                    nullptr, nullptr, &err);
        if (err)
            sqlite3_free(err);
        REQUIRE(rc == SQLITE_OK);
        sqlite3_close(raw);
    }

    auto shufRes = eng->queueManager().setShuffle(1, true);
    REQUIRE_FALSE(shufRes.has_value());
    CHECK_FALSE(eng->queueManager().activeShuffle());

    auto repRes = eng->queueManager().setRepeat(1, kanariv::types::RepeatMode::All);
    REQUIRE_FALSE(repRes.has_value());
    CHECK(eng->queueManager().activeRepeat() == kanariv::types::RepeatMode::Off);

    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine 5s playback checkpoint persists position_ms via tick",
          "[engine_state][checkpoint]") {
    const std::string dbPath = tempDbPath("eng_q_checkpoint").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    kanariv::types::TrackRow t;
    t.path = ensureSilentWav("chk.wav");
    t.duration = 10.0;
    for (int b = 0; b < 32; ++b)
        t.fingerprint[b] = static_cast<uint8_t>(0x61 + b);
    auto tid = sharedDb->tracks().insertTrack(t);
    REQUIRE(tid.has_value());
    REQUIRE(sharedDb->queues().queueEnqueue(1, *tid, -1).has_value());

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());

    REQUIRE(eng->play().has_value());
    REQUIRE(eng->seek(3.0).has_value());

    // Wait just over the 5-second checkpoint interval and tick.
    std::this_thread::sleep_for(std::chrono::milliseconds(5100));
    REQUIRE(eng->tick().has_value());

    auto qState = sharedDb->queues().getQueueState(1);
    REQUIRE(qState.has_value());
    CHECK(qState->position_ms >= 3000);

    eng.reset();
    safeRemoveDb(dbPath);
}
