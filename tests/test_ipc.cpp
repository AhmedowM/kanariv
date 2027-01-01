#include <array>
#include <catch2/catch_test_macros.hpp>
#include <chrono>
#include <common.hpp>
#include <cstddef>
#include <filesystem>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/ipc/protocol.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <stop_token>
#include <string>
#include <string_view>
#include <support/engine_test_helpers.hpp>
#include <system_error>
#include <thread>
#include <type_traits>
#include <utility>
#include <variant>
#include <vector>

#include "../src/ipc/ipc_client.hpp"
using namespace kanariv::ipc;
using namespace kanariv::utils;
using namespace kanariv::storage;
using namespace kanariv::engine;
using namespace kanariv::service;
using namespace kanariv::ipc;
using namespace kanariv::test_helpers;

namespace {

template <class... Ts>
constexpr bool allCommandAlternatives(std::variant<Ts...>*) {
    return (CommandAlternative<Ts> && ...);
}

static_assert(allCommandAlternatives(static_cast<Command*>(nullptr)));
static_assert(CommandType<const Play&>);
static_assert(!CommandAlternative<const Play>);

} // namespace

TEST_CASE("daemon start/stop", "[ipc][cli]") {
    std::string suffix = "roundtrip";
    std::filesystem::path dir = tempDirPath("ipc_" + suffix);
    std::filesystem::path dbPath = dir / "library.db";
    std::error_code ec;

    ServiceConfig cfg;
    cfg.base.dbPath = dbPath;
    cfg.base.configPath = dir / "config.json";

    // Start daemon
    auto svcRes = openServiceWithDatabase(cfg.base.dbPath.generic_string(), cfg);
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    std::jthread svcThread([&](std::stop_token st) { (void)svc->run(st); });
    // wait for socket ready
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));

    // Connect client and send one command
    auto clientRes = IpcClient::connect(cfg.base.dbPath);
    REQUIRE(clientRes.has_value());
    auto client = std::move(clientRes.value());

    // Test status (no tracks yet)
    auto statusRes = client.send(StatusReq{});
    REQUIRE(statusRes.has_value());
    bool hasStatus = false;
    std::visit(
        [&](auto&& v) {
            using U = std::decay_t<decltype(v)>;
            if constexpr (std::is_same_v<U, Status>) {
                hasStatus = true;
                REQUIRE(v.state == kanariv::types::PlaybackState::Stopped);
                REQUIRE(v.q_size == 0);
            }
        },
        statusRes.value());
    REQUIRE(hasStatus);

    // Shutdown via new connection (Windows named pipes are single-use)
    auto clientRes2 = IpcClient::connect(cfg.base.dbPath);
    REQUIRE(clientRes2.has_value());
    auto client2 = std::move(clientRes2.value());
    auto shutdownRes = client2.send(Shutdown{});
    REQUIRE(shutdownRes.has_value());

    svcThread.request_stop();
    svcThread.join();
    svc.reset();

    // Verify cleanup
    std::filesystem::remove(dbPath, ec);
    std::filesystem::remove(dbPath.string() + "-wal", ec);
    std::filesystem::remove(dbPath.string() + "-shm", ec);
    std::filesystem::remove(cfg.base.configPath, ec);
}

TEST_CASE("bookmark protocol roundtrip", "[ipc]") {
    Command add{BookmarkAdd{.position_ms = 83000, .note = "note", .track_id = 42}};
    auto addJson = toJson(add);
    auto addBack = commandFromJson(addJson);
    REQUIRE(addBack.has_value());
    auto* addVal = std::get_if<BookmarkAdd>(&*addBack);
    REQUIRE(addVal != nullptr);
    CHECK(addVal->position_ms == 83000);
    CHECK(addVal->note == "note");
    CHECK(addVal->track_id == 42);

    Command list{BookmarkList{std::nullopt}};
    auto listJson = toJson(list);
    auto listBack = commandFromJson(listJson);
    REQUIRE(listBack.has_value());
    auto* listVal = std::get_if<BookmarkList>(&*listBack);
    REQUIRE(listVal != nullptr);
    CHECK(!listVal->track_id.has_value());

    Result res{Bookmarks{{
        kanariv::types::Bookmark{
            .id = 1, .track_id = 42, .position_ms = 83000, .note = "note", .created = 1700},
    }}};
    auto resJson = toJson(res);
    auto resBack = resultFromJson(resJson);
    REQUIRE(resBack.has_value());
    auto* marks = std::get_if<Bookmarks>(&*resBack);
    REQUIRE(marks != nullptr);
    REQUIRE(marks->entries.size() == 1);
    CHECK(marks->entries[0].id == 1);
    CHECK(marks->entries[0].track_id == 42);
    CHECK(marks->entries[0].position_ms == 83000);
    CHECK(marks->entries[0].note == "note");
    CHECK(marks->entries[0].created == 1700);
}

TEST_CASE("history protocol roundtrip", "[ipc]") {
    Result res{History{{
        kanariv::types::HistoryEntry{.id = 1,
                                     .track_id = 42,
                                     .started_at = 1700000000000,
                                     .completed_at = 1700000000240,
                                     .position_ms = 240000,
                                     .completion_pct = 100.0,
                                     .queue_id = 1,
                                     .title = "Song",
                                     .artist = "Artist",
                                     .path = "/music/song.mp3",
                                     .duration = 240.0},
    }}};
    auto resJson = toJson(res);
    auto resBack = resultFromJson(resJson);
    REQUIRE(resBack.has_value());
    auto* history = std::get_if<History>(&*resBack);
    REQUIRE(history != nullptr);
    REQUIRE(history->entries.size() == 1);
    const auto& entry = history->entries[0];
    CHECK(entry.id == 1);
    CHECK(entry.track_id == 42);
    CHECK(entry.started_at == 1700000000000);
    CHECK(entry.completed_at == 1700000000240);
    CHECK(entry.position_ms == 240000);
    CHECK(entry.completion_pct == 100.0);
    CHECK(entry.queue_id == 1);
    CHECK(entry.title == "Song");
    CHECK(entry.artist == "Artist");
    CHECK(entry.path == "/music/song.mp3");
    CHECK(entry.duration == 240.0);
}

TEST_CASE("devices protocol roundtrip", "[ipc]") {
    Result res{Devices{{
        kanariv::types::DeviceInfo{.id = "hw:0,0", .name = "Built-in Audio", .isDefault = true},
        kanariv::types::DeviceInfo{.id = "hw:1,0", .name = "USB Headset", .isDefault = false},
    }}};
    auto resJson = toJson(res);
    REQUIRE(resJson["type"].snapshot().getOrThrow<std::string>() == "Devices");
    auto resBack = resultFromJson(resJson);
    REQUIRE(resBack.has_value());
    auto* devices = std::get_if<Devices>(&*resBack);
    REQUIRE(devices != nullptr);
    REQUIRE(devices->devices.size() == 2);
    CHECK(devices->devices[0].id == "hw:0,0");
    CHECK(devices->devices[0].name == "Built-in Audio");
    CHECK(devices->devices[0].isDefault);
    CHECK(devices->devices[1].id == "hw:1,0");
    CHECK_FALSE(devices->devices[1].isDefault);
}

TEST_CASE("library stats detailed protocol roundtrip", "[ipc]") {
    kanariv::types::TrackRow track{};
    track.id = 7;
    track.path = "/music/song.mp3";
    track.title = "Song";
    track.duration = 240.0;
    Result res{
        kanariv::types::LibraryStats{.tracks = 100,
                                     .queues = 5,
                                     .playlists = 20,
                                     .total_duration_ms = 36000000,
                                     .total_play_time_ms = 7200000,
                                     .top_tracks = std::vector<kanariv::types::TrackRow>{track}}};
    auto resJson = toJson(res);
    REQUIRE(resJson["type"].snapshot().getOrThrow<std::string>() == "LibraryStats");
    auto resBack = resultFromJson(resJson);
    REQUIRE(resBack.has_value());
    auto* stats = std::get_if<kanariv::types::LibraryStats>(&*resBack);
    REQUIRE(stats != nullptr);
    CHECK(stats->tracks == 100);
    CHECK(stats->queues == 5);
    CHECK(stats->playlists == 20);
    CHECK(stats->total_duration_ms == 36000000);
    CHECK(stats->total_play_time_ms == 7200000);
    REQUIRE(stats->top_tracks.has_value());
    REQUIRE(stats->top_tracks->size() == 1);
    CHECK((*stats->top_tracks)[0].id == 7);
    CHECK((*stats->top_tracks)[0].title == "Song");
}

TEST_CASE("library stats summary protocol roundtrip", "[ipc]") {
    Result res{kanariv::types::LibraryStats{.tracks = 100,
                                            .queues = 5,
                                            .playlists = 20,
                                            .total_duration_ms = 36000000,
                                            .total_play_time_ms = 7200000,
                                            .top_tracks = std::nullopt}};
    auto resJson = toJson(res);
    REQUIRE(resJson["type"].snapshot().getOrThrow<std::string>() == "LibraryStats");
    CHECK_FALSE(resJson.contains("top_tracks"));
    auto resBack = resultFromJson(resJson);
    REQUIRE(resBack.has_value());
    auto* stats = std::get_if<kanariv::types::LibraryStats>(&*resBack);
    REQUIRE(stats != nullptr);
    CHECK(stats->tracks == 100);
    CHECK(stats->total_duration_ms == 36000000);
    CHECK_FALSE(stats->top_tracks.has_value());
}

TEST_CASE("library analyze protocol roundtrip", "[ipc]") {
    Command analyze{LibraryAnalyze{.reanalyze = true, .library_id = 2}};
    auto json = toJson(analyze);
    CHECK(json["type"].snapshot().getOrThrow<std::string>() == "LibraryAnalyze");
    auto back = commandFromJson(json);
    REQUIRE(back.has_value());
    auto* val = std::get_if<LibraryAnalyze>(&*back);
    REQUIRE(val != nullptr);
    CHECK(val->reanalyze);
    REQUIRE(val->library_id.has_value());
    CHECK(*val->library_id == 2);

    // Omitted library: wire null, parsed back unset (whole library).
    auto allJson = toJson(Command{LibraryAnalyze{}});
    CHECK(allJson["library_id"].snapshot().isNull());
    auto allBack = commandFromJson(allJson);
    REQUIRE(allBack.has_value());
    auto* allVal = std::get_if<LibraryAnalyze>(&*allBack);
    REQUIRE(allVal != nullptr);
    CHECK_FALSE(allVal->reanalyze);
    CHECK_FALSE(allVal->library_id.has_value());

    Result res{AnalyzeReport{.tracks = 120, .analyzed = 118, .failed = 2, .skipped = 0}};
    auto resJson = toJson(res);
    auto resBack = resultFromJson(resJson);
    REQUIRE(resBack.has_value());
    auto* report = std::get_if<AnalyzeReport>(&*resBack);
    REQUIRE(report != nullptr);
    CHECK(report->tracks == 120);
    CHECK(report->analyzed == 118);
    CHECK(report->failed == 2);
    CHECK(report->skipped == 0);
}

TEST_CASE("library stats command roundtrip", "[ipc]") {
    auto summary = toJson(Command{LibraryStats{}});
    CHECK(summary["type"].snapshot().getOrThrow<std::string>() == "LibraryStats");
    CHECK_FALSE(summary.contains("top_tracks"));

    auto detailed = toJson(Command{LibraryStats{5}});
    REQUIRE(detailed.contains("top_tracks"));
    CHECK(detailed["top_tracks"].snapshot().getOrThrow<int>() == 5);
    auto detailedBack = commandFromJson(detailed);
    REQUIRE(detailedBack.has_value());
    auto* detailedCmd = std::get_if<LibraryStats>(&*detailedBack);
    REQUIRE(detailedCmd != nullptr);
    REQUIRE(detailedCmd->top_tracks.has_value());
    CHECK(*detailedCmd->top_tracks == 5);

    Json legacy;
    legacy["type"] = "LibraryStatsDetailed";
    legacy["top_tracks"] = 3;
    auto legacyBack = commandFromJson(legacy);
    REQUIRE(legacyBack.has_value());
    auto* legacyCmd = std::get_if<LibraryStats>(&*legacyBack);
    REQUIRE(legacyCmd != nullptr);
    REQUIRE(legacyCmd->top_tracks.has_value());
    CHECK(*legacyCmd->top_tracks == 3);
}

TEST_CASE("library list sort and order cross the wire", "[ipc]") {
    // `sort`/`order` are declared by the command and applied by the handler, and were
    // missing from both halves of the serializer, so a `library list --sort` request
    // silently answered in id order.
    auto sorted = toJson(Command{LibraryList{.sort = "title", .order = "desc"}});
    CHECK(sorted["sort"].snapshot().getOrThrow<std::string>() == "title");
    CHECK(sorted["order"].snapshot().getOrThrow<std::string>() == "desc");
    auto back = commandFromJson(sorted);
    REQUIRE(back.has_value());
    auto* cmd = std::get_if<LibraryList>(&*back);
    REQUIRE(cmd != nullptr);
    CHECK(cmd->sort == "title");
    CHECK(cmd->order == "desc");

    // A default request writes both as empty rather than dropping them.
    auto plain = toJson(Command{LibraryList{}});
    CHECK(plain["sort"].snapshot().getOrThrow<std::string>().empty());
    CHECK(plain["order"].snapshot().getOrThrow<std::string>().empty());

    // A payload from before the keys existed still parses, with the default ordering.
    Json legacy;
    legacy["type"] = "LibraryList";
    legacy["query"] = nullptr;
    legacy["limit"] = 50;
    legacy["offset"] = 0;
    legacy["artist"] = nullptr;
    legacy["album"] = nullptr;
    legacy["genre"] = nullptr;
    legacy["rating"] = nullptr;
    auto legacyBack = commandFromJson(legacy);
    REQUIRE(legacyBack.has_value());
    auto* legacyCmd = std::get_if<LibraryList>(&*legacyBack);
    REQUIRE(legacyCmd != nullptr);
    CHECK(legacyCmd->sort.empty());
    CHECK(legacyCmd->order.empty());

    // A present field of the wrong type is refused, never defaulted.
    Json wrong = legacy;
    wrong["sort"] = 7;
    CHECK_FALSE(commandFromJson(wrong).has_value());
}

namespace {

template <class T>
bool commandRoundtrips() {
    auto json = toJson(Command{T{}});
    const auto type = json["type"].snapshot().getOrThrow<std::string>();
    const auto back = commandFromJson(json);
    return !type.empty() && back.has_value() && back->index() == Command{T{}}.index();
}

template <std::size_t... I>
std::array<bool, sizeof...(I)> commandRoundtripResults(std::index_sequence<I...>) {
    return {commandRoundtrips<std::variant_alternative_t<I, Command>>()...};
}

} // namespace

TEST_CASE("every Command alternative roundtrips through the schema", "[ipc]") {
    // The name table and the per-type parser live in protocol.cpp; this pins
    // that every alternative has both halves and that defaults parse back.
    constexpr auto count = std::variant_size_v<Command>;
    const auto results = commandRoundtripResults(std::make_index_sequence<count>{});
    for (std::size_t i = 0; i < count; ++i) {
        INFO("alternative index: " << i);
        REQUIRE(results[i]);
    }
}

TEST_CASE("reply decoding fails closed", "[ipc]") {
    SECTION("missing ok is corrupt") {
        const auto r = deserializeReply(R"({"id":1,"result":{"type":"Empty"}})");
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::Corrupt);
    }

    SECTION("non-boolean ok is corrupt") {
        const auto r = deserializeReply(R"({"id":1,"ok":"yes","result":{"type":"Empty"}})");
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::Corrupt);
    }

    SECTION("truncated JSON is corrupt") {
        const auto r = deserializeReply(R"({"id":1,"ok":tr)");
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::Corrupt);
    }

    SECTION("ok without result is rejected") {
        const auto r = deserializeReply(R"({"id":1,"ok":true})");
        REQUIRE_FALSE(r.has_value());
    }

    SECTION("ok=false without an error payload is rejected") {
        const auto r = deserializeReply(R"({"id":1,"ok":false})");
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::Corrupt);
    }

    SECTION("valid success decodes") {
        const auto r = deserializeReply(R"({"id":7,"ok":true,"result":{"type":"Empty"}})");
        REQUIRE(r.has_value());
        CHECK(r->id == 7);
        REQUIRE(r->result.has_value());
        CHECK(std::holds_alternative<Empty>(*r->result));
    }

    SECTION("valid error decodes") {
        const auto r =
            deserializeReply(R"({"id":9,"ok":false,"error":{"code":"NotFound","message":"nope"}})");
        REQUIRE(r.has_value());
        CHECK(r->id == 9);
        REQUIRE_FALSE(r->result.has_value());
        CHECK(r->result.error().code == StatusCode::NotFound);
    }

    SECTION("an Error result object is not a success result") {
        // I8: the variant has no Error alternative; a daemon that reports
        // failure as `ok:true` is rejected instead of surfacing as success.
        const auto r =
            deserializeReply(R"({"id":3,"ok":true,"result":{"type":"Error","code":"NotFound"}})");
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("serializeReply emits exactly one error channel") {
        const kanariv::ipc::IpcReply rep{
            4, std::unexpected{kanariv::utils::makeError(StatusCode::Busy, "later")}};
        const auto text = serializeReply(rep);
        const kanariv::utils::Json doc = kanariv::utils::Json::parse(text);
        const kanariv::utils::Json errObj = doc["error"];
        CHECK(doc["ok"].getOrThrow<bool>() == false);
        CHECK_FALSE(doc.contains("result"));
        CHECK(errObj["code"].getOrThrow<std::string>() == "Busy");
        CHECK(errObj["message"].getOrThrow<std::string>() == "later");
        const auto back = deserializeReply(text);
        REQUIRE(back.has_value());
        REQUIRE_FALSE(back->result.has_value());
        CHECK(back->result.error().code == StatusCode::Busy);
    }

    SECTION("a default reply fails closed instead of reporting success") {
        // I12: an unset reply is an error, never a phantom `Empty` result.
        const kanariv::ipc::IpcReply rep{};
        REQUIRE_FALSE(rep.result.has_value());
        CHECK(rep.result.error().code == StatusCode::Internal);
        const auto text = serializeReply(rep);
        const kanariv::utils::Json doc = kanariv::utils::Json::parse(text);
        CHECK(doc["ok"].getOrThrow<bool>() == false);
        CHECK_FALSE(doc.contains("result"));
    }

    SECTION("Timeout round-trips as its own code") {
        const kanariv::ipc::IpcReply rep{
            5, std::unexpected{kanariv::utils::makeError(StatusCode::Timeout, "too slow")}};
        const auto back = deserializeReply(serializeReply(rep));
        REQUIRE(back.has_value());
        REQUIRE_FALSE(back->result.has_value());
        CHECK(back->result.error().code == StatusCode::Timeout);
        CHECK(back->result.error().message == "too slow");
    }
}

TEST_CASE("framing rejects oversized and trailing frames", "[ipc]") {
    const auto framed = frame(R"({"a":1})");
    REQUIRE(framed.has_value());
    const auto payload = deframe(*framed);
    REQUIRE(payload.has_value());
    CHECK(*payload == R"({"a":1})");

    SECTION("trailing bytes after the declared frame") {
        auto buf = *framed;
        buf.push_back(std::byte{0});
        const auto r = deframe(buf);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("truncated payload") {
        auto buf = *framed;
        buf.pop_back();
        const auto r = deframe(buf);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("header shorter than four bytes") {
        const std::vector<std::byte> buf{std::byte{0}, std::byte{1}};
        CHECK_FALSE(deframe(buf).has_value());
    }

    SECTION("declared length over the cap is rejected before allocation") {
        const std::vector<std::byte> buf{std::byte{0xFF}, std::byte{0xFF}, std::byte{0xFF},
                                         std::byte{0xFF}};
        const auto r = deframe(buf);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
        CHECK(r.error().message.find("too large") != std::string::npos);
    }

    SECTION("frame refuses an oversized payload") {
        const std::string big(maxFrameBytes + 1, 'x');
        const auto r = frame(big);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }
}

TEST_CASE("QueueDelete and QueueSwitch require an explicit qid", "[ipc]") {
    SECTION("QueueDelete without qid is rejected") {
        Json j;
        j["type"] = "QueueDelete";
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("QueueDelete with non-numeric qid is rejected") {
        Json j;
        j["type"] = "QueueDelete";
        j["qid"] = "two";
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("QueueDelete with an explicit qid parses") {
        Json j;
        j["type"] = "QueueDelete";
        j["qid"] = 2;
        const auto r = commandFromJson(j);
        REQUIRE(r.has_value());
        const auto* q = std::get_if<QueueDelete>(&*r);
        REQUIRE(q != nullptr);
        CHECK(q->qid == 2);
    }

    SECTION("QueueSwitch without qid is rejected") {
        Json j;
        j["type"] = "QueueSwitch";
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("QueueSwitch with non-numeric qid is rejected") {
        Json j;
        j["type"] = "QueueSwitch";
        j["qid"] = true;
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("QueueSwitch with an explicit qid parses") {
        Json j;
        j["type"] = "QueueSwitch";
        j["qid"] = 3;
        const auto r = commandFromJson(j);
        REQUIRE(r.has_value());
        const auto* q = std::get_if<QueueSwitch>(&*r);
        REQUIRE(q != nullptr);
        CHECK(q->qid == 3);
    }
}

TEST_CASE("command payloads reject missing and wrong-typed fields", "[ipc]") {
    SECTION("a non-string entry in PlayFiles.paths is rejected") {
        Json j;
        j["type"] = "PlayFiles";
        j["paths"] = Json::array();
        Json good;
        good = "/music/a.mp3";
        j["paths"].push_back(good);
        Json bad;
        bad = 42;
        j["paths"].push_back(bad);
        j["save"] = false;
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
        CHECK(r.error().message.find("paths") != std::string::npos);
    }

    SECTION("a missing required field is rejected") {
        Json j;
        j["type"] = "QueueAdd";
        j["search"] = false;
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
        CHECK(r.error().message.find("query") != std::string::npos);
    }

    SECTION("a wrong-typed required field is rejected") {
        Json j;
        j["type"] = "QueueAdd";
        j["query"] = 7;
        j["search"] = false;
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("Seek without seconds is rejected instead of seeking to zero") {
        Json j;
        j["type"] = "Seek";
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("a wrong-typed optional field is rejected") {
        Json j;
        j["type"] = "VolumeSet";
        j["level"] = "loud";
        j["mute"] = nullptr;
        j["deltaPct"] = nullptr;
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("a fractional value is rejected for an integer field") {
        Json j;
        j["type"] = "QueueMove";
        j["from"] = 1.5;
        j["to"] = 0;
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("an integer beyond int64 is rejected as out of range") {
        Json j;
        j["type"] = "QueueDelete";
        j["qid"] = (static_cast<uint64_t>(1) << 63);
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
        CHECK(r.error().message.find("range") != std::string::npos);
    }

    SECTION("explicit nulls keep optional fields unset") {
        Json j;
        j["type"] = "VolumeSet";
        j["level"] = nullptr;
        j["mute"] = nullptr;
        j["deltaPct"] = nullptr;
        const auto r = commandFromJson(j);
        REQUIRE(r.has_value());
        const auto* v = std::get_if<VolumeSet>(&*r);
        REQUIRE(v != nullptr);
        CHECK_FALSE(v->level.has_value());
        CHECK_FALSE(v->mute.has_value());
        CHECK_FALSE(v->deltaPct.has_value());
    }

    SECTION("LibraryAnalyze rejects a non-boolean reanalyze") {
        Json j;
        j["type"] = "LibraryAnalyze";
        j["reanalyze"] = "yes";
        const auto r = commandFromJson(j);
        REQUIRE_FALSE(r.has_value());
        CHECK(r.error().code == StatusCode::InvalidArg);
    }

    SECTION("the legacy LibraryScan mode alias still parses") {
        Json j;
        j["type"] = "LibraryScan";
        j["path"] = nullptr;
        j["mode"] = "full";
        const auto r = commandFromJson(j);
        REQUIRE(r.has_value());
        const auto* v = std::get_if<LibraryScan>(&*r);
        REQUIRE(v != nullptr);
        CHECK(v->full_hash);
    }
}

TEST_CASE("command roundtrip - volume", "[ipc][cli]") {
    std::string suffix = "volume";
    std::filesystem::path dir = tempDirPath("ipc_" + suffix);
    std::filesystem::path dbPath = dir / "library.db";
    std::error_code ec;

    ServiceConfig cfg;
    cfg.base.dbPath = dbPath;
    cfg.base.configPath = dir / "config.json";

    // Start daemon
    auto svcRes = openServiceWithDatabase(cfg.base.dbPath.generic_string(), cfg);
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    std::jthread svcThread([&](std::stop_token st) { (void)svc->run(st); });
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));

    // Connect and send volume command
    auto clientRes = IpcClient::connect(cfg.base.dbPath);
    REQUIRE(clientRes.has_value());
    auto client = std::move(clientRes.value());

    // Test volume
    auto volRes = client.send(VolumeSet{.level = 75.0f});
    REQUIRE(volRes.has_value());
    bool hasVol = false;
    std::visit(
        [&](auto&& v) {
            using U = std::decay_t<decltype(v)>;
            if constexpr (std::is_same_v<U, VolumeInfo>) {
                hasVol = true;
                // Volume is stored as 0.0-1.0, input is 0-100
                REQUIRE(v.vol == 0.75f);
            }
        },
        volRes.value());
    REQUIRE(hasVol);

    // Shutdown
    auto clientRes2 = IpcClient::connect(cfg.base.dbPath);
    REQUIRE(clientRes2.has_value());
    auto client2 = std::move(clientRes2.value());
    (void)client2.send(Shutdown{});

    svcThread.request_stop();
    svcThread.join();
    svc.reset();

    // Cleanup
    std::filesystem::remove(dbPath, ec);
    std::filesystem::remove(dbPath.string() + "-wal", ec);
    std::filesystem::remove(dbPath.string() + "-shm", ec);
    std::filesystem::remove(cfg.base.configPath, ec);
}

TEST_CASE("command roundtrip - status", "[ipc][cli]") {
    std::string suffix = "status";
    std::filesystem::path dir = tempDirPath("ipc_" + suffix);
    std::filesystem::path dbPath = dir / "library.db";
    std::error_code ec;

    ServiceConfig cfg;
    cfg.base.dbPath = dbPath;
    cfg.base.configPath = dir / "config.json";

    // Start daemon
    auto svcRes = openServiceWithDatabase(cfg.base.dbPath.generic_string(), cfg);
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    std::jthread svcThread([&](std::stop_token st) { (void)svc->run(st); });
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));

    // Connect and send status command
    auto clientRes = IpcClient::connect(cfg.base.dbPath);
    REQUIRE(clientRes.has_value());
    auto client = std::move(clientRes.value());

    // Test status
    auto statusRes = client.send(StatusReq{});
    REQUIRE(statusRes.has_value());
    bool hasStatus = false;
    std::visit(
        [&](auto&& v) {
            using U = std::decay_t<decltype(v)>;
            if constexpr (std::is_same_v<U, Status>) {
                hasStatus = true;
                REQUIRE(v.state == kanariv::types::PlaybackState::Stopped);
                REQUIRE(v.q_size == 0);
            }
        },
        statusRes.value());
    REQUIRE(hasStatus);

    // Shutdown
    auto clientRes2 = IpcClient::connect(cfg.base.dbPath);
    REQUIRE(clientRes2.has_value());
    auto client2 = std::move(clientRes2.value());
    (void)client2.send(Shutdown{});

    svcThread.request_stop();
    svcThread.join();
    svc.reset();

    // Cleanup
    std::filesystem::remove(dbPath, ec);
    std::filesystem::remove(dbPath.string() + "-wal", ec);
    std::filesystem::remove(dbPath.string() + "-shm", ec);
    std::filesystem::remove(cfg.base.configPath, ec);
}

TEST_CASE("track rate and smart playlist protocol roundtrip", "[ipc]") {
    // TrackRate command roundtrip.
    Command rate{TrackRate{.track_id = 7, .rating = 5}};
    auto rateJson = toJson(rate);
    auto rateBack = commandFromJson(rateJson);
    REQUIRE(rateBack.has_value());
    auto* rateVal = std::get_if<TrackRate>(&*rateBack);
    REQUIRE(rateVal != nullptr);
    CHECK(rateVal->track_id == 7);
    CHECK(rateVal->rating == 5);

    // PlaylistCreate with smart_query roundtrip.
    Command pl{PlaylistCreate{.name = "top rated", .smart_query = "rating=5"}};
    auto plJson = toJson(pl);
    auto plBack = commandFromJson(plJson);
    REQUIRE(plBack.has_value());
    auto* plVal = std::get_if<PlaylistCreate>(&*plBack);
    REQUIRE(plVal != nullptr);
    CHECK(plVal->name == "top rated");
    CHECK(plVal->smart_query == "rating=5");

    // Preview seek, TagSetCover, LibraryExport/Import, and Status preview fields roundtrip.
    Command pvSeek{Preview{.file = "", .stop = false, .seek_sec = 42.5}};
    auto pvBack = commandFromJson(toJson(pvSeek));
    REQUIRE(pvBack.has_value());
    auto* pvVal = std::get_if<Preview>(&*pvBack);
    REQUIRE(pvVal != nullptr);
    REQUIRE(pvVal->seek_sec.has_value());
    CHECK(std::abs(*pvVal->seek_sec - 42.5) < 1e-6);

    Command setCover{TagSetCover{.id = 12, .path = std::nullopt, .image_path = "/tmp/cover.png"}};
    auto covBack = commandFromJson(toJson(setCover));
    REQUIRE(covBack.has_value());
    auto* covVal = std::get_if<TagSetCover>(&*covBack);
    REQUIRE(covVal != nullptr);
    REQUIRE(covVal->id.has_value());
    CHECK(*covVal->id == 12);
    CHECK(covVal->image_path == "/tmp/cover.png");

    Command libExp{LibraryExport{.path = "/tmp/lib.json"}};
    auto expBack = commandFromJson(toJson(libExp));
    REQUIRE(expBack.has_value());
    auto* expVal = std::get_if<LibraryExport>(&*expBack);
    REQUIRE(expVal != nullptr);
    CHECK(expVal->path == "/tmp/lib.json");

    Command libImp{LibraryImport{.path = "/tmp/lib.json"}};
    auto impBack = commandFromJson(toJson(libImp));
    REQUIRE(impBack.has_value());
    auto* impVal = std::get_if<LibraryImport>(&*impBack);
    REQUIRE(impVal != nullptr);
    CHECK(impVal->path == "/tmp/lib.json");

    Status st{};
    st.preview_active = true;
    st.preview_pos = 12.25;
    st.preview_dur = 180.0;
    st.preview_file = "/tmp/sample.flac";
    auto stBack = resultFromJson(toJson(Result{st}));
    REQUIRE(stBack.has_value());
    auto* stVal = std::get_if<Status>(&*stBack);
    REQUIRE(stVal != nullptr);
    CHECK(stVal->preview_active);
    CHECK(std::abs(stVal->preview_pos - 12.25) < 1e-6);
    CHECK(std::abs(stVal->preview_dur - 180.0) < 1e-6);
    CHECK(stVal->preview_file == "/tmp/sample.flac");
}

TEST_CASE("daemon track rate and smart playlist roundtrip", "[ipc][cli]") {
    std::string suffix = "trackrate";
    std::filesystem::path dir = tempDirPath("ipc_" + suffix);
    std::filesystem::path dbPath = dir / "library.db";
    std::error_code ec;

    ServiceConfig cfg;
    cfg.base.dbPath = dbPath;
    cfg.base.configPath = dir / "config.json";

    // Open the Storage once and share it with the service so the test can
    // insert tracks directly while the daemon runs (WAL allows this).
    auto dbRes = kanariv::storage::Storage::open(dbPath.generic_string());
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());

    kanariv::types::TrackRow t{};
    t.path = "/tmp/track_rate.mp3";
    t.title = "Rate Me";
    t.artist = "Test Artist";
    for (int b = 0; b < 32; ++b)
        t.fingerprint[b] = (uint8_t)(b * 3);
    auto ins = db->tracks().insertTrack(t);
    REQUIRE(ins.has_value());
    int64_t trackId = *ins;

    std::shared_ptr<kanariv::storage::Storage> sharedDb(std::move(db));
    auto svcRes = kanariv::service::Service::create(cfg, kanariv::storage::makeStorage(sharedDb));
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    std::jthread svcThread([&](std::stop_token st) { (void)svc->run(st); });
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));

    // Rate the track via IPC (new connection per request on named pipes).
    {
        auto rateClientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(rateClientRes.has_value());
        auto rateClient = std::move(rateClientRes.value());
        auto rateRes = rateClient.send(TrackRate{.track_id = trackId, .rating = 5});
        REQUIRE(rateRes.has_value());
        CHECK(std::holds_alternative<Empty>(*rateRes));
    }

    // Create a smart playlist via IPC.
    int64_t plId = 0;
    {
        auto plClientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(plClientRes.has_value());
        auto plClient = std::move(plClientRes.value());
        auto plRes = plClient.send(PlaylistCreate{.name = "top rated", .smart_query = "rating=5"});
        REQUIRE(plRes.has_value());
        auto* pc = std::get_if<PlaylistCreated>(&*plRes);
        REQUIRE(pc != nullptr);
        CHECK(pc->name == "top rated");
        plId = pc->id;
    }

    // List tracks on the smart playlist (new connection per request).
    {
        auto plTracksClientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(plTracksClientRes.has_value());
        auto plTracksClient = std::move(plTracksClientRes.value());
        auto plTracksRes = plTracksClient.send(PlaylistTracks{.pid = plId});
        REQUIRE(plTracksRes.has_value());
        auto* pd = std::get_if<PlaylistData>(&*plTracksRes);
        REQUIRE(pd != nullptr);
        REQUIRE(pd->tracks.size() == 1);
        CHECK(pd->tracks[0].id == trackId);
        CHECK(pd->tracks[0].rating == 5);
    }

    // Shutdown (new connection).
    {
        auto shutdownClientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(shutdownClientRes.has_value());
        auto shutdownClient = std::move(shutdownClientRes.value());
        (void)shutdownClient.send(Shutdown{});
    }

    svcThread.request_stop();
    svcThread.join();
    svc.reset();

    std::filesystem::remove(dbPath, ec);
    std::filesystem::remove(dbPath.string() + "-wal", ec);
    std::filesystem::remove(dbPath.string() + "-shm", ec);
    std::filesystem::remove(cfg.base.configPath, ec);
}

TEST_CASE("daemon library list rating filter and maintenance", "[ipc][cli]") {
    std::string suffix = "libmaint";
    std::filesystem::path dir = tempDirPath("ipc_" + suffix);
    std::filesystem::path dbPath = dir / "library.db";
    std::error_code ec;

    auto dbRes = kanariv::storage::Storage::open(dbPath.generic_string());
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());

    // Insert tracks: some rated, some not.
    kanariv::types::TrackRow t1{};
    t1.path = "/tmp/track_a.mp3";
    t1.title = "Track A";
    t1.rating = 5;
    for (int b = 0; b < 32; ++b)
        t1.fingerprint[b] = (uint8_t)(b + 1);
    auto ins1 = db->tracks().insertTrack(t1);
    REQUIRE(ins1.has_value());

    kanariv::types::TrackRow t2{};
    t2.path = "/tmp/track_b.mp3";
    t2.title = "Track B";
    t2.rating = 0;
    for (int b = 0; b < 32; ++b)
        t2.fingerprint[b] = (uint8_t)(b + 2);
    auto ins2 = db->tracks().insertTrack(t2);
    REQUIRE(ins2.has_value());

    ServiceConfig cfg;
    cfg.base.dbPath = dbPath;
    cfg.base.configPath = dir / "config.json";

    auto svcRes =
        kanariv::service::Service::create(cfg, kanariv::storage::makeStorage(std::move(db)));
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    std::jthread svcThread([&](std::stop_token st) { (void)svc->run(st); });
    std::this_thread::sleep_for(std::chrono::milliseconds(1000));

    // LibraryList with rating=5 should return only track A.
    {
        auto clientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(clientRes.has_value());
        auto client = std::move(clientRes.value());
        auto listRes = client.send(LibraryList{.limit = 50, .rating = 5});
        REQUIRE(listRes.has_value());
        auto* tracks = std::get_if<Tracks>(&*listRes);
        REQUIRE(tracks != nullptr);
        REQUIRE(tracks->tracks.size() == 1);
        CHECK(tracks->tracks[0].rating == 5);
    }

    // LibraryMaintenance report.
    {
        auto clientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(clientRes.has_value());
        auto client = std::move(clientRes.value());
        auto repRes =
            client.send(LibraryMaintenance{.action = "report", .dry_run = true, .library_id = 1});
        REQUIRE(repRes.has_value());
        auto* rep = std::get_if<LibraryMaintenanceReport>(&*repRes);
        REQUIRE(rep != nullptr);
        CHECK(rep->tracks_checked == 2);
        // Both tracks reference non-existent paths, so both should be missing.
        CHECK(rep->missing_tracks.size() == 2);
    }

    // LibraryMaintenance prune (dry_run=false) should delete missing tracks.
    {
        auto clientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(clientRes.has_value());
        auto client = std::move(clientRes.value());
        auto repRes =
            client.send(LibraryMaintenance{.action = "prune", .dry_run = false, .library_id = 1});
        REQUIRE(repRes.has_value());
        CHECK(std::holds_alternative<Empty>(*repRes));
    }

    // Verify tracks are gone.
    {
        auto clientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(clientRes.has_value());
        auto client = std::move(clientRes.value());
        auto listRes = client.send(LibraryList{.limit = 50});
        REQUIRE(listRes.has_value());
        auto* tracks = std::get_if<Tracks>(&*listRes);
        REQUIRE(tracks != nullptr);
        CHECK(tracks->tracks.empty());
    }

    // Shutdown (new connection).
    {
        auto shutdownClientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(shutdownClientRes.has_value());
        auto shutdownClient = std::move(shutdownClientRes.value());
        (void)shutdownClient.send(Shutdown{});
    }

    svcThread.request_stop();
    svcThread.join();
    svc.reset();

    std::filesystem::remove(dbPath, ec);
    std::filesystem::remove(dbPath.string() + "-wal", ec);
    std::filesystem::remove(dbPath.string() + "-shm", ec);
    std::filesystem::remove(cfg.base.configPath, ec);
}

TEST_CASE("SpectrumReq and Spectrum JSON round-trip", "[ipc]") {
    const Command cmd = SpectrumReq{.bands = 48};
    const auto cmdJson = toJson(cmd);
    REQUIRE(cmdJson.contains("type"));
    CHECK(cmdJson["type"].getOrThrow<std::string>() == "SpectrumReq");
    CHECK(cmdJson["bands"].getOrThrow<int>() == 48);

    const auto parsedCmd = commandFromJson(cmdJson);
    REQUIRE(parsedCmd.has_value());
    const auto* req = std::get_if<SpectrumReq>(&*parsedCmd);
    REQUIRE(req != nullptr);
    CHECK(req->bands == 48);

    const Result res = Spectrum{.active = true, .bands = {0, 128, 255}};
    const auto resJson = toJson(res);
    CHECK(resJson["type"].getOrThrow<std::string>() == "Spectrum");
    CHECK(resJson["active"].getOrThrow<bool>() == true);

    const auto parsedRes = resultFromJson(resJson);
    REQUIRE(parsedRes.has_value());
    const auto* sp = std::get_if<Spectrum>(&*parsedRes);
    REQUIRE(sp != nullptr);
    CHECK(sp->active);
    CHECK(sp->bands == std::vector<std::uint8_t>{0, 128, 255});
}

TEST_CASE("VisualizerFrameReq and VisualizerFrame JSON + binary round-trip", "[ipc]") {
    const Command cmd = VisualizerFrameReq{
        .bands = 48,
        .backend = std::string{"smart"},
        .reactivity = std::string{"punchy"},
        .binary = true,
    };
    const auto cmdJson = toJson(cmd);
    REQUIRE(cmdJson.contains("type"));
    CHECK(cmdJson["type"].getOrThrow<std::string>() == "VisualizerFrameReq");
    CHECK(cmdJson["bands"].getOrThrow<int>() == 48);
    CHECK(cmdJson["backend"].getOrThrow<std::string>() == "smart");
    CHECK(cmdJson["reactivity"].getOrThrow<std::string>() == "punchy");
    CHECK(cmdJson["binary"].getOrThrow<bool>() == true);

    const auto parsedCmd = commandFromJson(cmdJson);
    REQUIRE(parsedCmd.has_value());
    const auto* req = std::get_if<VisualizerFrameReq>(&*parsedCmd);
    REQUIRE(req != nullptr);
    CHECK(req->bands == 48);
    CHECK(req->backend == std::optional<std::string>{"smart"});
    CHECK(req->reactivity == std::optional<std::string>{"punchy"});
    CHECK(req->binary);

    // Fast-path wire parser check.
    const auto reqLine = serializeRequest(IpcRequest{.id = 7, .cmd = cmd});
    const auto fastParsed = deserializeRequest(reqLine);
    REQUIRE(fastParsed.has_value());
    CHECK(fastParsed->id == 7);
    const auto* fastReq = std::get_if<VisualizerFrameReq>(&fastParsed->cmd);
    REQUIRE(fastReq != nullptr);
    CHECK(fastReq->bands == 48);
    CHECK(fastReq->backend == std::optional<std::string>{"smart"});
    CHECK(fastReq->reactivity == std::optional<std::string>{"punchy"});
    CHECK(fastReq->binary);

    const VisualizerFrame vf{
        .active = true,
        .bands = {10, 120, 255},
        .bass_energy = 0.625f,
        .bass_punch = 0.875f,
        .mid_punch = 0.25f,
        .high_energy = 0.5f,
        .overall_energy = 0.75f,
        .backend = "smart",
        .reactivity = "punchy",
    };
    const auto resJson = toJson(Result{vf});
    CHECK(resJson["type"].getOrThrow<std::string>() == "VisualizerFrame");
    const auto parsedRes = resultFromJson(resJson);
    REQUIRE(parsedRes.has_value());
    const auto* out = std::get_if<VisualizerFrame>(&*parsedRes);
    REQUIRE(out != nullptr);
    CHECK(out->active);
    CHECK(out->bands == vf.bands);
    CHECK(out->bass_energy == vf.bass_energy);
    CHECK(out->bass_punch == vf.bass_punch);
    CHECK(out->mid_punch == vf.mid_punch);
    CHECK(out->high_energy == vf.high_energy);
    CHECK(out->overall_energy == vf.overall_energy);
    CHECK(out->backend == "smart");
    CHECK(out->reactivity == "punchy");

    // Compact binary frame check: 4-byte length hdr + 4-byte id + 1 kind + 3 flags + 20 f32 + 3 bands.
    const auto binFrame = frameReply(IpcReply{.id = 7, .result = Result{vf}}, true);
    REQUIRE(binFrame.has_value());
    REQUIRE(binFrame->size() == 4 + 28 + 3);
    CHECK(static_cast<std::uint8_t>((*binFrame)[8]) ==
          static_cast<std::uint8_t>(BinaryFrameKind::VisualizerFrame));
    CHECK(static_cast<std::uint8_t>((*binFrame)[9]) == 1);  // active
    CHECK(static_cast<std::uint8_t>((*binFrame)[10]) == 2); // smart
    CHECK(static_cast<std::uint8_t>((*binFrame)[11]) == 2); // punchy
    CHECK(static_cast<std::uint8_t>((*binFrame)[32]) == 10);
    CHECK(static_cast<std::uint8_t>((*binFrame)[33]) == 120);
    CHECK(static_cast<std::uint8_t>((*binFrame)[34]) == 255);
}

TEST_CASE("AudioFeaturesReq and AudioFeatures JSON round-trip", "[ipc]") {
    const Command cmd = AudioFeaturesReq{};
    const auto cmdJson = toJson(cmd);
    CHECK(cmdJson["type"].getOrThrow<std::string>() == "AudioFeaturesReq");

    auto parsedCmd = commandFromJson(cmdJson);
    REQUIRE(parsedCmd.has_value());
    CHECK(std::holds_alternative<AudioFeaturesReq>(*parsedCmd));

    AudioFeatures af{};
    af.active = true;
    af.bands = {0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f};
    af.harmonic_ratio = 0.75f;
    af.kick_triggered = true;
    af.bpm = 120.0f;
    af.frame_index = 42;
    const Result res = af;
    const auto resJson = toJson(res);
    CHECK(resJson["type"].getOrThrow<std::string>() == "AudioFeatures");

    auto parsedRes = resultFromJson(resJson);
    REQUIRE(parsedRes.has_value());
    const auto* got = std::get_if<AudioFeatures>(&*parsedRes);
    REQUIRE(got != nullptr);
    CHECK(got->active);
    CHECK(got->kick_triggered);
    CHECK(got->frame_index == 42);
    CHECK(got->bpm == 120.0f);
}

TEST_CASE("PlaylistRemove and PlaylistReorder JSON round-trip", "[ipc]") {
    {
        const Command cmd = PlaylistRemove{.pid = 3, .track_id = 42};
        const auto j = toJson(cmd);
        CHECK(j["type"].getOrThrow<std::string>() == "PlaylistRemove");
        const auto parsed = commandFromJson(j);
        REQUIRE(parsed.has_value());
        const auto* pr = std::get_if<PlaylistRemove>(&*parsed);
        REQUIRE(pr != nullptr);
        CHECK(pr->pid == 3);
        CHECK(pr->track_id == 42);
    }
    {
        const Command cmd = PlaylistReorder{.pid = 4, .from = 1, .to = 0};
        const auto j = toJson(cmd);
        CHECK(j["type"].getOrThrow<std::string>() == "PlaylistReorder");
        const auto parsed = commandFromJson(j);
        REQUIRE(parsed.has_value());
        const auto* pr = std::get_if<PlaylistReorder>(&*parsed);
        REQUIRE(pr != nullptr);
        CHECK(pr->pid == 4);
        CHECK(pr->from == 1);
        CHECK(pr->to == 0);
    }
}

TEST_CASE("daemon playlist save active queue, smart rejection, remove and reorder", "[ipc][cli]") {
    std::filesystem::path dir = tempDirPath("ipc_pl_fix");
    std::filesystem::path dbPath = dir / "library.db";
    std::error_code ec;

    ServiceConfig cfg;
    cfg.base.dbPath = dbPath;
    cfg.base.configPath = dir / "config.json";

    auto dbRes = kanariv::storage::Storage::open(dbPath.generic_string());
    REQUIRE(dbRes.has_value());
    auto db = std::move(dbRes.value());
    for (int64_t i = 1; i <= 3; ++i) {
        kanariv::types::TrackRow tr{};
        tr.path = "/tmp/pl_track_" + std::to_string(i) + ".flac";
        tr.title = "Track " + std::to_string(i);
        tr.fingerprint.fill(static_cast<uint8_t>(i));
        REQUIRE(db->tracks().insertTrack(tr).has_value());
    }

    std::shared_ptr<kanariv::storage::Storage> sharedDb(std::move(db));
    auto svcRes = kanariv::service::Service::create(cfg, kanariv::storage::makeStorage(sharedDb));
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    std::jthread svcThread([&](std::stop_token st) { (void)svc->run(st); });
    for (int i = 0; i < 100; ++i) {
        auto probe = IpcClient::connect(cfg.base.dbPath);
        if (probe.has_value())
            break;
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
    }

    auto sendCmd = [&](const Command& cmd) {
        auto clientRes = IpcClient::connect(cfg.base.dbPath);
        REQUIRE(clientRes.has_value());
        return clientRes->send(cmd);
    };

    // Create queue 2 and switch to it; enqueue tracks 1 and 2.
    auto qc = sendCmd(QueueCreate{.name = "second"});
    REQUIRE(qc.has_value());
    const int64_t q2 = std::get<QueueCreated>(*qc).id;
    REQUIRE(q2 != 1);
    REQUIRE(sendCmd(QueueSwitch{.qid = q2}).has_value());
    REQUIRE(sendCmd(QueueAdd{.query = "1"}).has_value());
    REQUIRE(sendCmd(QueueAdd{.query = "2"}).has_value());

    // PlaylistSave with omitted queue_id must save the active queue (q2), not queue 1.
    REQUIRE(sendCmd(PlaylistSave{.name = "from_q2"}).has_value());
    auto plist = sendCmd(PlaylistList{});
    REQUIRE(plist.has_value());
    const auto& playlists = std::get<Playlists>(*plist).playlists;
    REQUIRE(playlists.size() == 1);
    const int64_t pid = playlists[0].id;
    auto ptracks = sendCmd(PlaylistTracks{.pid = pid});
    REQUIRE(ptracks.has_value());
    REQUIRE(std::get<PlaylistData>(*ptracks).tracks.size() == 2);
    CHECK(std::get<PlaylistData>(*ptracks).tracks[0].id == 1);
    CHECK(std::get<PlaylistData>(*ptracks).tracks[1].id == 2);

    // Add track 3, reorder 2 -> 0, remove track 1.
    REQUIRE(sendCmd(PlaylistAdd{.pid = pid, .track_id = 3}).has_value());
    REQUIRE(sendCmd(PlaylistReorder{.pid = pid, .from = 2, .to = 0}).has_value());
    REQUIRE(sendCmd(PlaylistRemove{.pid = pid, .track_id = 1}).has_value());

    auto ptracksAfter = sendCmd(PlaylistTracks{.pid = pid});
    REQUIRE(ptracksAfter.has_value());
    const auto& finalTracks = std::get<PlaylistData>(*ptracksAfter).tracks;
    REQUIRE(finalTracks.size() == 2);
    CHECK(finalTracks[0].id == 3);
    CHECK(finalTracks[1].id == 2);

    // Smart playlist mutations must be rejected.
    auto spc = sendCmd(PlaylistCreate{.name = "smart", .smart_query = "rating=5"});
    REQUIRE(spc.has_value());
    const int64_t spid = std::get<PlaylistCreated>(*spc).id;
    auto sadd = sendCmd(PlaylistAdd{.pid = spid, .track_id = 1});
    REQUIRE_FALSE(sadd.has_value());
    CHECK(sadd.error().code == StatusCode::InvalidArg);
    auto srem = sendCmd(PlaylistRemove{.pid = spid, .track_id = 1});
    REQUIRE_FALSE(srem.has_value());
    CHECK(srem.error().code == StatusCode::InvalidArg);
    auto sreord = sendCmd(PlaylistReorder{.pid = spid, .from = 0, .to = 0});
    REQUIRE_FALSE(sreord.has_value());
    CHECK(sreord.error().code == StatusCode::InvalidArg);

    (void)sendCmd(Shutdown{});
    svcThread.request_stop();
    svcThread.join();
    svc.reset();
    std::filesystem::remove_all(dir, ec);
}

TEST_CASE("ConfigSet and ConfigReset update engine PlaybackPolicy live", "[ipc][service][config]") {
    std::filesystem::path dir = tempDirPath("ipc_live_config_policy");
    std::error_code ec;
    std::filesystem::create_directories(dir, ec);

    ServiceConfig cfg;
    cfg.inProcess = true;
    cfg.base.dbPath = dir / "library.db";
    cfg.base.configPath = dir / "config.json";

    auto svcRes = openServiceWithDatabase(cfg.base.dbPath.generic_string(), cfg);
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    REQUIRE(svc->dispatchCommand(ConfigSet{.key = "replayGain", .value = "album"}).has_value());
    REQUIRE(svc->dispatchCommand(ConfigSet{.key = "crossfadeMs", .value = "3500"}).has_value());
    REQUIRE(svc->dispatchCommand(ConfigSet{.key = "fadeInMs", .value = "120"}).has_value());
    REQUIRE(svc->dispatchCommand(ConfigSet{.key = "fadeOutMs", .value = "240"}).has_value());
    REQUIRE(svc->dispatchCommand(ConfigSet{.key = "interTrackGapMs", .value = "500"}).has_value());
    REQUIRE(
        svc->dispatchCommand(ConfigSet{.key = "clearStopsPlayback", .value = "false"}).has_value());

    auto policy = svc->engine().playbackPolicy();
    CHECK(policy.replayGain == kanariv::types::ReplayGainMode::Album);
    CHECK(policy.crossfadeMs == 3500);
    CHECK(policy.fadeInMs == 120);
    CHECK(policy.fadeOutMs == 240);
    CHECK(policy.interTrackGapMs == 500);

    // Invalid values are rejected without corrupting live policy.
    auto badCrossfade = svc->dispatchCommand(ConfigSet{.key = "crossfadeMs", .value = "-10"});
    REQUIRE_FALSE(badCrossfade.has_value());
    CHECK(badCrossfade.error().code == StatusCode::InvalidArg);
    CHECK(svc->engine().playbackPolicy().crossfadeMs == 3500);

    auto badRg = svc->dispatchCommand(ConfigSet{.key = "replayGain", .value = "loudness"});
    REQUIRE_FALSE(badRg.has_value());
    CHECK(badRg.error().code == StatusCode::InvalidArg);

    // ConfigReset restores engine playback policy to defaults immediately.
    REQUIRE(svc->dispatchCommand(ConfigReset{}).has_value());
    auto resetPolicy = svc->engine().playbackPolicy();
    CHECK(resetPolicy.replayGain == kanariv::types::ReplayGainMode::Off);
    CHECK(resetPolicy.crossfadeMs == 0);
    CHECK(resetPolicy.fadeInMs == 0);
    CHECK(resetPolicy.fadeOutMs == 0);
    CHECK(resetPolicy.interTrackGapMs == 0);

    svc.reset();
    std::filesystem::remove_all(dir, ec);
}

TEST_CASE("Preview stop protocol roundtrip and non-blocking cancel", "[ipc][service]") {
    Command stopCmd{Preview{.file = {}, .stop = true}};
    auto stopJson = toJson(stopCmd);
    auto stopBack = commandFromJson(stopJson);
    REQUIRE(stopBack.has_value());
    auto* parsedStop = std::get_if<Preview>(&*stopBack);
    REQUIRE(parsedStop != nullptr);
    CHECK(parsedStop->stop);

    Command startCmd{Preview{.file = "/music/clip.flac", .stop = false}};
    auto startJson = toJson(startCmd);
    auto startBack = commandFromJson(startJson);
    REQUIRE(startBack.has_value());
    auto* parsedStart = std::get_if<Preview>(&*startBack);
    REQUIRE(parsedStart != nullptr);
    CHECK_FALSE(parsedStart->stop);
    CHECK(parsedStart->file == "/music/clip.flac");

    std::filesystem::path dir = tempDirPath("ipc_preview_stop");
    std::error_code ec;
    std::filesystem::create_directories(dir, ec);

    ServiceConfig cfg;
    cfg.inProcess = true;
    cfg.base.dbPath = dir / "library.db";
    cfg.base.configPath = dir / "config.json";

    auto svcRes = openServiceWithDatabase(cfg.base.dbPath.generic_string(), cfg);
    REQUIRE(svcRes.has_value());
    auto svc = std::move(svcRes.value());

    // Stopping when idle succeeds cleanly without blocking.
    auto stopRes = svc->dispatchCommand(Preview{.file = {}, .stop = true});
    REQUIRE(stopRes.has_value());

    // Missing file returns NotFound immediately.
    auto missingRes =
        svc->dispatchCommand(Preview{.file = (dir / "does_not_exist.wav").string(), .stop = false});
    REQUIRE_FALSE(missingRes.has_value());
    CHECK(missingRes.error().code == StatusCode::NotFound);

    svc.reset();
    std::filesystem::remove_all(dir, ec);
}

TEST_CASE("LibraryStats since_ms filters top charts by history timestamp",
          "[ipc][storage][stats]") {
    Command statsCmd{LibraryStats{.top_tracks = 10,
                                  .top_albums = 10,
                                  .top_genres = 10,
                                  .top_artists = 10,
                                  .since_ms = 1700000000000LL}};
    auto parsed = commandFromJson(toJson(statsCmd));
    REQUIRE(parsed.has_value());
    auto* parsedStats = std::get_if<LibraryStats>(&*parsed);
    REQUIRE(parsedStats != nullptr);
    REQUIRE(parsedStats->since_ms.has_value());
    CHECK(*parsedStats->since_ms == 1700000000000LL);

    std::filesystem::path dir = tempDirPath("ipc_windowed_stats");
    std::error_code ec;
    std::filesystem::create_directories(dir, ec);

    auto dbRes = Storage::open((dir / "library.db").generic_string());
    REQUIRE(dbRes.has_value());
    auto db = std::shared_ptr<Storage>(std::move(*dbRes));

    kanariv::types::TrackRow oldTrack{};
    oldTrack.path = (dir / "old.flac").generic_string();
    oldTrack.fingerprint.fill(0x11);
    oldTrack.title = "Old Classic";
    oldTrack.artist = "Vintage Band";
    oldTrack.album = "Archive";
    oldTrack.genre = "Jazz";
    oldTrack.duration = 200.0;
    auto oldId = db->tracks().insertTrack(oldTrack);
    REQUIRE(oldId.has_value());

    kanariv::types::TrackRow recentTrack{};
    recentTrack.path = (dir / "recent.flac").generic_string();
    recentTrack.fingerprint.fill(0x22);
    recentTrack.title = "Fresh Track";
    recentTrack.artist = "Modern Artist";
    recentTrack.album = "New Release";
    recentTrack.genre = "Ambient";
    recentTrack.duration = 180.0;
    auto recentId = db->tracks().insertTrack(recentTrack);
    REQUIRE(recentId.has_value());

    const int64_t tOld = 1'000'000'000'000LL;
    const int64_t tCutoff = 1'700'000'000'000LL;
    const int64_t tRecent = 1'750'000'000'000LL;

    // Play oldTrack 3 times before cutoff, recentTrack 2 times after cutoff.
    for (int i = 0; i < 3; ++i)
        REQUIRE(db->history()
                    .markPlayed(*oldId, tOld + i * 1000, tOld + i * 1000 + 180000, 180000, 90.0, 1)
                    .has_value());
    for (int i = 0; i < 2; ++i)
        REQUIRE(db->history()
                    .markPlayed(*recentId, tRecent + i * 1000, tRecent + i * 1000 + 150000, 150000,
                                85.0, 1)
                    .has_value());

    ServiceConfig cfg;
    cfg.inProcess = true;
    cfg.base.dbPath = dir / "library.db";
    cfg.base.configPath = dir / "config.json";
    auto svcRes = Service::create(cfg, makeStorage(db));
    REQUIRE(svcRes.has_value());
    auto svc = std::move(*svcRes);

    // All-time stats rank oldTrack #1 (3 plays > 2 plays).
    auto allRes = svc->dispatchCommand(
        LibraryStats{.top_tracks = 10, .top_albums = 10, .top_genres = 10, .top_artists = 10});
    REQUIRE(allRes.has_value());
    const auto& allStats = std::get<kanariv::types::LibraryStats>(*allRes);
    REQUIRE(allStats.top_tracks.has_value());
    REQUIRE(allStats.top_tracks->size() == 2);
    CHECK(allStats.top_tracks->front().id == *oldId);

    // Windowed stats (>= tCutoff) include ONLY recentTrack (2 plays) and exclude oldTrack.
    auto winRes = svc->dispatchCommand(LibraryStats{.top_tracks = 10,
                                                    .top_albums = 10,
                                                    .top_genres = 10,
                                                    .top_artists = 10,
                                                    .since_ms = tCutoff});
    REQUIRE(winRes.has_value());
    const auto& winStats = std::get<kanariv::types::LibraryStats>(*winRes);
    REQUIRE(winStats.top_tracks.has_value());
    REQUIRE(winStats.top_tracks->size() == 1);
    CHECK(winStats.top_tracks->front().id == *recentId);
    CHECK(winStats.top_tracks->front().play_count == 2);
    REQUIRE(winStats.top_artists.has_value());
    REQUIRE(winStats.top_artists->size() == 1);
    CHECK(winStats.top_artists->front().name == "Modern Artist");
    CHECK(winStats.top_artists->front().total_plays == 2);
    REQUIRE(winStats.top_albums.has_value());
    REQUIRE(winStats.top_albums->size() == 1);
    CHECK(winStats.top_albums->front().name == "New Release");
    REQUIRE(winStats.top_genres.has_value());
    REQUIRE(winStats.top_genres->size() == 1);
    CHECK(winStats.top_genres->front().name == "Ambient");
    CHECK(winStats.total_play_time_ms == 300000);

    svc.reset();
    db.reset();
    std::filesystem::remove_all(dir, ec);
}
