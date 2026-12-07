#include <catch2/catch_test_macros.hpp>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <kanariv/storage/storage.hpp>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/media/source.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/types/record.hpp>
#include <memory>
#include <vector>

namespace {

std::vector<std::byte> makeTestWav(std::uint32_t sampleRate = 44100, std::size_t frames = 4410) {
    const std::uint32_t dataSize = static_cast<std::uint32_t>(frames * 2);
    std::vector<std::byte> out(44 + dataSize);
    auto writeU32 = [&](std::size_t off, std::uint32_t v) {
        out[off + 0] = static_cast<std::byte>(v & 0xffu);
        out[off + 1] = static_cast<std::byte>((v >> 8) & 0xffu);
        out[off + 2] = static_cast<std::byte>((v >> 16) & 0xffu);
        out[off + 3] = static_cast<std::byte>((v >> 24) & 0xffu);
    };
    auto writeU16 = [&](std::size_t off, std::uint16_t v) {
        out[off + 0] = static_cast<std::byte>(v & 0xffu);
        out[off + 1] = static_cast<std::byte>((v >> 8) & 0xffu);
    };
    auto writeTag = [&](std::size_t off, const char* tag) {
        for (std::size_t i = 0; i < 4; ++i)
            out[off + i] = static_cast<std::byte>(tag[i]);
    };

    writeTag(0, "RIFF");
    writeU32(4, 36 + dataSize);
    writeTag(8, "WAVE");
    writeTag(12, "fmt ");
    writeU32(16, 16);
    writeU16(20, 1); // PCM
    writeU16(22, 1); // mono
    writeU32(24, sampleRate);
    writeU32(28, sampleRate * 2);
    writeU16(32, 2);
    writeU16(34, 16);
    writeTag(36, "data");
    writeU32(40, dataSize);
    for (std::size_t i = 0; i < frames; ++i) {
        const double s = std::sin(2.0 * 3.14159265358979323846 * 440.0 * static_cast<double>(i) /
                                  static_cast<double>(sampleRate));
        const auto sample = static_cast<std::int16_t>(s * 16000.0);
        writeU16(44 + i * 2, static_cast<std::uint16_t>(sample));
    }
    return out;
}

} // namespace

TEST_CASE("MemorySource opens and decodes in-memory WAV", "[wasm][media]") {
    auto wav = makeTestWav(44100, 4410);
    kanariv::media::MemorySource src(wav, "tone.wav");
    REQUIRE(src.kind() == kanariv::media::Transport::memory);
    REQUIRE(src.displayName() == "tone.wav");
    REQUIRE(src.seekable());

    auto readerRes = src.open();
    REQUIRE(readerRes.has_value());
    auto reader = std::move(readerRes.value());

    auto decRes = kanariv::media::Decoder::open(*reader);
    REQUIRE(decRes.has_value());
    REQUIRE(decRes.value()->sampleRate() == 44100);
    REQUIRE(decRes.value()->channels() == 1);
    REQUIRE(decRes.value()->totalFrames() == 4410);
}

TEST_CASE("Engine single-threaded tick() plays MemorySource via SourceResolver", "[wasm][engine]") {
    auto dbRes = kanariv::storage::Storage::open(":memory:");
    REQUIRE(dbRes.has_value());
    auto db = std::shared_ptr<kanariv::storage::Storage>(std::move(dbRes.value()));

    kanariv::engine::EngineConfig cfg;
    cfg.enableMonitorThread = false;
    cfg.enableProducerThread = false;
    cfg.allowSimulatedPlayback = true;
    auto engRes = kanariv::engine::Engine::create(cfg);
    REQUIRE(engRes.has_value());
    auto& engine = *engRes.value();
    REQUIRE(engine.attachStorage(kanariv::storage::makeStorage(db)).has_value());

    auto wav = std::make_shared<std::vector<std::byte>>(makeTestWav(44100, 4410));
    engine.setSourceResolver(
        [wav](const kanariv::types::TrackRow& track)
            -> kanariv::utils::Expected<std::unique_ptr<kanariv::media::Reader>> {
            if (track.source.key == "mem://tone") {
                return kanariv::media::MemoryReader::open(*wav);
            }
            return std::unexpected(
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "not found"));
        });

    kanariv::types::TrackRow row;
    row.path = "mem://tone";
    row.title = "Tone";
    row.duration = 0.1;
    row.sample_rate = 44100;
    row.channels = 1;
    row.source.kind = kanariv::types::SourceKind::External;
    row.source.key = "mem://tone";
    row.source.available = true;
    auto ins = db->tracks().insertTrack(row);
    REQUIRE(ins.has_value());
    REQUIRE(db->queues().queueEnqueue(1, *ins).has_value());

    REQUIRE(engine.play().has_value());
    REQUIRE(engine.state() == kanariv::types::PlaybackState::Playing);
    REQUIRE(engine.tick().has_value());
    REQUIRE(engine.stop().has_value());
    REQUIRE(engine.state() == kanariv::types::PlaybackState::Stopped);
}
