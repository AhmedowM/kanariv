#include <cstdio>
#include <cstdlib>
#include <expected>
#include <filesystem>
#include <format>
#include <iostream>
#include <kanariv/config/config.hpp>
#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif
#include <kanariv/service/service.hpp>
#include <kanariv/utils/print.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/version.hpp>
#include <memory>
#include <string>
#include <system_error>
#include <utility>
#include <vector>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#else
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#ifdef __APPLE__
#include <mach-o/dyld.h>
#endif
#endif

#include "signals.hpp"

namespace {

#ifdef _WIN32
std::expected<void, std::uint32_t> selfDaemonize(const std::filesystem::path& configPath) {
    wchar_t exeBuf[MAX_PATH]{};
    DWORD len = GetModuleFileNameW(nullptr, exeBuf, MAX_PATH);
    if (len == 0 || len >= MAX_PATH) {
        DWORD err = GetLastError();
        return std::unexpected{static_cast<std::uint32_t>(err ? err : 1)};
    }
    std::wstring wCmd = L"\"";
    wCmd += exeBuf;
    wCmd += L"\" --foreground";
    if (!configPath.empty()) {
        wCmd += L" --config \"";
        wCmd += configPath.wstring();
        wCmd += L"\"";
    }
    std::vector<wchar_t> buf(wCmd.size() + 1, L'\0');
    for (std::size_t i = 0; i < wCmd.size(); ++i)
        buf[i] = wCmd[i];
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    if (!CreateProcessW(nullptr, buf.data(), nullptr, nullptr, FALSE, DETACHED_PROCESS, nullptr,
                        nullptr, &si, &pi)) {
        return std::unexpected{static_cast<std::uint32_t>(GetLastError())};
    }
    CloseHandle(pi.hProcess);
    CloseHandle(pi.hThread);
    return {};
}
#else
std::string selfExePath(const char* argv0) {
#ifdef __linux__
    char linkBuf[4096]{};
    if (ssize_t n = ::readlink("/proc/self/exe", linkBuf, sizeof(linkBuf) - 1); n > 0) {
        linkBuf[n] = '\0';
        return linkBuf;
    }
#elif defined(__APPLE__)
    char buf[4096]{};
    uint32_t size = sizeof(buf);
    if (_NSGetExecutablePath(buf, &size) == 0)
        return buf;
#endif
    return argv0 ? std::string{argv0} : std::string{"./kanarivd"};
}

std::expected<void, std::uint32_t> selfDaemonize(const char* argv0,
                                                 const std::filesystem::path& configPath) {
    const std::string exePath = selfExePath(argv0);
    std::string cfgStr = configPath.empty() ? std::string{} : configPath.generic_string();
    char* execArgv[5];
    int argc = 0;
    execArgv[argc++] = const_cast<char*>(exePath.c_str());
    execArgv[argc++] = const_cast<char*>("--foreground");
    if (!cfgStr.empty()) {
        execArgv[argc++] = const_cast<char*>("--config");
        execArgv[argc++] = const_cast<char*>(cfgStr.c_str());
    }
    execArgv[argc] = nullptr;

    pid_t pid = ::fork();
    if (pid < 0)
        return std::unexpected{static_cast<std::uint32_t>(errno)};
    if (pid > 0) {
        int status = 0;
        while (::waitpid(pid, &status, 0) < 0 && errno == EINTR) {
        }
        return {};
    }
    if (::setsid() < 0)
        ::_exit(1);
    pid_t grand = ::fork();
    if (grand < 0)
        ::_exit(1);
    if (grand > 0)
        ::_exit(0);
    if (::chdir("/") != 0) {
        // Best-effort: daemon continues even if root chdir is restricted.
    }
    const int devNull = ::open("/dev/null", O_RDWR);
    if (devNull >= 0) {
        ::dup2(devNull, STDIN_FILENO);
        ::dup2(devNull, STDOUT_FILENO);
        ::dup2(devNull, STDERR_FILENO);
        if (devNull > STDERR_FILENO)
            ::close(devNull);
    }
    ::execv(exePath.c_str(), execArgv);
    ::_exit(127);
}
#endif

void printDaemonUsage() {
    kanariv::println(std::cout,
                     "kanarivd - kanariv music player daemon\n"
                     "Usage: kanarivd [OPTIONS]\n"
                     "Options:\n"
                     "  -c, --config <PATH>  Path to config.json\n"
                     "      --db <PATH>      Override database path\n"
                     "      --socket <PATH>  Override IPC socket/pipe path\n"
                     "  -f, --foreground     Run daemon in the foreground\n"
                     "  -v, --version        Show version information\n"
                     "  -h, --help           Show this help message");
}

struct DaemonCliArgs {
    std::string configPath;
    std::string dbOverride;
    std::string socketOverride;
    bool foreground{false};
    bool showVersion{false};
    bool showHelp{false};
};

std::expected<DaemonCliArgs, std::string> parseDaemonArgs(int argc, char** argv) {
    DaemonCliArgs out;
    for (int i = 1; i < argc; ++i) {
        const std::string_view arg(argv[i]);
        auto nextVal = [&](const char* flag) -> std::expected<std::string, std::string> {
            if (i + 1 >= argc) {
                return std::unexpected{std::format("missing value for {}", flag)};
            }
            return std::string{argv[++i]};
        };
        if (arg == "-h" || arg == "--help") {
            out.showHelp = true;
            return out;
        } else if (arg == "-v" || arg == "--version") {
            out.showVersion = true;
        } else if (arg == "-f" || arg == "--foreground") {
            out.foreground = true;
        } else if (arg == "--daemon") {
            // Compatibility flag (ignored; daemon mode is always active).
        } else if (arg == "-c" || arg == "--config") {
            auto v = nextVal(argv[i]);
            if (!v)
                return std::unexpected{v.error()};
            out.configPath = std::move(*v);
        } else if (arg.starts_with("--config=")) {
            out.configPath = std::string{arg.substr(9)};
        } else if (arg == "--db") {
            auto v = nextVal("--db");
            if (!v)
                return std::unexpected{v.error()};
            out.dbOverride = std::move(*v);
        } else if (arg.starts_with("--db=")) {
            out.dbOverride = std::string{arg.substr(5)};
        } else if (arg == "--socket") {
            auto v = nextVal("--socket");
            if (!v)
                return std::unexpected{v.error()};
            out.socketOverride = std::move(*v);
        } else if (arg.starts_with("--socket=")) {
            out.socketOverride = std::string{arg.substr(9)};
        } else {
            return std::unexpected{std::format("unknown option: {}", arg)};
        }
    }
    return out;
}

} // namespace

int main(int argc, char** argv) {
    kanariv::app::cli::detail::ProcessStop processStop;

    auto parsed = parseDaemonArgs(argc, argv);
    if (!parsed) {
        std::cerr << std::format("kanarivd: {}\n", parsed.error());
        return 2;
    }
    if (parsed->showHelp) {
        printDaemonUsage();
        return 0;
    }
    if (parsed->showVersion) {
        kanariv::println(std::cout, "kanarivd {}", kanariv::version::version());
        return 0;
    }

    const std::string& configPath = parsed->configPath;
    const std::string& dbOverride = parsed->dbOverride;
    const std::string& socketOverride = parsed->socketOverride;
    const bool foreground = parsed->foreground;

    std::filesystem::path cfgFile{configPath};
    auto cfgExp = kanariv::config::loadConfig(cfgFile);
    kanariv::config::Config cfg;
    if (cfgExp) {
        cfg = std::move(*cfgExp);
    } else {
        std::cerr << std::format("warning: loadConfig failed ({}): {}\n",
                                 kanariv::utils::toString(cfgExp.error().code),
                                 cfgExp.error().message);
        cfg.dbPath = std::filesystem::path("library.db");
        cfg.configPath = cfgFile;
        cfg.device = "auto";
        cfg.logLevel = 2;
    }

    if (!dbOverride.empty()) {
        cfg.dbPath = std::filesystem::path{dbOverride};
    }
    if (!socketOverride.empty()) {
        cfg.socketPath = socketOverride;
    }

    if (!foreground) {
#ifdef _WIN32
        auto res = selfDaemonize(cfg.configPath);
#else
        auto res = selfDaemonize(argc > 0 ? argv[0] : nullptr, cfg.configPath);
#endif
        if (!res) {
            std::cerr << std::format("start failed: couldn't daemonize ({})\n", res.error());
            return 1;
        }
        return 0;
    }

    {
        std::error_code ec;
        auto parent = cfg.dbPath.parent_path();
        if (!parent.empty())
            std::filesystem::create_directories(parent, ec);
    }

    kanariv::service::ServiceConfig scfg{cfg};
    scfg.logToStderr = true;
#ifdef KANARIV_ENABLE_DATABASE
    auto db = kanariv::storage::Storage::open(scfg.base.dbPath.generic_string());
    if (!db) {
        std::cerr << std::format("start failed: {} (db: {})\n", db.error().message,
                                 scfg.base.dbPath.generic_string());
        return 1;
    }

    std::shared_ptr<kanariv::storage::Storage> database = std::move(db.value());
    auto storage = kanariv::storage::makeStorage(database);
#else
    scfg.enableMemoryQueue = true;
    kanariv::contracts::Storage storage{};
#endif
    auto svc = kanariv::service::Service::create(scfg, std::move(storage));
    if (!svc) {
        std::cerr << std::format("start failed: {} (db: {})\n", svc.error().message,
                                 scfg.base.dbPath.generic_string());
        return 1;
    }

    kanariv::println(std::cout, "starting daemon foreground at {} db={}", scfg.base.socketPath,
                     scfg.base.dbPath.generic_string());
    std::cout.flush();

    auto res = svc.value()->run(processStop.token());
    if (!res) {
        std::cerr << std::format("daemon error: {} (dbPath={})\n", res.error().message,
                                 scfg.base.dbPath.generic_string());
        return 1;
    }
    return 0;
}
