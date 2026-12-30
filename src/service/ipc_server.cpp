#include "ipc_io.hpp"
#include "ipc_server.hpp"

#include <array>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <exception>
#include <expected>
#include <filesystem>
#include <format>
#include <functional>
#include <kanariv/config/config.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/ipc/protocol.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <memory>
#include <mutex>
#include <stop_token>
#include <string>
#include <string_view>
#include <thread>
#include <utility>
#include <vector>

#ifndef _WIN32
#ifndef __EMSCRIPTEN__
#include <poll.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#endif
#include <unistd.h>

#include <cerrno>
#include <cstring>
#endif

namespace {

constexpr std::size_t workerPoolSize = 12;
constexpr std::size_t maxClients = 32;
constexpr std::chrono::milliseconds requestTimeout{5000};
constexpr std::chrono::milliseconds replyTimeout{5000};

template <typename Write>
void sendErrorFrame(Write&& write, kanariv::utils::StatusCode code, std::string_view message) {
    try {
        kanariv::ipc::IpcReply reply;
        reply.id = 0;
        reply.result = std::unexpected{kanariv::utils::makeError(code, message)};
        std::string json = kanariv::ipc::serializeReply(reply);
        auto framed = kanariv::ipc::frame(json);
        if (framed)
            (void)write(*framed);
    } catch (...) {
    }
}

#ifdef _WIN32
std::wstring utf8ToWide(std::string_view s) {
    if (s.empty())
        return {};
    int wlen = MultiByteToWideChar(65001 /*CP_UTF8*/, 0, s.data(), static_cast<int>(s.size()),
                                   nullptr, 0);
    if (wlen <= 0)
        return {};
    std::wstring w(static_cast<std::size_t>(wlen), L'\0');
    MultiByteToWideChar(65001, 0, s.data(), static_cast<int>(s.size()), w.data(), wlen);
    return w;
}

constexpr wchar_t pipeSddl[] = L"D:(A;;GA;;;OW)(A;;GA;;;BA)(A;;GA;;;SY)";

struct PipeSecurityAttributes {
    DWORD nLength{0};
    LPVOID descriptor{nullptr};
    BOOL inherit{0};
};

class PipeDacl {
  public:
    PipeDacl() {
        sa_.nLength = sizeof(sa_);
        LPVOID sd = nullptr;
        DWORD len = 0;
        if (::ConvertStringSecurityDescriptorToSecurityDescriptorW(pipeSddl, sddlRevision1, &sd,
                                                                   &len) &&
            sd) {
            sa_.descriptor = sd;
        }
    }
    ~PipeDacl() {
        if (sa_.descriptor)
            ::LocalFree(sa_.descriptor);
    }
    PipeDacl(const PipeDacl&) = delete;
    PipeDacl& operator=(const PipeDacl&) = delete;
    LPVOID attributes() {
        return sa_.descriptor ? &sa_ : nullptr;
    }

  private:
    PipeSecurityAttributes sa_{};
};

using ClientHandle = HANDLE;
inline void closeHandle(ClientHandle h) noexcept {
    if (h && h != invalidHandleValue)
        ::CloseHandle(h);
}
#else
using ClientHandle = int;
inline void closeHandle(ClientHandle fd) noexcept {
    if (fd >= 0)
        ::close(fd);
}
#endif

} // namespace

namespace kanariv::service {

struct IpcServer::Impl {
    using DispatchFn =
        std::function<kanariv::utils::Expected<kanariv::ipc::Result>(const kanariv::ipc::Command&)>;

    kanariv::utils::Expected<void> listen(const std::filesystem::path& dbPath,
                                          std::string_view socketPathOverride);
    void run(std::stop_token st, DispatchFn dispatch);
    void retireClient();
    void shutdown();

    void enqueueClient(ClientHandle handle, const DispatchFn& dispatch, std::stop_token st);
    void serveClient(ClientHandle handle, std::stop_token ct, const DispatchFn& dispatch);

    std::atomic<bool> running_{false};
    std::jthread acceptThread_;
    std::vector<std::jthread> workers_;
    std::deque<ClientHandle> pendingQueue_;
    std::size_t activeClients_{0};
    std::mutex queueMtx_;
    std::condition_variable queueCv_;
    std::mutex cvMtx_;
    std::condition_variable cv_;
    std::string socketPath_;
    std::stop_source stopSource_;
    struct StopCb {
        Impl* self;
        void operator()() const noexcept {
            self->stopSource_.request_stop();
#ifdef _WIN32
            HANDLE stopH = reinterpret_cast<HANDLE>(self->stopEvent_.load());
            if (stopH)
                detail::SetEvent(stopH);
#endif
            self->queueCv_.notify_all();
            self->cv_.notify_all();
        }
    };
    std::optional<std::stop_callback<StopCb>> stopCb_;
    std::atomic<std::intptr_t> pipeHandle_{-1};
#ifdef _WIN32
    std::atomic<std::intptr_t> stopEvent_{-1};
#endif
};

IpcServer::IpcServer() : impl_(std::make_unique<Impl>()) {}

IpcServer::~IpcServer() {
    shutdown();
}

kanariv::utils::Expected<void> IpcServer::listen(const std::filesystem::path& dbPath,
                                                 std::string_view socketPathOverride) {
    return impl_->listen(dbPath, socketPathOverride);
}

void IpcServer::run(
    std::stop_token st,
    std::function<kanariv::utils::Expected<kanariv::ipc::Result>(const kanariv::ipc::Command&)>
        dispatch) {
    impl_->run(st, std::move(dispatch));
}

void IpcServer::retireClient() {
    impl_->retireClient();
}

void IpcServer::shutdown() {
    impl_->shutdown();
}

kanariv::utils::Expected<void> IpcServer::Impl::listen(const std::filesystem::path& dbPath,
                                                       std::string_view socketPathOverride) {
#ifdef __EMSCRIPTEN__
    (void)dbPath;
    (void)socketPathOverride;
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "IPC server is not supported on WebAssembly")};
#else
    kanariv::utils::Expected<std::string> sp;
    if (!socketPathOverride.empty()) {
        sp = std::string(socketPathOverride.data(), socketPathOverride.size());
    } else {
        sp = kanariv::config::socketPathFor(dbPath);
    }
    if (!sp)
        return std::unexpected{sp.error()};
    socketPath_ = *sp;
    running_.store(false);

#ifdef _WIN32
    HANDLE prev = reinterpret_cast<HANDLE>(pipeHandle_.exchange(-1));
    if (prev && prev != invalidHandleValue) {
        ::CloseHandle(prev);
    }
    std::wstring w = utf8ToWide(socketPath_);
    PipeDacl dacl;
    HANDLE h = ::CreateNamedPipeW(
        w.c_str(), pipeAccessDuplex | detail::fileFlagOverlapped, pipeTypeByte | pipeWait,
        pipeUnlimited, 16384, 16384, 0, dacl.attributes());
    if (h == invalidHandleValue) {
        DWORD err = ::GetLastError();
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::Io, std::format("CreateNamedPipeW failed: {}", err))};
    }
    pipeHandle_.store(reinterpret_cast<std::intptr_t>(h));
    return {};
#else
    int prevFd = static_cast<int>(pipeHandle_.exchange(-1));
    if (prevFd >= 0) {
        ::close(prevFd);
    }
    std::error_code ec;
    auto parent = std::filesystem::path(socketPath_).parent_path();
    bool createdParent = false;
    if (!parent.empty()) {
        createdParent = std::filesystem::create_directories(parent, ec);
    }
    if (createdParent && !ec) {
        std::error_code ec2;
        std::filesystem::permissions(parent, std::filesystem::perms::owner_all,
                                     std::filesystem::perm_options::replace, ec2);
    }
    int fd = ::socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "socket failed")};
    }
    std::string sockStr = socketPath_;
    ::unlink(sockStr.c_str());
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    if (sockStr.size() >= sizeof(addr.sun_path)) {
        ::close(fd);
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "socket path too long")};
    }
    std::memcpy(addr.sun_path, sockStr.c_str(), sockStr.size() + 1);
    if (::bind(fd, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) != 0) {
        ::close(fd);
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "bind failed")};
    }
    (void)::fchmod(fd, S_IRWXU);
    if (::listen(fd, 16) != 0) {
        ::close(fd);
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Io, "listen failed")};
    }
    pipeHandle_.store(fd);
    return {};
#endif
#endif // __EMSCRIPTEN__
}

void IpcServer::Impl::serveClient(ClientHandle handle, std::stop_token ct,
                                  const DispatchFn& dispatch) {
    auto writeReply = [handle, ct](std::span<const std::byte> bytes) {
        return detail::writeAll(handle, bytes, ct, std::chrono::steady_clock::now() + replyTimeout);
    };
    try {
#ifndef _WIN32
        if (!detail::configureSocket(handle)) {
            closeHandle(handle);
            return;
        }
#endif
        for (;;) {
            const auto deadline = std::chrono::steady_clock::now() + requestTimeout;
            std::array<std::byte, 4> hdr{};
            if (detail::readExact(handle, std::span<std::byte>(hdr), ct, deadline) !=
                detail::IoStatus::Ok) {
                closeHandle(handle);
                return;
            }
            std::uint32_t len =
                (static_cast<std::uint32_t>(std::to_underlying(hdr[0])) << 24) |
                (static_cast<std::uint32_t>(std::to_underlying(hdr[1])) << 16) |
                (static_cast<std::uint32_t>(std::to_underlying(hdr[2])) << 8) |
                static_cast<std::uint32_t>(std::to_underlying(hdr[3]));
            if (len > kanariv::ipc::maxFrameBytes) {
                closeHandle(handle);
                return;
            }
            std::vector<std::byte> payload(len);
            if (len > 0 &&
                detail::readExact(handle, std::span<std::byte>(payload), ct, deadline) !=
                    detail::IoStatus::Ok) {
                closeHandle(handle);
                return;
            }
            std::string reqStr;
            reqStr.reserve(payload.size());
            for (auto b : payload)
                reqStr.push_back(static_cast<char>(static_cast<unsigned char>(b)));

            auto reqExp = kanariv::ipc::deserializeRequest(reqStr);
            if (reqExp) {
                if (const auto* sw = std::get_if<kanariv::ipc::StatusWait>(&reqExp->cmd);
                    sw && sw->subscribe) {
                    const uint32_t subId = reqExp->id;
                    auto initRes = dispatch(kanariv::ipc::StatusReq{});
                    kanariv::ipc::IpcReply initRep;
                    initRep.id = subId;
                    if (!initRes)
                        initRep.result = std::unexpected{initRes.error()};
                    else
                        initRep.result = *initRes;
                    auto initFramed = kanariv::ipc::frameReply(initRep, false);
                    if (!initFramed || writeReply(*initFramed) != detail::IoStatus::Ok) {
                        closeHandle(handle);
                        return;
                    }
                    while (!ct.stop_requested() && running_.load(std::memory_order_acquire)) {
                        auto resExp = dispatch(kanariv::ipc::StatusWait{sw->timeout_ms, false});
                        if (ct.stop_requested() || !running_.load(std::memory_order_acquire)) {
                            closeHandle(handle);
                            return;
                        }
                        kanariv::ipc::IpcReply rep;
                        rep.id = subId;
                        if (!resExp)
                            rep.result = std::unexpected{resExp.error()};
                        else
                            rep.result = *resExp;
                        auto framed = kanariv::ipc::frameReply(rep, false);
                        if (!framed || writeReply(*framed) != detail::IoStatus::Ok) {
                            closeHandle(handle);
                            return;
                        }
                    }
                    closeHandle(handle);
                    return;
                }
            }

            kanariv::ipc::IpcReply reply;
            bool wantBinary = false;
            if (!reqExp) {
                reply.id = 0;
                reply.result = std::unexpected{reqExp.error()};
            } else {
                reply.id = reqExp->id;
                if (const auto* sr = std::get_if<kanariv::ipc::SpectrumReq>(&reqExp->cmd)) {
                    wantBinary = sr->binary;
                } else if (const auto* vr =
                               std::get_if<kanariv::ipc::VisualizerFrameReq>(&reqExp->cmd)) {
                    wantBinary = vr->binary;
                } else if (const auto* tg = std::get_if<kanariv::ipc::TagGet>(&reqExp->cmd)) {
                    wantBinary = tg->binary;
                }
                auto resExp = dispatch(reqExp->cmd);
                if (!resExp)
                    reply.result = std::unexpected{resExp.error()};
                else
                    reply.result = *resExp;
            }
            auto framed = kanariv::ipc::frameReply(reply, wantBinary);
            if (!framed || writeReply(*framed) != detail::IoStatus::Ok) {
                closeHandle(handle);
                return;
            }
        }
    } catch (const std::exception& e) {
        sendErrorFrame(writeReply, kanariv::utils::StatusCode::Internal,
                       std::string("server error: ") + e.what());
        closeHandle(handle);
    } catch (...) {
        closeHandle(handle);
    }
}

void IpcServer::Impl::enqueueClient(ClientHandle handle, const DispatchFn& dispatch,
                                    std::stop_token st) {
    bool refused = false;
    {
        std::lock_guard<std::mutex> lk(queueMtx_);
        if (activeClients_ + pendingQueue_.size() >= maxClients) {
            refused = true;
        } else {
            pendingQueue_.push_back(handle);
        }
    }
    if (!refused) {
        queueCv_.notify_one();
        return;
    }
#ifndef _WIN32
    if (detail::configureSocket(handle))
#endif
    {
        auto writeRefusal = [handle, st](std::span<const std::byte> bytes) {
            return detail::writeAll(handle, bytes, st,
                                    std::chrono::steady_clock::now() + replyTimeout);
        };
        sendErrorFrame(writeRefusal, kanariv::utils::StatusCode::Busy,
                       "server busy: too many concurrent connections");
    }
    closeHandle(handle);
    (void)dispatch;
}

void IpcServer::Impl::run(std::stop_token st, DispatchFn dispatch) {
#ifdef __EMSCRIPTEN__
    (void)st;
    (void)dispatch;
    return;
#else
    if (running_.exchange(true)) {
        return;
    }
    stopSource_ = std::stop_source{};
#ifdef _WIN32
    HANDLE stopEvt = detail::CreateEventW(nullptr, 1, 0, nullptr);
    stopEvent_.store(reinterpret_cast<std::intptr_t>(stopEvt));
#endif

    workers_.reserve(workerPoolSize);
    for (std::size_t i = 0; i < workerPoolSize; ++i) {
        workers_.emplace_back([this, st, dispatch](std::stop_token wt) {
            for (;;) {
                ClientHandle h{};
                {
                    std::unique_lock<std::mutex> lk(queueMtx_);
                    queueCv_.wait(lk, [this, &wt, &st] {
                        return !pendingQueue_.empty() || wt.stop_requested() ||
                               st.stop_requested() || !running_.load();
                    });
                    if (pendingQueue_.empty())
                        return;
                    h = pendingQueue_.front();
                    pendingQueue_.pop_front();
                    ++activeClients_;
                }
                serveClient(h, wt, dispatch);
                {
                    std::lock_guard<std::mutex> lk(queueMtx_);
                    if (activeClients_ > 0)
                        --activeClients_;
                }
            }
        });
    }

    acceptThread_ = std::jthread([this, st, dispatch](std::stop_token jt) {
#ifdef _WIN32
        HANDLE acceptEvt = detail::CreateEventW(nullptr, 1, 0, nullptr);
        HANDLE stopH = reinterpret_cast<HANDLE>(stopEvent_.load());
        while (!st.stop_requested() && !jt.stop_requested() &&
               !stopSource_.get_token().stop_requested() && running_.load()) {
            HANDLE listenH = reinterpret_cast<HANDLE>(pipeHandle_.load());
            if (!listenH || listenH == invalidHandleValue) {
                if (!socketPath_.empty()) {
                    std::wstring w = utf8ToWide(socketPath_);
                    PipeDacl dacl;
                    HANDLE h = ::CreateNamedPipeW(
                        w.c_str(), pipeAccessDuplex | detail::fileFlagOverlapped,
                        pipeTypeByte | pipeWait, pipeUnlimited, 16384, 16384, 0,
                        dacl.attributes());
                    if (h != invalidHandleValue) {
                        pipeHandle_.store(reinterpret_cast<std::intptr_t>(h));
                        continue;
                    }
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
                continue;
            }
            if (!acceptEvt) {
                std::this_thread::sleep_for(std::chrono::milliseconds(10));
                continue;
            }
            detail::ResetEvent(acceptEvt);
            detail::IoOverlapped ov{};
            ov.hEvent = acceptEvt;
            BOOL connected = ::ConnectNamedPipe(listenH, reinterpret_cast<LPVOID>(&ov));
            if (!connected) {
                DWORD err = ::GetLastError();
                if (err == detail::errorIoPending) {
                    HANDLE handles[2] = {acceptEvt, stopH ? stopH : acceptEvt};
                    DWORD nHandles = stopH ? 2u : 1u;
                    DWORD w = detail::WaitForMultipleObjects(nHandles, handles, 0,
                                                             detail::waitInfinite);
                    if (w != detail::waitObject0 || st.stop_requested() || jt.stop_requested() ||
                        !running_.load()) {
                        (void)detail::CancelIoEx(listenH, &ov);
                        DWORD ignored = 0;
                        (void)detail::GetOverlappedResult(listenH, &ov, &ignored, 1);
                        break;
                    }
                    DWORD ignored = 0;
                    if (!detail::GetOverlappedResult(listenH, &ov, &ignored, 0)) {
                        DWORD gerr = ::GetLastError();
                        if (gerr == detail::errorNoData || gerr == detail::errorBrokenPipe ||
                            gerr == detail::errorPipeNotConnected) {
                            if (!::DisconnectNamedPipe(listenH)) {
                                HANDLE stale = reinterpret_cast<HANDLE>(pipeHandle_.exchange(-1));
                                closeHandle(stale);
                            }
                        }
                        continue;
                    }
                } else if (err == 535 /*ERROR_PIPE_CONNECTED*/) {
                    // Client connected between CreateNamedPipeW and ConnectNamedPipe.
                } else {
                    if (st.stop_requested() || jt.stop_requested() ||
                        stopSource_.get_token().stop_requested())
                        break;
                    if (err == detail::errorNoData || err == detail::errorBrokenPipe ||
                        err == detail::errorPipeNotConnected) {
                        if (!::DisconnectNamedPipe(listenH)) {
                            HANDLE stale = reinterpret_cast<HANDLE>(pipeHandle_.exchange(-1));
                            closeHandle(stale);
                        }
                        continue;
                    }
                    std::this_thread::sleep_for(std::chrono::milliseconds(50));
                    continue;
                }
            }
            if (st.stop_requested() || jt.stop_requested() || !running_.load()) {
                HANDLE stray = reinterpret_cast<HANDLE>(pipeHandle_.exchange(-1));
                closeHandle(stray);
                break;
            }
            HANDLE clientHandle = reinterpret_cast<HANDLE>(pipeHandle_.exchange(-1));
            if (!clientHandle || clientHandle == invalidHandleValue)
                continue;
            {
                std::wstring w = utf8ToWide(socketPath_);
                PipeDacl nextDacl;
                HANDLE next = ::CreateNamedPipeW(
                    w.c_str(), pipeAccessDuplex | detail::fileFlagOverlapped,
                    pipeTypeByte | pipeWait, pipeUnlimited, 16384, 16384, 0,
                    nextDacl.attributes());
                if (next != invalidHandleValue) {
                    pipeHandle_.store(reinterpret_cast<std::intptr_t>(next));
                }
            }
            enqueueClient(clientHandle, dispatch, st);
        }
        if (acceptEvt)
            ::CloseHandle(acceptEvt);
#else
        while (!st.stop_requested() && !jt.stop_requested() &&
               !stopSource_.get_token().stop_requested() && running_.load()) {
            int listenSnapshot = static_cast<int>(pipeHandle_.load());
            if (listenSnapshot < 0) {
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
                continue;
            }
            pollfd pfd{};
            pfd.fd = listenSnapshot;
            pfd.events = POLLIN;
            int sel = ::poll(&pfd, 1, 100);
            if (sel < 0) {
                if (errno == EINTR)
                    continue;
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
                continue;
            }
            if (sel == 0 || !(pfd.revents & POLLIN))
                continue;
            int cfd = ::accept(listenSnapshot, nullptr, nullptr);
            if (cfd < 0) {
                if (errno == EINTR)
                    continue;
                continue;
            }
            enqueueClient(cfd, dispatch, st);
        }
#endif
    });

    stopCb_.emplace(st, StopCb{this});
#endif // __EMSCRIPTEN__
}

void IpcServer::Impl::retireClient() {}

void IpcServer::Impl::shutdown() {
    running_.exchange(false);
    stopCb_.reset();
    stopSource_.request_stop();
    cv_.notify_all();
#ifdef _WIN32
    HANDLE stopH = reinterpret_cast<HANDLE>(stopEvent_.load());
    if (stopH)
        detail::SetEvent(stopH);
#else
    int listenCur = static_cast<int>(pipeHandle_.exchange(-1));
    if (listenCur >= 0) {
        ::close(listenCur);
        if (!socketPath_.empty()) {
            std::string s = socketPath_;
            ::unlink(s.c_str());
        }
    }
#endif
    if (acceptThread_.joinable()) {
        acceptThread_.request_stop();
        acceptThread_.join();
    }
#ifdef _WIN32
    HANDLE leftover = reinterpret_cast<HANDLE>(pipeHandle_.exchange(-1));
    if (leftover && leftover != invalidHandleValue) {
        ::CloseHandle(leftover);
    }
    HANDLE evtToClose = reinterpret_cast<HANDLE>(stopEvent_.exchange(-1));
    if (evtToClose) {
        ::CloseHandle(evtToClose);
    }
#endif
    {
        std::lock_guard<std::mutex> lk(queueMtx_);
        while (!pendingQueue_.empty()) {
            closeHandle(pendingQueue_.front());
            pendingQueue_.pop_front();
        }
    }
    for (auto& w : workers_)
        w.request_stop();
    queueCv_.notify_all();
    workers_.clear();
    cv_.notify_all();
}

} // namespace kanariv::service
