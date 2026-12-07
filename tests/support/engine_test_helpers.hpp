#pragma once

#include <cstdint>
#include <expected>
#include <filesystem>
#include <fstream>
#include <kanariv/storage/storage.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace kanariv::test_helpers {

inline kanariv::utils::Expected<std::unique_ptr<kanariv::engine::Engine>>
openEngineWithDatabase(std::string_view path, const kanariv::engine::EngineConfig& config) {
    auto Storage = kanariv::storage::Storage::open(path);
    if (!Storage)
        return std::unexpected(Storage.error());

    auto engine = kanariv::engine::Engine::create(config);
    if (!engine)
        return std::unexpected(engine.error());

    auto instance = std::move(engine.value());
    std::shared_ptr<kanariv::storage::Storage> sharedDatabase(std::move(Storage.value()));
    if (auto attached =
            instance->attachStorage(kanariv::storage::makeStorage(std::move(sharedDatabase)));
        !attached)
        return std::unexpected(attached.error());
    return instance;
}
inline kanariv::utils::Expected<std::unique_ptr<kanariv::service::Service>>
openServiceWithDatabase(std::string_view path, const kanariv::service::ServiceConfig& config) {
    auto Storage = kanariv::storage::Storage::open(path);
    if (!Storage)
        return std::unexpected(Storage.error());

    return kanariv::service::Service::create(config,
                                             kanariv::storage::makeStorage(std::move(Storage.value())));
}

inline std::string ensureSilentWav(std::string_view name, double seconds = 10.0) {
    auto dir = std::filesystem::temp_directory_path() / "kanariv_test_wavs";
    std::error_code ec;
    std::filesystem::create_directories(dir, ec);
    auto path = dir / std::string(name);
    const std::uint32_t sampleRate = 8000;
    const std::uint32_t numSamples = static_cast<std::uint32_t>(sampleRate * seconds);
    const std::uint32_t dataBytes = numSamples * 2;
    const std::uint64_t expectedSize = 44ULL + dataBytes;
    if (std::filesystem::exists(path, ec) && std::filesystem::file_size(path, ec) == expectedSize) {
        return path.generic_string();
    }
    {
        const std::uint32_t riffSize = 36 + dataBytes;
        const std::uint32_t fmtSize = 16;
        const std::uint16_t audioFmt = 1;
        const std::uint16_t channels = 1;
        const std::uint32_t byteRate = sampleRate * 2;
        const std::uint16_t blockAlign = 2;
        const std::uint16_t bitsPerSample = 16;
        std::ofstream out(path, std::ios::binary);
        out.write("RIFF", 4);
        out.write(reinterpret_cast<const char*>(&riffSize), 4);
        out.write("WAVEfmt ", 8);
        out.write(reinterpret_cast<const char*>(&fmtSize), 4);
        out.write(reinterpret_cast<const char*>(&audioFmt), 2);
        out.write(reinterpret_cast<const char*>(&channels), 2);
        out.write(reinterpret_cast<const char*>(&sampleRate), 4);
        out.write(reinterpret_cast<const char*>(&byteRate), 4);
        out.write(reinterpret_cast<const char*>(&blockAlign), 2);
        out.write(reinterpret_cast<const char*>(&bitsPerSample), 2);
        out.write("data", 4);
        out.write(reinterpret_cast<const char*>(&dataBytes), 4);
        std::vector<char> zeros(dataBytes, 0);
        out.write(zeros.data(), static_cast<std::streamsize>(zeros.size()));
    }
    return path.generic_string();
}

} // namespace kanariv::test_helpers
