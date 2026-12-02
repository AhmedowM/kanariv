#include <blake3.h>

#include <array>
#include <cstddef>
#include <cstdint>
#include <expected>
#include <filesystem>
#include <fstream>
#include <ios>
#include <kanariv/fwd.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <system_error>

namespace kanariv::media::internal {

kanariv::utils::Expected<std::array<uint8_t, 32>>
computeFingerprint(const std::filesystem::path& path) {
    std::error_code ec;
    auto sz = std::filesystem::file_size(path, ec);
    if (ec)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, ec.message())};
    std::ifstream f(path, std::ios::binary);
    if (!f)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "cannot open file")};
    blake3_hasher hasher;
    blake3_hasher_init(&hasher);
    thread_local std::array<std::byte, sample> buf{};
    f.read(reinterpret_cast<char*>(buf.data()), static_cast<std::streamsize>(sample));
    if (f.bad())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "read error while hashing")};
    size_t n = static_cast<size_t>(f.gcount());
    if (n)
        blake3_hasher_update(&hasher, buf.data(), n);
    if (sz > sample) {
        f.clear();
        f.seekg(static_cast<std::streamoff>((sz - sample)), std::ios::beg);
        if (!f)
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                             "seek error while hashing")};
        f.read(reinterpret_cast<char*>(buf.data()), static_cast<std::streamsize>(sample));
        if (f.bad())
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                             "read error while hashing")};
        n = static_cast<size_t>(f.gcount());
        if (n)
            blake3_hasher_update(&hasher, buf.data(), n);
    }
    uint64_t sz64 = static_cast<uint64_t>(sz);
    blake3_hasher_update(&hasher, &sz64, sizeof(sz64));
    uint32_t ver = 1;
    blake3_hasher_update(&hasher, &ver, sizeof(ver));
    std::array<uint8_t, 32> out{};
    blake3_hasher_finalize(&hasher, out.data(), out.size());
    return out;
}

kanariv::utils::Expected<std::array<uint8_t, 32>>
computeFullFingerprint(const std::filesystem::path& path) {
    std::ifstream f(path, std::ios::binary);
    if (!f)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                         "cannot open file for hashing")};
    blake3_hasher hasher;
    blake3_hasher_init(&hasher);
    std::array<std::byte, 8192> buf{};
    while (f.read(reinterpret_cast<char*>(buf.data()), static_cast<std::streamsize>(buf.size())) ||
           f.gcount())
        blake3_hasher_update(&hasher, buf.data(), static_cast<size_t>(f.gcount()));
    // A short read must not become a valid-looking digest of a prefix.
    if (f.bad())
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "read error while hashing")};
    std::array<uint8_t, 32> out{};
    blake3_hasher_finalize(&hasher, out.data(), out.size());
    return out;
}

std::array<uint8_t, 32> computeFingerprint(std::span<const std::byte> data) noexcept {
    blake3_hasher hasher;
    blake3_hasher_init(&hasher);
    const size_t headLen = (std::min)(data.size(), sample);
    if (headLen > 0)
        blake3_hasher_update(&hasher, data.data(), headLen);
    if (data.size() > sample) {
        const size_t tailOff = data.size() - sample;
        blake3_hasher_update(&hasher, data.data() + tailOff, sample);
    }
    const uint64_t sz64 = static_cast<uint64_t>(data.size());
    blake3_hasher_update(&hasher, &sz64, sizeof(sz64));
    const uint32_t ver = 1;
    blake3_hasher_update(&hasher, &ver, sizeof(ver));
    std::array<uint8_t, 32> out{};
    blake3_hasher_finalize(&hasher, out.data(), out.size());
    return out;
}

} // namespace kanariv::media::internal
