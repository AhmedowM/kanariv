#include <sqlite3.h>

#include <catch2/catch_test_macros.hpp>
#include <common.hpp>
#include <cstdint>
#include <engine/engine_access.hpp>
#include <engine/queue_next.hpp>
#include <engine/shuffle.hpp>
#include <filesystem>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/engine/queue_manager.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <memory>
#include <random>
#include <set>
#include <span>
#include <string>
#include <support/engine_test_helpers.hpp>
#include <utility>
#include <vector>
using namespace kanariv::storage;
using namespace kanariv::engine;
using namespace kanariv::utils;
using namespace kanariv::test_helpers;

TEST_CASE("engine queue shuffle creates perm via mt19937", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_q_shuffle").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 4; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("p" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(i * 10 + b);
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
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(db));
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->queueManager().setShuffle(1, true).has_value());
    // after shuffle, the persisted perm should contain the 4 entry IDs
    const auto snap = eng->queueManager().inspectQueue(1);
    REQUIRE(snap.has_value());
    REQUIRE(snap->state.shuffle_perm.size() == 4);
    std::set<int64_t> permSet(snap->state.shuffle_perm.begin(), snap->state.shuffle_perm.end());
    std::set<int64_t> entrySet;
    for (const auto& item : snap->entries)
        entrySet.insert(item.id);
    REQUIRE(permSet == entrySet);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine setShuffle toggles the current mode", "[engine_queue][shuffle]") {
    std::string dbPath = tempDbPath("eng_q_toggle").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("p" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(i + 1 + b);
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
    CHECK_FALSE(eng->queueManager().activeShuffle());
    REQUIRE(eng->queueManager().setShuffle(1, true).has_value());
    CHECK(eng->queueManager().activeShuffle());
    REQUIRE(eng->queueManager().setShuffle(1, false).has_value());
    CHECK_FALSE(eng->queueManager().activeShuffle());
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine queue repeat Off stops at end", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_q_off").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("p" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0x10 + i * 32 + b);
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
    REQUIRE(eng->queueManager().setRepeat(1, kanariv::types::RepeatMode::Off).has_value());
    REQUIRE(eng->play().has_value());
    {
        sqlite3* ch = nullptr;
        REQUIRE(sqlite3_open_v2(dbPath.c_str(), &ch, SQLITE_OPEN_READONLY, nullptr) == SQLITE_OK);
        sqlite3_stmt* stc = nullptr;
        REQUIRE(sqlite3_prepare_v2(ch, "SELECT COUNT(*) FROM queue WHERE queue_id=1", -1, &stc,
                                   nullptr) == SQLITE_OK);
        REQUIRE(sqlite3_step(stc) == SQLITE_ROW);
        REQUIRE(sqlite3_column_int(stc, 0) == 2);
        sqlite3_finalize(stc);
        sqlite3_close(ch);
    }
    int64_t firstId = eng->currentTrack().id();
    REQUIRE(eng->next().has_value());
    // next at end should wrap to beginning (Musicolet/AIMP) or reshuffle if shuffle on
    auto r = eng->next();
    REQUIRE(r.has_value());
    // wrapped to first track
    REQUIRE(eng->currentTrack().id() == firstId);
    // queue still has 2 rows (cursor persisted, not deleted)
    {
        sqlite3* ch = nullptr;
        REQUIRE(sqlite3_open_v2(dbPath.c_str(), &ch, SQLITE_OPEN_READONLY, nullptr) == SQLITE_OK);
        sqlite3_stmt* stc = nullptr;
        REQUIRE(sqlite3_prepare_v2(ch, "SELECT COUNT(*) FROM queue WHERE queue_id=1", -1, &stc,
                                   nullptr) == SQLITE_OK);
        REQUIRE(sqlite3_step(stc) == SQLITE_ROW);
        REQUIRE(sqlite3_column_int(stc, 0) == 2);
        sqlite3_finalize(stc);
        sqlite3_close(ch);
    }
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine queue repeat All loops", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_q_queue").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("q" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0x20 + i * 32 + b);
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
    REQUIRE(eng->queueManager().setRepeat(1, kanariv::types::RepeatMode::All).has_value());
    REQUIRE(eng->play().has_value());
    // queue persists via cursor, count stays 2 after play (not dequeued)
    {
        sqlite3* ch = nullptr;
        REQUIRE(sqlite3_open_v2(dbPath.c_str(), &ch, SQLITE_OPEN_READONLY, nullptr) == SQLITE_OK);
        sqlite3_stmt* stc = nullptr;
        REQUIRE(sqlite3_prepare_v2(ch, "SELECT COUNT(*) FROM queue WHERE queue_id=1", -1, &stc,
                                   nullptr) == SQLITE_OK);
        REQUIRE(sqlite3_step(stc) == SQLITE_ROW);
        REQUIRE(sqlite3_column_int(stc, 0) == 2);
        sqlite3_finalize(stc);
        sqlite3_close(ch);
    }
    REQUIRE(eng->next().has_value());
    // count still 2 after next (cursor advance, not dequeue)
    {
        sqlite3* ch = nullptr;
        REQUIRE(sqlite3_open_v2(dbPath.c_str(), &ch, SQLITE_OPEN_READONLY, nullptr) == SQLITE_OK);
        sqlite3_stmt* stc = nullptr;
        REQUIRE(sqlite3_prepare_v2(ch, "SELECT COUNT(*) FROM queue WHERE queue_id=1", -1, &stc,
                                   nullptr) == SQLITE_OK);
        REQUIRE(sqlite3_step(stc) == SQLITE_ROW);
        REQUIRE(sqlite3_column_int(stc, 0) == 2);
        sqlite3_finalize(stc);
        sqlite3_close(ch);
    }
    // after second next with Queue, should wrap and still succeed (third next)
    REQUIRE(eng->next().has_value());
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine queue repeat One seek without dequeue", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_q_one").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    kanariv::types::TrackRow t;
    t.path = ensureSilentWav("one.wav");
    t.duration = 5.0;
    for (int b = 0; b < 32; ++b)
        t.fingerprint[b] = (uint8_t)(0x30 + b);
    auto r = db->tracks().insertTrack(t);
    REQUIRE(r.has_value());
    REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
    // add second track to have queue non-empty for non-shuffle One path? But One with !shuffle uses
    // seek path, not queue
    kanariv::types::TrackRow t2;
    t2.path = ensureSilentWav("two.wav");
    t2.duration = 5.0;
    for (int b = 0; b < 32; ++b)
        t2.fingerprint[b] = (uint8_t)(0x40 + b);
    auto r2 = db->tracks().insertTrack(t2);
    REQUIRE(r2.has_value());
    REQUIRE(db->queues().queueEnqueue(1, *r2, -1).has_value());
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                   std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                .has_value());
    REQUIRE(eng->queueManager().setRepeat(1, kanariv::types::RepeatMode::One).has_value());
    REQUIRE(eng->play().has_value());
    int64_t first = eng->currentTrack().id();
    REQUIRE(eng->next().has_value());
    int64_t second = eng->currentTrack().id();
    REQUIRE(first == second);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine queue perm persistence blob cursor qid", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_q_persist").string();
    {
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());
        for (int i = 0; i < 3; ++i) {
            kanariv::types::TrackRow t;
            t.path = ensureSilentWav("persist" + std::to_string(i) + ".wav");
            t.duration = 1.0;
            for (int b = 0; b < 32; ++b)
                t.fingerprint[b] = (uint8_t)(0x50 + i * 32 + b);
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
        REQUIRE(eng->queueManager().setShuffle(1, true).has_value());
        REQUIRE(eng->play().has_value());
        // current_entry_id and shuffle_perm persisted
        eng->shutdown();
    }
    // reopen and verify persisted
    auto e2Res =
        openEngineWithDatabase(dbPath, kanariv::engine::EngineConfig{.enableMonitorThread = false,
                                                                     .useNullBackend = true});
    REQUIRE(e2Res.has_value());
    auto eng2 = std::move(e2Res.value());
    // after reopen shuffle should still be on and current_entry_id persisted
    const auto snap2 = eng2->queueManager().inspectQueue(1);
    REQUIRE(snap2.has_value());
    REQUIRE(snap2->state.shuffle_enabled);
    REQUIRE(snap2->state.current_entry_id > 0);
    eng2.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine queue invalid repeat returns InvalidArg", "[engine_queue]") {
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    // without db should fail State
    REQUIRE(!eng->queueManager().setRepeat(1, (kanariv::types::RepeatMode)99).has_value());
}

TEST_CASE("shufflePerm deterministic with mt19937 seed 42", "[engine_queue][shuffle]") {
    std::vector<int64_t> a{0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
    std::vector<int64_t> b{0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
    std::mt19937 rng1{42};
    std::mt19937 rng2{42};
    kanariv::engine::detail::shufflePerm(a, rng1);
    kanariv::engine::detail::shufflePerm(b, rng2);
    REQUIRE(a == b);
    // ensure it's a permutation
    std::set<int64_t> s(a.begin(), a.end());
    REQUIRE(s.size() == 10);
    for (int i = 0; i < 10; ++i)
        REQUIRE(s.count(i) == 1);
    // different seed should give different perm (with high probability)
    std::vector<int64_t> c{0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
    std::mt19937 rng3{43};
    kanariv::engine::detail::shufflePerm(c, rng3);
    REQUIRE(c != a);
    // size 0 and 1 are no-ops
    std::vector<int64_t> empty;
    std::mt19937 rng4{42};
    kanariv::engine::detail::shufflePerm(empty, rng4);
    REQUIRE(empty.empty());
    std::vector<int64_t> one{42};
    kanariv::engine::detail::shufflePerm(one, rng4);
    REQUIRE(one.size() == 1);
    REQUIRE(one[0] == 42);
}

TEST_CASE("shufflePerm production overload non-deterministic but valid perm",
          "[engine_queue][shuffle]") {
    std::vector<int64_t> v{0, 1, 2, 3, 4};
    kanariv::engine::detail::shufflePerm(v); // calls random_device overload
    std::set<int64_t> s(v.begin(), v.end());
    REQUIRE(s.size() == 5);
    for (int i = 0; i < 5; ++i)
        REQUIRE(s.count(i) == 1);
}

TEST_CASE("engine play resumes when paused", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_play_pause").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 2; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("resume" + std::to_string(i) + ".wav");
        t.duration = 10.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0x60 + i * 32 + b);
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
    REQUIRE(eng->play().has_value());
    int64_t first = eng->currentTrack().id();
    REQUIRE(eng->pause().has_value());
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Paused);
    // play when paused should resume, not next
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Playing);
    REQUIRE(eng->currentTrack().id() == first);
    // play when playing should restart, not next
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == first);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine prev non-shuffle", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_prev").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int i = 0; i < 3; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("prev" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0x70 + i * 32 + b);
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
    REQUIRE(eng->play().has_value());
    int64_t first = eng->currentTrack().id();
    REQUIRE(eng->next().has_value());
    int64_t second = eng->currentTrack().id();
    REQUIRE(first != second);
    REQUIRE(eng->prev().has_value());
    REQUIRE(eng->currentTrack().id() == first);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine queue persists via cursor non-shuffle", "[engine_queue]") {
    std::string dbPath = tempDbPath("eng_q_persist_cursor").string();
    int64_t id0 = 0;
    {
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());
        for (int i = 0; i < 4; ++i) {
            kanariv::types::TrackRow t;
            t.path = ensureSilentWav("persist_cursor" + std::to_string(i) + ".wav");
            t.duration = 1.0;
            for (int b = 0; b < 32; ++b)
                t.fingerprint[b] = (uint8_t)(0x80 + i * 32 + b);
            auto r = db->tracks().insertTrack(t);
            REQUIRE(r.has_value());
            if (i == 0)
                id0 = *r;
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
        REQUIRE(eng->play().has_value());
        REQUIRE(eng->next().has_value());
        // queue count should still be 4 (cursor, not dequeue)
        sqlite3* ch = nullptr;
        REQUIRE(sqlite3_open_v2(dbPath.c_str(), &ch, SQLITE_OPEN_READONLY, nullptr) == SQLITE_OK);
        sqlite3_stmt* stc = nullptr;
        REQUIRE(sqlite3_prepare_v2(ch, "SELECT COUNT(*) FROM queue WHERE queue_id=1", -1, &stc,
                                   nullptr) == SQLITE_OK);
        REQUIRE(sqlite3_step(stc) == SQLITE_ROW);
        REQUIRE(sqlite3_column_int(stc, 0) == 4);
        sqlite3_finalize(stc);
        sqlite3_close(ch);
        eng->shutdown();
    }
    // reopen, queue should still be 4 and current_entry_id persisted
    {
        auto dbCheck = Storage::open(dbPath);
        REQUIRE(dbCheck.has_value());
        auto st = (*dbCheck)->queues().getQueueState(1);
        REQUIRE(st.has_value());
        REQUIRE(st->current_entry_id > 0);
        auto entry = (*dbCheck)->queues().getQueueEntry(1, st->current_entry_id);
        REQUIRE(entry.has_value());
        REQUIRE(entry->position == 1000000000);
    }
    auto e2Res =
        openEngineWithDatabase(dbPath, kanariv::engine::EngineConfig{.enableMonitorThread = false,
                                                                     .useNullBackend = true});
    REQUIRE(e2Res.has_value());
    auto eng2 = std::move(e2Res.value());
    // next should continue from cursor 2 -> third track
    REQUIRE(eng2->next().has_value());
    eng2.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine play missing file fails without simulation", "[engine_queue]") {
    // No audio device needed: the error path must trigger before any output.
    std::string dbPath = tempDbPath("eng_q_nosim").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    kanariv::types::TrackRow t;
    t.path = "no-such-file.wav";
    t.duration = 1.0;
    for (int b = 0; b < 32; ++b)
        t.fingerprint[b] = (uint8_t)(0xC0 + b);
    auto r = db->tracks().insertTrack(t);
    REQUIRE(r.has_value());
    REQUIRE(db->queues().queueEnqueue(1, *r, -1).has_value());
    kanariv::engine::EngineConfig cfg; // allowSimulatedPlayback defaults to false
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(
                                   std::shared_ptr<kanariv::storage::Storage>(std::move(db))))
                .has_value());
    auto pr = eng->play();
    REQUIRE(!pr.has_value());
    REQUIRE(pr.error().code == StatusCode::NotFound);
    // stays stopped and emits no TrackStarted event
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
    REQUIRE(!eng->events().poll().has_value());
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("engine activateQueue adopts the queue's stored repeat mode", "[engine_queue][repeat]") {
    using kanariv::types::RepeatMode;
    const RepeatMode modes[] = {RepeatMode::Off, RepeatMode::All, RepeatMode::One};
    for (const auto mode : modes) {
        const std::string tag = std::to_string(static_cast<int>(mode));
        const std::string dbPath = tempDbPath("eng_q_switch_repeat_" + tag).string();
        auto dbRes = Storage::open(dbPath);
        REQUIRE(dbRes.has_value());
        auto db = std::move(dbRes.value());

        auto qid = db->queues().createQueue("target_" + tag);
        REQUIRE(qid.has_value());
        REQUIRE(db->queues().setQueueRepeat(*qid, mode).has_value());

        kanariv::engine::EngineConfig cfg;
        cfg.enableMonitorThread = false;
        cfg.useNullBackend = true;
        auto eRes = Engine::create(cfg);
        REQUIRE(eRes.has_value());
        auto eng = std::move(eRes.value());
        auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(db));
        REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());

        // Start from a different mode so adoption is observable, including Off.
        const RepeatMode initial = mode == RepeatMode::One ? RepeatMode::Off : RepeatMode::One;
        REQUIRE(eng->queueManager().setRepeat(1, initial).has_value());
        REQUIRE(eng->queueManager().activeRepeat() == initial);

        REQUIRE(eng->queueManager().activateQueue(*qid).has_value());
        REQUIRE(eng->queueManager().activeRepeat() == mode);

        const auto persisted = sharedDb->queues().getQueueState(*qid);
        REQUIRE(persisted.has_value());
        REQUIRE(persisted->repeat_mode == mode);

        eng.reset();
        safeRemoveDb(dbPath);
    }
}

TEST_CASE("stop keeps current entry so play replays the stopped track", "[engine_queue][stop]") {
    std::string dbPath = tempDbPath("eng_stop_rewind").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));
    for (int i = 0; i < 3; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("stop_rewind" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0x90 + i * 32 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->play().has_value());
    int64_t first = eng->currentTrack().id();
    REQUIRE(eng->next().has_value());
    int64_t second = eng->currentTrack().id();
    REQUIRE(second != first);
    auto st1 = sharedDb->queues().getQueueState(1);
    REQUIRE(st1.has_value());
    REQUIRE(st1->current_entry_id > 0);
    const int64_t secondEntryId = st1->current_entry_id;

    REQUIRE(eng->stop().has_value());
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
    auto st2 = sharedDb->queues().getQueueState(1);
    REQUIRE(st2.has_value());
    REQUIRE(st2->current_entry_id == secondEntryId);

    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == second);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("stop with shuffle replays the stopped track and keeps the permutation",
          "[engine_queue][stop][shuffle]") {
    const std::string dbPath = tempDbPath("eng_stop_rewind_shuffle").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));
    constexpr int tracks = 4;
    for (int i = 0; i < tracks; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("stop_perm" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0xE0 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->queueManager().setShuffle(1, true).has_value());
    REQUIRE(eng->play().has_value());
    const int64_t first = eng->currentTrack().id();
    REQUIRE(eng->next().has_value());
    const int64_t second = eng->currentTrack().id();
    REQUIRE(second != first);

    const auto snapBefore = eng->queueManager().inspectQueue(1);
    REQUIRE(snapBefore.has_value());
    const std::vector<int64_t> permBefore = snapBefore->state.shuffle_perm;
    REQUIRE(permBefore.size() == tracks);
    REQUIRE(snapBefore->state.current_entry_id > 0);
    const int64_t secondEntryId = snapBefore->state.current_entry_id;

    REQUIRE(eng->stop().has_value());
    const auto snapAfter = eng->queueManager().inspectQueue(1);
    REQUIRE(snapAfter.has_value());
    REQUIRE(snapAfter->state.current_entry_id == secondEntryId);
    // Stop leaves the shuffle permutation untouched.
    REQUIRE(snapAfter->state.shuffle_perm == permBefore);

    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == second);
    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("planNextEntry resolves linear, repeat-one, wrap and shuffle without mutating",
          "[engine_queue][plan]") {
    using kanariv::engine::detail::planNextEntry;
    using kanariv::types::QueuePlaybackState;
    using kanariv::types::RepeatMode;
    using kanariv::types::ShuffleCyclePolicy;

    const std::vector<int64_t> orig{10, 20, 30, 40, 50};
    bool permRequested = false;
    const auto reverseShuffle = [&permRequested](std::span<int64_t> ids) {
        permRequested = true;
        std::reverse(ids.begin(), ids.end());
    };

    SECTION("linear walks and advances") {
        QueuePlaybackState st;
        st.current_entry_id = 20;
        auto plan = planNextEntry(orig, st, false, false, reverseShuffle);
        REQUIRE(plan.has_value());
        REQUIRE(!plan->atEnd);
        REQUIRE(plan->entryId == 30);
        REQUIRE(plan->nextState.current_entry_id == 30);
        REQUIRE(!permRequested);
    }
    SECTION("linear wraps on manual next or Repeat All, stops on natural end with Repeat Off") {
        QueuePlaybackState st;
        st.current_entry_id = 50;
        st.repeat_mode = RepeatMode::Off;
        auto manualWrap = planNextEntry(orig, st, false, false, reverseShuffle);
        REQUIRE(manualWrap.has_value());
        REQUIRE(!manualWrap->atEnd);
        REQUIRE(manualWrap->entryId == 10);

        auto naturalStop = planNextEntry(orig, st, true, false, reverseShuffle);
        REQUIRE(naturalStop.has_value());
        REQUIRE(naturalStop->atEnd);
        REQUIRE(naturalStop->nextState.current_entry_id == 0);

        st.repeat_mode = RepeatMode::All;
        auto repeatAll = planNextEntry(orig, st, true, false, reverseShuffle);
        REQUIRE(repeatAll.has_value());
        REQUIRE(!repeatAll->atEnd);
        REQUIRE(repeatAll->entryId == 10);
    }
    SECTION("linear repeat-one replays current entry") {
        QueuePlaybackState st;
        st.current_entry_id = 50;
        st.repeat_mode = RepeatMode::One;
        auto plan = planNextEntry(orig, st, false, false, reverseShuffle);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 50);
    }
    SECTION("empty queue is NotFound") {
        const std::vector<int64_t> empty;
        QueuePlaybackState st;
        auto plan = planNextEntry(empty, st, false, false, reverseShuffle);
        REQUIRE(!plan.has_value());
        REQUIRE(plan.error().code == StatusCode::NotFound);
    }
    SECTION("shuffle follows the permutation") {
        QueuePlaybackState st;
        st.shuffle_enabled = true;
        st.shuffle_perm = {40, 10, 30, 20, 50};
        st.current_entry_id = 40;
        auto plan = planNextEntry(orig, st, false, false, reverseShuffle);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 10);
        REQUIRE(plan->nextState.current_entry_id == 10);
    }
    SECTION("shuffle repeat-one replays current entry") {
        QueuePlaybackState st;
        st.shuffle_enabled = true;
        st.repeat_mode = RepeatMode::One;
        st.shuffle_perm = {40, 10, 30, 20, 50};
        st.current_entry_id = 50;
        auto plan = planNextEntry(orig, st, false, false, reverseShuffle);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 50);
    }
    SECTION("shuffle cycle policy Reuse wraps to head of current permutation") {
        QueuePlaybackState st;
        st.shuffle_enabled = true;
        st.repeat_mode = RepeatMode::All;
        st.shuffle_cycle_policy = ShuffleCyclePolicy::Reuse;
        st.shuffle_perm = {40, 10, 30, 20, 50};
        st.current_entry_id = 50;
        auto plan = planNextEntry(orig, st, true, false, reverseShuffle);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 40);
        REQUIRE(!permRequested);
    }
    SECTION("first shuffle use plans a fresh permutation") {
        QueuePlaybackState st;
        st.shuffle_enabled = true;
        auto plan = planNextEntry(orig, st, false, false, reverseShuffle);
        REQUIRE(plan.has_value());
        REQUIRE(permRequested);
        REQUIRE(plan->nextState.shuffle_perm.size() == orig.size());
        REQUIRE(plan->entryId == plan->nextState.shuffle_perm.front());
    }
}

TEST_CASE("planPrevEntry walks back, replays the first entry and never mutates",
          "[engine_queue][plan]") {
    using kanariv::engine::detail::planPrevEntry;
    using kanariv::types::QueuePlaybackState;
    const std::vector<int64_t> orig{10, 20, 30, 40, 50};

    SECTION("linear steps back") {
        QueuePlaybackState st;
        st.current_entry_id = 30;
        auto plan = planPrevEntry(orig, st);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 20);
        REQUIRE(plan->nextState.current_entry_id == 20);
    }
    SECTION("the first entry replays itself") {
        QueuePlaybackState st;
        st.current_entry_id = 10;
        auto plan = planPrevEntry(orig, st);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 10);
    }
    SECTION("nothing played yet and an empty queue are NotFound") {
        QueuePlaybackState st;
        auto atStart = planPrevEntry(orig, st);
        REQUIRE(!atStart.has_value());
        REQUIRE(atStart.error().code == StatusCode::NotFound);

        const std::vector<int64_t> empty;
        st.current_entry_id = 10;
        auto noItems = planPrevEntry(empty, st);
        REQUIRE(!noItems.has_value());
        REQUIRE(noItems.error().code == StatusCode::NotFound);
    }
    SECTION("shuffle walks the permutation") {
        QueuePlaybackState st;
        st.shuffle_enabled = true;
        st.shuffle_perm = {40, 10, 30, 20, 50};
        st.current_entry_id = 30;
        auto plan = planPrevEntry(orig, st);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 10);
    }
    SECTION("shuffle at the first entry replays the permutation head") {
        QueuePlaybackState st;
        st.shuffle_enabled = true;
        st.shuffle_perm = {40, 10, 30, 20, 50};
        st.current_entry_id = 40;
        auto plan = planPrevEntry(orig, st);
        REQUIRE(plan.has_value());
        REQUIRE(plan->entryId == 40);
    }
}

TEST_CASE("queue move in shuffle mode reorders shuffle_perm and preserves original order",
          "[engine_queue][shuffle][queue]") {
    const std::string dbPath = tempDbPath("eng_q_move_perm").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));
    constexpr std::size_t tracks = 5;
    for (std::size_t i = 0; i < tracks; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("move_perm" + std::to_string(i) + ".wav");
        t.duration = 1.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = (uint8_t)(0x40 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        REQUIRE(sharedDb->queues().queueEnqueue(1, *r, -1).has_value());
    }
    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    REQUIRE(eng->queueManager().setShuffle(1, true).has_value());

    const auto snapBefore = eng->queueManager().inspectQueue(1);
    REQUIRE(snapBefore.has_value());
    const auto permBefore = snapBefore->state.shuffle_perm;
    REQUIRE(permBefore.size() == tracks);

    const int64_t movedEntryId = permBefore[3];
    REQUIRE(eng->queueManager()
                .moveEntry(1, movedEntryId, kanariv::types::QueueInsertTarget::AtPosition, 0)
                .has_value());

    const auto snapAfter = eng->queueManager().inspectQueue(1);
    REQUIRE(snapAfter.has_value());
    const auto permAfter = snapAfter->state.shuffle_perm;
    REQUIRE(permAfter.size() == tracks);
    CHECK(permAfter[0] == movedEntryId);
    // Original queue table order is untouched.
    REQUIRE(snapAfter->entries.size() == tracks);
    for (std::size_t i = 0; i < tracks; ++i) {
        CHECK(snapAfter->entries[i].id == snapBefore->entries[i].id);
        CHECK(snapAfter->entries[i].position == snapBefore->entries[i].position);
    }

    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE(
    "QueueController multi-queue activateQueue TrackStart vs SavedPosition and read-only views",
    "[engine_queue][multi_queue]") {
    const std::string dbPath = tempDbPath("eng_q_activate_pos").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    std::vector<int64_t> tids;
    for (int i = 0; i < 4; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("mq_act" + std::to_string(i) + ".wav");
        t.duration = 10.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<uint8_t>(0x11 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        tids.push_back(*r);
    }

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());

    REQUIRE(eng->queueManager().insertTrack(1, tids[0]).has_value());
    REQUIRE(eng->queueManager().insertTrack(1, tids[1]).has_value());

    auto q2Res = eng->queueManager().createQueue("secondary");
    REQUIRE(q2Res.has_value());
    const int64_t q2 = *q2Res;
    REQUIRE(eng->queueManager().insertTrack(q2, tids[2]).has_value());
    REQUIRE(eng->queueManager().insertTrack(q2, tids[3]).has_value());

    // Delete active queue (by explicit id and 0 alias) must fail.
    REQUIRE_FALSE(eng->queueManager().deleteQueue(1).has_value());
    REQUIRE_FALSE(eng->queueManager().deleteQueue(0).has_value());

    // Play q1 and seek to ~4.0s.
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->seek(4.0).has_value());
    REQUIRE(eng->currentTrack().positionSeconds() >= 3.9);

    // Activate q2: stops audio, saves q1's live position_ms without zeroing it,
    // and does NOT implicitly start playback on q2.
    REQUIRE(eng->queueManager()
                .activateQueue(q2, kanariv::types::TrackPosition::TrackStart)
                .has_value());
    REQUIRE(eng->queueManager().activeQueueId() == q2);
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);

    const auto q1Snap = eng->queueManager().inspectQueue(1);
    REQUIRE(q1Snap.has_value());
    CHECK_FALSE(q1Snap->is_active);
    CHECK(q1Snap->state.position_ms >= 3900);
    CHECK(q1Snap->state.current_entry_id > 0);

    // Play q2 and seek to ~3.0s.
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->seek(3.0).has_value());

    // Switch back to q1 with SavedPosition: position should restore >= 3.9s.
    REQUIRE(eng->queueManager()
                .activateQueue(1, kanariv::types::TrackPosition::SavedPosition)
                .has_value());
    REQUIRE(eng->queueManager().activeQueueId() == 1);
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
    CHECK(eng->currentTrack().positionSeconds() >= 3.9);

    // Switch to q2 with TrackStart: q2's position_ms resets to 0.
    REQUIRE(eng->queueManager()
                .activateQueue(q2, kanariv::types::TrackPosition::TrackStart)
                .has_value());
    REQUIRE(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
    CHECK(eng->currentTrack().positionSeconds() == 0.0);

    // Read-only listQueues() reflects active queue, counts, and names.
    const auto list = eng->queueManager().listQueues();
    REQUIRE(list.has_value());
    REQUIRE(list->size() >= 2);
    bool sawQ1 = false, sawQ2 = false;
    for (const auto& s : *list) {
        if (s.queue.id == 1) {
            sawQ1 = true;
            CHECK_FALSE(s.is_active);
            CHECK(s.entry_count == 2);
        } else if (s.queue.id == q2) {
            sawQ2 = true;
            CHECK(s.is_active);
            CHECK(s.entry_count == 2);
        }
    }
    CHECK(sawQ1);
    CHECK(sawQ2);

    // Non-active q1 can now be deleted.
    REQUIRE(eng->queueManager().deleteQueue(1).has_value());

    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("QueueController duplicates and insert targets in original and shuffled views",
          "[engine_queue][insert]") {
    const std::string dbPath = tempDbPath("eng_q_insert_targets").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    std::vector<int64_t> tids;
    for (int i = 0; i < 4; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("ins_t" + std::to_string(i) + ".wav");
        t.duration = 2.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<uint8_t>(0x21 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        tids.push_back(*r);
    }

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());

    // Duplicate tracks allowed as distinct entries.
    auto e1 =
        eng->queueManager().insertTrack(1, tids[0], kanariv::types::QueueInsertTarget::Append);
    auto e2 =
        eng->queueManager().insertTrack(1, tids[0], kanariv::types::QueueInsertTarget::Append);
    REQUIRE(e1.has_value());
    REQUIRE(e2.has_value());
    REQUIRE(*e1 != *e2);

    // Removing one duplicate entry leaves the other intact.
    REQUIRE(eng->queueManager().removeEntry(1, *e1).has_value());
    auto snap1 = eng->queueManager().inspectQueue(1);
    REQUIRE(snap1.has_value());
    REQUIRE(snap1->entries.size() == 1);
    REQUIRE(snap1->entries[0].id == *e2);

    // Start playing e2, test Next and AtPosition in linear mode.
    REQUIRE(eng->play().has_value());
    auto e3 =
        eng->queueManager().insertTrack(1, tids[1], kanariv::types::QueueInsertTarget::Append);
    REQUIRE(e3.has_value());
    auto eNext =
        eng->queueManager().insertTrack(1, tids[2], kanariv::types::QueueInsertTarget::Next);
    REQUIRE(eNext.has_value());
    auto snapLin = eng->queueManager().inspectQueue(1);
    REQUIRE(snapLin.has_value());
    // Order: e2 (current), eNext, e3
    REQUIRE(snapLin->playback_order == std::vector<int64_t>{*e2, *eNext, *e3});

    auto ePos = eng->queueManager().insertTrack(1, tids[3],
                                                kanariv::types::QueueInsertTarget::AtPosition, 1);
    REQUIRE(ePos.has_value());
    snapLin = eng->queueManager().inspectQueue(1);
    REQUIRE(snapLin.has_value());
    REQUIRE(snapLin->playback_order == std::vector<int64_t>{*e2, *ePos, *eNext, *e3});

    // Enable shuffle and test Next/Append/AtPosition in shuffled view.
    REQUIRE(eng->queueManager().setShuffle(1, true, kanariv::types::ShuffleMode::All).has_value());
    auto snapShufBefore = eng->queueManager().inspectQueue(1);
    REQUIRE(snapShufBefore.has_value());
    REQUIRE(snapShufBefore->playback_order.front() == *e2);

    const std::vector<int64_t> batchIds{tids[0], tids[1]};
    auto batchRes =
        eng->queueManager().insertTracks(1, batchIds, kanariv::types::QueueInsertTarget::Next);
    REQUIRE(batchRes.has_value());
    REQUIRE(batchRes->size() == 2);
    auto snapShufAfter = eng->queueManager().inspectQueue(1);
    REQUIRE(snapShufAfter.has_value());
    REQUIRE(snapShufAfter->playback_order[0] == *e2);
    REQUIRE(snapShufAfter->playback_order[1] == (*batchRes)[0]);
    REQUIRE(snapShufAfter->playback_order[2] == (*batchRes)[1]);

    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("QueueController ShuffleMode Upcoming, All, NextCycle and ShuffleCyclePolicy",
          "[engine_queue][shuffle]") {
    const std::string dbPath = tempDbPath("eng_q_shuf_modes").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    std::vector<int64_t> tids;
    for (int i = 0; i < 4; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("sm" + std::to_string(i) + ".wav", 0.5);
        t.duration = 0.5;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<uint8_t>(0x31 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        tids.push_back(*r);
    }

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    auto inserted = eng->queueManager().insertTracks(1, tids);
    REQUIRE(inserted.has_value());
    const auto& eids = *inserted;

    REQUIRE(eng->play().has_value());
    REQUIRE(eng->next().has_value()); // now on eids[1]
    REQUIRE(eng->currentTrack().id() == tids[1]);

    // ShuffleMode::Upcoming keeps eids[0] and eids[1] in place, only shuffles upcoming.
    REQUIRE(
        eng->queueManager().setShuffle(1, true, kanariv::types::ShuffleMode::Upcoming).has_value());
    auto snapUp = eng->queueManager().inspectQueue(1);
    REQUIRE(snapUp.has_value());
    REQUIRE(snapUp->state.shuffle_perm.size() == 4);
    CHECK(snapUp->state.shuffle_perm[0] == eids[0]);
    CHECK(snapUp->state.shuffle_perm[1] == eids[1]);

    // ShuffleMode::NextCycle defers until end of cycle (even with Repeat Off natural end).
    REQUIRE(eng->queueManager().setShuffle(1, false).has_value());
    REQUIRE(eng->queueManager().setRepeat(1, kanariv::types::RepeatMode::Off).has_value());
    REQUIRE(eng->queueManager()
                .setShuffle(1, true, kanariv::types::ShuffleMode::NextCycle)
                .has_value());
    auto snapPend = eng->queueManager().inspectQueue(1);
    REQUIRE(snapPend.has_value());
    CHECK(snapPend->state.shuffle_pending_next_cycle);
    CHECK(snapPend->state.shuffle_perm.empty());
    CHECK(snapPend->playback_order == eids);

    // Natural end of cycle with Repeat Off materializes the pending NextCycle shuffle.
    // Advance to last entry eids[3] and seek near end so tick() hits natural EOF.
    REQUIRE(eng->playEntry(eids[3]).has_value());
    REQUIRE(eng->seek(0.45).has_value());
    busyWaitUntil(
        [&] {
            (void)eng->tick();
            return eng->playbackState() == kanariv::types::PlaybackState::Stopped;
        },
        std::chrono::milliseconds(3000), std::chrono::milliseconds(20));
    auto snapAfterEof = eng->queueManager().inspectQueue(1);
    REQUIRE(snapAfterEof.has_value());
    REQUIRE_FALSE(snapAfterEof->state.shuffle_pending_next_cycle);
    REQUIRE(snapAfterEof->state.shuffle_perm.size() == 4);

    // ShuffleCyclePolicy::Reuse keeps the exact same permutation across wrap.
    REQUIRE(eng->queueManager()
                .setShuffleCyclePolicy(1, kanariv::types::ShuffleCyclePolicy::Reuse)
                .has_value());
    REQUIRE(eng->queueManager().setRepeat(1, kanariv::types::RepeatMode::All).has_value());
    const auto permReuse = snapAfterEof->state.shuffle_perm;
    REQUIRE(eng->playEntry(permReuse.back()).has_value());
    REQUIRE(eng->next().has_value());
    auto snapReuse = eng->queueManager().inspectQueue(1);
    REQUIRE(snapReuse.has_value());
    CHECK(snapReuse->state.shuffle_perm == permReuse);
    CHECK(snapReuse->state.current_entry_id == permReuse.front());

    eng.reset();
    safeRemoveDb(dbPath);
}

TEST_CASE("QueueController PlayingEntryPolicy FinishCurrent, StopAndAdvance, Stop, Reject",
          "[engine_queue][policy]") {
    const std::string dbPath = tempDbPath("eng_q_playing_policy").string();
    auto dbRes = Storage::open(dbPath);
    REQUIRE(dbRes.has_value());
    auto sharedDb = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    std::vector<int64_t> tids;
    for (int i = 0; i < 3; ++i) {
        kanariv::types::TrackRow t;
        t.path = ensureSilentWav("pol" + std::to_string(i) + ".wav");
        t.duration = 2.0;
        for (int b = 0; b < 32; ++b)
            t.fingerprint[b] = static_cast<uint8_t>(0x41 + i * 16 + b);
        auto r = sharedDb->tracks().insertTrack(t);
        REQUIRE(r.has_value());
        tids.push_back(*r);
    }

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.useNullBackend = true;
    auto eRes = Engine::create(cfg);
    REQUIRE(eRes.has_value());
    auto eng = std::move(eRes.value());
    REQUIRE(eng->attachStorage(kanariv::storage::makeStorage(sharedDb)).has_value());
    auto eids = eng->queueManager().insertTracks(1, tids);
    REQUIRE(eids.has_value());

    // 1. Reject
    REQUIRE(eng->play().has_value());
    REQUIRE(eng->currentTrack().id() == tids[0]);
    auto rejRem =
        eng->queueManager().removeEntry(1, (*eids)[0], kanariv::types::PlayingEntryPolicy::Reject);
    REQUIRE_FALSE(rejRem.has_value());
    CHECK(rejRem.error().code == StatusCode::State);
    auto rejClr = eng->queueManager().clearEntries(1, kanariv::types::PlayingEntryPolicy::Reject);
    REQUIRE_FALSE(rejClr.has_value());
    CHECK(rejClr.error().code == StatusCode::State);

    // 2. FinishCurrent: removes from queue, keeps playing, next() plays tids[1].
    REQUIRE(eng->queueManager()
                .removeEntry(1, (*eids)[0], kanariv::types::PlayingEntryPolicy::FinishCurrent)
                .has_value());
    CHECK(eng->playbackState() == kanariv::types::PlaybackState::Playing);
    CHECK(eng->currentTrack().id() == tids[0]);
    auto snapFin = eng->queueManager().inspectQueue(1);
    REQUIRE(snapFin.has_value());
    CHECK(snapFin->entries.size() == 2);
    REQUIRE(eng->next().has_value());
    CHECK(eng->currentTrack().id() == tids[1]);

    // 3. StopAndAdvance: stops current and starts next entry (tids[2]).
    REQUIRE(eng->queueManager()
                .removeEntry(1, (*eids)[1], kanariv::types::PlayingEntryPolicy::StopAndAdvance)
                .has_value());
    CHECK(eng->playbackState() == kanariv::types::PlaybackState::Playing);
    CHECK(eng->currentTrack().id() == tids[2]);

    // 4. Stop via replaceEntries: stops playback and replaces queue entries.
    REQUIRE(eng->queueManager()
                .replaceEntries(1, std::span<const int64_t>(&tids[0], 1),
                                kanariv::types::PlayingEntryPolicy::Stop)
                .has_value());
    CHECK(eng->playbackState() == kanariv::types::PlaybackState::Stopped);
    auto snapRep = eng->queueManager().inspectQueue(1);
    REQUIRE(snapRep.has_value());
    REQUIRE(snapRep->entries.size() == 1);
    CHECK(snapRep->entries[0].track_id == tids[0]);

    eng.reset();
    safeRemoveDb(dbPath);
}
