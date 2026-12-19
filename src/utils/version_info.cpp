#include <format>
#include <kanariv/version.hpp>
#include <string>
#include <string_view>

namespace {

#if defined(__clang__)
constexpr std::string_view kCompilerName = "Clang " __clang_version__;
#elif defined(_MSC_VER)
#define KANARIV_STRINGIFY_IMPL(x) #x
#define KANARIV_STRINGIFY(x) KANARIV_STRINGIFY_IMPL(x)
constexpr std::string_view kCompilerName = "MSVC " KANARIV_STRINGIFY(_MSC_VER);
#else
#if defined(__GNUC__)
constexpr std::string_view kCompilerName = "GCC " __VERSION__;
#else
constexpr std::string_view kCompilerName = "unknown";
#endif
#endif

#if defined(_LIBCPP_VERSION)
constexpr std::string_view kRuntime = "libc++";
#elif defined(_MSVC_STL_VERSION)
constexpr std::string_view kRuntime = "MSVC STL";
#elif defined(__GLIBCXX__)
constexpr std::string_view kRuntime = "libstdc++";
#else
constexpr std::string_view kRuntime = "unknown";
#endif

#if defined(_WIN32)
constexpr std::string_view kPlatform = "windows";
#elif defined(__APPLE__)
constexpr std::string_view kPlatform = "macos";
#elif defined(__linux__)
constexpr std::string_view kPlatform = "linux";
#else
constexpr std::string_view kPlatform = "unknown";
#endif

#if defined(__x86_64__) || defined(_M_X64)
constexpr std::string_view kArch = "x86_64";
#elif defined(__aarch64__) || defined(_M_ARM64)
constexpr std::string_view kArch = "arm64";
#elif defined(__i386__) || defined(_M_IX86)
constexpr std::string_view kArch = "x86";
#else
constexpr std::string_view kArch = "unknown";
#endif

#if defined(NDEBUG)
constexpr std::string_view kBuild = "release";
#else
constexpr std::string_view kBuild = "debug";
#endif

constexpr std::string_view formatCppStd(long val) noexcept {
    if (val >= 202302L)
        return "C++23";
    if (val >= 202002L)
        return "C++20";
    if (val >= 201703L)
        return "C++17";
    if (val >= 201402L)
        return "C++14";
    if (val >= 201103L)
        return "C++11";
    return "unknown";
}

} // namespace

extern "C" KANARIV_API const char* kanariv_build_info_json() noexcept {
    static const std::string kJson = [] {
        return std::format(
            R"({{"version":"{}","short":"{}","commit":"{}","compiler":"{}","std":"{}","runtime":"{}","backend":"{}","linkage":"{}","build":"{}","os":"{}","arch":"{}","libs":"{}"}})",
            kanariv::version::version(), kanariv::version::shortVersion(),
            kanariv::version::versionCommit(), kCompilerName, formatCppStd(__cplusplus), kRuntime,
            kanariv::version::versionBackend(), kanariv::version::versionLinkage(), kBuild,
            kPlatform, kArch, kanariv::version::versionLibs());
    }();
    return kJson.c_str();
}
