#pragma once

/**
 * @file ipc_io.hpp
 * @brief Exact-length, cancellable pipe/socket transfers for the IPC server.
 * @ingroup kanariv_service
 * @details Uses Windows OVERLAPPED I/O (zero polling) and POSIX O_NONBLOCK + poll()
 * so transfers wake on kernel events while honoring deadlines and stop tokens.
 *
 * Internal header: lives in `src/`, not installed.
 */

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <span>
#include <stop_token>

#ifdef _WIN32
#include <kanariv/windows_fwd.hpp>
#else
#include <fcntl.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>

#include <cerrno>
#endif

namespace kanariv::service::detail {

enum class IoStatus : std::uint8_t {
    Ok,
    Closed,
    Timeout,
    Stopped,
};

inline constexpr std::size_t readChunk = 64 * 1024;
inline constexpr std::size_t writeChunk = 4096;

#ifdef _WIN32

inline constexpr DWORD pipeNoWait = 0x00000001UL;
inline constexpr DWORD fileFlagOverlapped = 0x40000000UL;
inline constexpr DWORD errorNoData = 232UL;
inline constexpr DWORD errorBrokenPipe = 109UL;
inline constexpr DWORD errorPipeNotConnected = 233UL;
inline constexpr DWORD errorIoPending = 997UL;
inline constexpr DWORD waitObject0 = 0x00000000UL;
inline constexpr DWORD waitInfinite = 0xFFFFFFFFUL;

struct IoOverlapped {
    std::uintptr_t Internal{0};
    std::uintptr_t InternalHigh{0};
    DWORD Offset{0};
    DWORD OffsetHigh{0};
    HANDLE hEvent{nullptr};
};

extern "C" {
__declspec(dllimport) HANDLE __stdcall CreateEventW(void*, int, int, const wchar_t*);
__declspec(dllimport) int __stdcall SetEvent(HANDLE);
__declspec(dllimport) int __stdcall ResetEvent(HANDLE);
__declspec(dllimport) DWORD __stdcall WaitForMultipleObjects(DWORD, const HANDLE*, int, DWORD);
__declspec(dllimport) int __stdcall CancelIoEx(HANDLE, IoOverlapped*);
__declspec(dllimport) int __stdcall GetOverlappedResult(HANDLE, IoOverlapped*, DWORD*, int);
__declspec(dllimport) void __stdcall Sleep(DWORD);
}

inline bool setNonBlocking(HANDLE pipe) noexcept {
    DWORD mode = pipeReadModeByte | pipeNoWait;
    return ::SetNamedPipeHandleState(pipe, &mode, nullptr, nullptr) != 0;
}

inline IoStatus overlappedTransfer(HANDLE pipe, bool isRead, void* buf, DWORD len,
                                   DWORD& transferred, std::stop_token st,
                                   std::chrono::steady_clock::time_point deadline) {
    struct EventHandle {
        HANDLE h{nullptr};
        EventHandle() noexcept : h(CreateEventW(nullptr, 1, 0, nullptr)) {}
        ~EventHandle() {
            if (h)
                ::CloseHandle(h);
        }
    };
    thread_local EventHandle ioEvent;
    if (!ioEvent.h)
        return IoStatus::Closed;

    for (;;) {
        if (st.stop_requested())
            return IoStatus::Stopped;
        ResetEvent(ioEvent.h);

        IoOverlapped ov{};
        ov.hEvent = ioEvent.h;
        const BOOL ok = isRead
                            ? ::ReadFile(pipe, buf, len, &transferred,
                                         reinterpret_cast<LPVOID>(&ov))
                            : ::WriteFile(pipe, buf, len, &transferred,
                                          reinterpret_cast<LPVOID>(&ov));
        if (ok) {
            if (transferred == 0) {
                if (isRead)
                    return IoStatus::Closed;
                if (std::chrono::steady_clock::now() >= deadline)
                    return IoStatus::Timeout;
                Sleep(2);
                continue;
            }
            return IoStatus::Ok;
        }
        const DWORD err = ::GetLastError();
        if (err == errorNoData) {
            if (std::chrono::steady_clock::now() >= deadline)
                return IoStatus::Timeout;
            Sleep(2);
            continue;
        }
        if (err != errorIoPending)
            return IoStatus::Closed;

        HANDLE stopEvt = CreateEventW(nullptr, 1, 0, nullptr);
        if (!stopEvt) {
            (void)CancelIoEx(pipe, &ov);
            DWORD ignored = 0;
            (void)GetOverlappedResult(pipe, &ov, &ignored, 1);
            return IoStatus::Closed;
        }
        struct StopGuard {
            HANDLE h;
            ~StopGuard() { ::CloseHandle(h); }
        } stopGuard{stopEvt};
        if (st.stop_requested())
            SetEvent(stopEvt);
        std::stop_callback cb(st, [stopEvt] { SetEvent(stopEvt); });

        const auto now = std::chrono::steady_clock::now();
        DWORD waitMs = 0;
        if (now < deadline) {
            const auto rem = std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now);
            waitMs = rem.count() > 0xFFFFFFFELL ? 0xFFFFFFFEUL : static_cast<DWORD>(rem.count());
        }
        HANDLE handles[2] = {ioEvent.h, stopEvt};
        const DWORD w = WaitForMultipleObjects(2, handles, 0, waitMs);
        if (w == waitObject0) {
            if (!GetOverlappedResult(pipe, &ov, &transferred, 0))
                return IoStatus::Closed;
            if (isRead && transferred == 0)
                return IoStatus::Closed;
            return IoStatus::Ok;
        }
        (void)CancelIoEx(pipe, &ov);
        DWORD ignored = 0;
        (void)GetOverlappedResult(pipe, &ov, &ignored, 1);
        return (w == waitObject0 + 1 || st.stop_requested()) ? IoStatus::Stopped
                                                             : IoStatus::Timeout;
    }
}

inline IoStatus readExact(HANDLE pipe, std::span<std::byte> out, std::stop_token st,
                          std::chrono::steady_clock::time_point deadline) {
    std::size_t got = 0;
    while (got < out.size()) {
        if (st.stop_requested())
            return IoStatus::Stopped;
        const std::size_t chunk = (out.size() - got < readChunk) ? out.size() - got : readChunk;
        DWORD transferred = 0;
        const IoStatus res =
            overlappedTransfer(pipe, true, out.data() + got, static_cast<DWORD>(chunk),
                               transferred, st, deadline);
        if (res != IoStatus::Ok)
            return res;
        got += static_cast<std::size_t>(transferred);
    }
    return IoStatus::Ok;
}

inline IoStatus writeAll(HANDLE pipe, std::span<const std::byte> data, std::stop_token st,
                         std::chrono::steady_clock::time_point deadline) {
    std::size_t sent = 0;
    while (sent < data.size()) {
        if (st.stop_requested())
            return IoStatus::Stopped;
        const std::size_t chunk =
            (data.size() - sent < writeChunk) ? data.size() - sent : writeChunk;
        DWORD transferred = 0;
        const IoStatus res = overlappedTransfer(
            pipe, false, const_cast<std::byte*>(data.data() + sent), static_cast<DWORD>(chunk),
            transferred, st, deadline);
        if (res != IoStatus::Ok)
            return res;
        if (transferred == 0)
            return IoStatus::Closed;
        sent += static_cast<std::size_t>(transferred);
    }
    return IoStatus::Ok;
}

#else

inline bool configureSocket(int fd) noexcept {
    const int flags = ::fcntl(fd, F_GETFL, 0);
    if (flags < 0 || ::fcntl(fd, F_SETFL, flags | O_NONBLOCK) != 0)
        return false;
#if defined(SO_NOSIGPIPE)
    int noSigpipe = 1;
    (void)::setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSigpipe, sizeof(noSigpipe));
#endif
    return true;
}

inline IoStatus waitReady(int fd, short events, std::stop_token st,
                          std::chrono::steady_clock::time_point deadline) {
    while (true) {
        if (st.stop_requested())
            return IoStatus::Stopped;
        const auto now = std::chrono::steady_clock::now();
        if (now >= deadline)
            return IoStatus::Timeout;
        const auto rem = std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
        const int slice = static_cast<int>(rem > 50 ? 50 : (rem < 1 ? 1 : rem));
        pollfd pfd{fd, events, 0};
        const int rc = ::poll(&pfd, 1, slice);
        if (rc > 0)
            return IoStatus::Ok;
        if (rc == 0)
            continue;
        if (errno == EINTR)
            continue;
        return IoStatus::Closed;
    }
}

inline IoStatus readExact(int fd, std::span<std::byte> out, std::stop_token st,
                          std::chrono::steady_clock::time_point deadline) {
    std::size_t got = 0;
    while (got < out.size()) {
        if (st.stop_requested())
            return IoStatus::Stopped;
        const ::ssize_t n =
            ::recv(fd, reinterpret_cast<char*>(out.data()) + got, out.size() - got, 0);
        if (n > 0) {
            got += static_cast<std::size_t>(n);
            continue;
        }
        if (n == 0)
            return IoStatus::Closed;
        if (errno == EINTR)
            continue;
        if (errno != EAGAIN && errno != EWOULDBLOCK)
            return IoStatus::Closed;
        const IoStatus w = waitReady(fd, POLLIN, st, deadline);
        if (w != IoStatus::Ok)
            return w;
    }
    return IoStatus::Ok;
}

#if defined(MSG_NOSIGNAL)
inline constexpr int sendFlags = MSG_NOSIGNAL;
#else
inline constexpr int sendFlags = 0;
#endif

inline IoStatus writeAll(int fd, std::span<const std::byte> data, std::stop_token st,
                         std::chrono::steady_clock::time_point deadline) {
    std::size_t sent = 0;
    while (sent < data.size()) {
        if (st.stop_requested())
            return IoStatus::Stopped;
        const ::ssize_t n = ::send(fd, reinterpret_cast<const char*>(data.data()) + sent,
                                   data.size() - sent, sendFlags);
        if (n > 0) {
            sent += static_cast<std::size_t>(n);
            continue;
        }
        if (n == 0)
            return IoStatus::Closed;
        if (errno == EINTR)
            continue;
        if (errno != EAGAIN && errno != EWOULDBLOCK)
            return IoStatus::Closed;
        const IoStatus w = waitReady(fd, POLLOUT, st, deadline);
        if (w != IoStatus::Ok)
            return w;
    }
    return IoStatus::Ok;
}

#endif

} // namespace kanariv::service::detail
