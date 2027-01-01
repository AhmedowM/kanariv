#pragma once

/**
 * @file math.hpp
 * @brief Miscellaneous math utilities.
 * @ingroup kanariv_utils
 * @note This header is fully inline; no .cpp is required.
 */

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <filesystem>
#include <format>
#include <string>
#include <string_view>

namespace kanariv::utils {

/**
 * @brief Clamps a volume value to the valid range [0.0, 1.0].
 * @ingroup kanariv_utils
 * @param v Volume value to clamp.
 * @return Clamped volume; 0.0 for NaN/infinity.
 */
/**
 * @brief Converts a filesystem timestamp to portable Unix epoch seconds.
 * @ingroup kanariv_utils
 */
[[nodiscard]] inline std::int64_t
fileTimeToUnixSeconds(std::filesystem::file_time_type ft) noexcept {
    // Prefer C++20 file_clock::to_sys (exact epoch offset, zero clock-sampling
    // jitter across second boundaries) when provided by the standard library.
    return [](auto t) noexcept -> std::int64_t {
        using Clock = typename decltype(t)::clock;
        if constexpr (requires { Clock::to_sys(t); }) {
            return std::chrono::duration_cast<std::chrono::seconds>(
                       Clock::to_sys(t).time_since_epoch())
                .count();
        } else {
            const auto sysNow = std::chrono::system_clock::now();
            const auto fileNow = Clock::now();
            return std::chrono::duration_cast<std::chrono::seconds>(
                       (sysNow + (t - fileNow)).time_since_epoch())
                .count();
        }
    }(ft);
}

[[nodiscard]] inline float clampVolume(float v) noexcept {
    if (!std::isfinite(v))
        return 0.0f;
    return std::clamp(v, 0.0f, 1.0f);
}

/**
 * @brief Converts 32 bytes to a 64-char lowercase hex string.
 * @ingroup kanariv_utils
 * @param bytes Input bytes.
 * @return Lowercase hex string.
 */
[[nodiscard]] inline std::string toHex(const std::array<std::uint8_t, 32>& bytes) {
    static const char* digits = "0123456789abcdef";
    std::string s;
    s.reserve(64);
    for (std::uint8_t b : bytes) {
        s.push_back(digits[b >> 4]);
        s.push_back(digits[b & 0xf]);
    }
    return s;
}

/**
 * @brief Parses a 64-char hex string into 32 bytes.
 * @ingroup kanariv_utils
 * @param hexStr Hex view (must be 64 chars, case-insensitive).
 * @param out Output bytes.
 * @return true on success, false on length/character error.
 */
inline bool fromHex(std::string_view hexStr, std::array<std::uint8_t, 32>& out) {
    if (hexStr.size() != 64)
        return false;
    auto value = [](char c) -> int {
        if (c >= '0' && c <= '9')
            return c - '0';
        if (c >= 'a' && c <= 'f')
            return c - 'a' + 10;
        if (c >= 'A' && c <= 'F')
            return c - 'A' + 10;
        return -1;
    };
    for (int i = 0; i < 32; i++) {
        int hi = value(hexStr[i * 2]);
        int lo = value(hexStr[i * 2 + 1]);
        if (hi < 0 || lo < 0)
            return false;
        out[i] = static_cast<std::uint8_t>((hi << 4) | lo);
    }
    return true;
}

/**
 * @brief Formats seconds as mm:ss or hh:mm:ss.
 * @ingroup kanariv_utils
 * @param secs Position or duration in seconds. Negative and non-finite values
 * clamp to 0; values above 1e9 seconds clamp to 1e9 (long is 32-bit on
 * Windows, so the cast must stay inside its range).
 * @return Formatted time string.
 */
[[nodiscard]] inline std::string formatClock(double secs) {
    constexpr double maxSeconds = 1e9; // safely inside a 32-bit long
    if (!std::isfinite(secs))
        secs = 0.0;
    secs = std::clamp(secs, 0.0, maxSeconds);
    long total = static_cast<long>(secs);
    if (long h = total / 3600; h > 0)
        return std::format("{:02}:{:02}:{:02}", h, (total % 3600) / 60, total % 60);
    return std::format("{:02}:{:02}", (total % 3600) / 60, total % 60);
}

} // namespace kanariv::utils
