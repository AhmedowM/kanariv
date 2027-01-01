#include <algorithm>
#include <array>
#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <expected>
#include <filesystem>
#include <kanariv/fwd.hpp>
#include <kanariv/media/audio_ext.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/media/scan.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/generator.hpp>
#include <kanariv/utils/math.hpp>
#include <media/scan_walker.hpp>
#include <mutex>
#include <optional>
#include <stop_token>
#include <string>
#include <system_error>
#include <thread>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

namespace kanariv::media::internal {

namespace {

using kanariv::utils::Error;
using kanariv::utils::makeError;
using kanariv::utils::StatusCode;

FingerprintProvider defaultFingerprintProvider(ScanMode mode) {
    if (mode == ScanMode::Full)
        return [](const std::filesystem::path& path, ScanMode) {
            return computeFullFingerprint(path);
        };
    return [](const std::filesystem::path& path, ScanMode) { return computeFingerprint(path); };
}

/// Copies the tags FFmpeg can supply into `t`; a metadata failure is not fatal
/// (the file is still usable without tags), so it leaves them empty.
void applyMetadata(kanariv::types::TrackRow& t) {
    auto meta = kanariv::media::extractMetadata(t.path);
    if (!meta)
        return;
    t.title = std::move(meta->title);
    t.artist = std::move(meta->artist);
    t.album = std::move(meta->album);
    t.album_artist = std::move(meta->album_artist);
    t.genre = std::move(meta->genre);
    t.year = meta->year;
    t.track_num = meta->track_num;
    t.disc_num = meta->disc_num;
    t.duration = meta->duration;
    t.sample_rate = static_cast<uint32_t>(meta->sample_rate);
    t.channels = static_cast<uint32_t>(meta->channels);
    t.bitrate = meta->bitrate;
}

/// Builds a TrackRow for one audio file. Never returns a TrackRow without a usable
/// fingerprint: a hashing failure (or the all-zero sentinel) is an error.
kanariv::utils::Expected<kanariv::types::TrackRow>
buildTrack(const std::filesystem::path& path, ScanMode mode,
           const FingerprintProvider& fingerprint) {
    kanariv::types::TrackRow t;
    // UTF-8, not generic_string(): the latter throws on Windows for characters
    // outside the ANSI code page, which aborted the whole scan at the first
    // such file (and surfaced as a broken pipe).
    t.path = kanariv::utils::detail::pathToUtf8(path);
    std::error_code ec;
    const auto size = std::filesystem::file_size(path, ec);
    if (!ec)
        t.size = static_cast<int64_t>(size);
    const auto mtime = std::filesystem::last_write_time(path, ec);
    if (!ec)
        t.mtime = kanariv::utils::fileTimeToUnixSeconds(mtime);

    auto fp = fingerprint(path, mode);
    if (!fp) {
        return std::unexpected{
            makeError(StatusCode::Io, "fingerprint failed: " + fp.error().message)};
    }
    if (isZeroFingerprint(*fp))
        return std::unexpected{makeError(StatusCode::Io, "fingerprint is the all-zero sentinel")};
    t.fingerprint = *fp;

    applyMetadata(t);
    return t;
}

} // namespace

struct ScanWalker::Impl {
    struct WorkResult {
        std::optional<kanariv::types::TrackRow> track;
        std::optional<ScanIssue> issue;
        std::optional<kanariv::utils::Error> walkErr;
    };

    std::filesystem::path root;
    ScanMode mode{ScanMode::Sampled};
    ScanIssueSink onIssue;
    FingerprintProvider fingerprint;
    bool opened{false};
    std::optional<kanariv::utils::Error> walkError;

    std::mutex mtx;
    std::condition_variable spaceCv;
    std::condition_variable workCv;
    std::condition_variable resultCv;
    std::deque<std::filesystem::path> pathQueue;
    std::deque<WorkResult> resultQueue;
    bool walkDone{false};
    std::size_t activeWorkers{0};
    bool stopRequested{false};
    std::jthread walkerThread;
    std::vector<std::jthread> workers;

    ~Impl() {
        stopPipeline();
    }

    void stopPipeline() {
        {
            std::lock_guard<std::mutex> lk(mtx);
            stopRequested = true;
        }
        spaceCv.notify_all();
        workCv.notify_all();
        resultCv.notify_all();
        if (walkerThread.joinable())
            walkerThread.join();
        for (auto& w : workers) {
            if (w.joinable())
                w.join();
        }
        workers.clear();
    }

    void report(ScanIssueKind kind, std::string path, std::string message) {
        if (onIssue)
            onIssue(ScanIssue{kind, std::move(path), std::move(message)});
    }
};

ScanWalker::ScanWalker(std::filesystem::path root, ScanMode mode, ScanIssueSink onIssue,
                       FingerprintProvider fingerprint)
    : impl_(std::make_unique<Impl>()) {
    impl_->root = std::move(root);
    impl_->mode = mode;
    impl_->onIssue = std::move(onIssue);
    impl_->fingerprint = fingerprint ? std::move(fingerprint) : defaultFingerprintProvider(mode);
}

ScanWalker::~ScanWalker() = default;

kanariv::utils::Expected<void> ScanWalker::open() {
    if (!impl_)
        return std::unexpected{makeError(StatusCode::Internal, "moved-from walker")};
    std::error_code ec;
    if (!std::filesystem::exists(impl_->root, ec)) {
        impl_->report(ScanIssueKind::WalkError, kanariv::utils::detail::pathToUtf8(impl_->root),
                      "scan root does not exist");
        return std::unexpected{
            makeError(StatusCode::NotFound, "scan root does not exist: " +
                                                kanariv::utils::detail::pathToUtf8(impl_->root))};
    }
    std::error_code itEc;
    auto it = std::filesystem::recursive_directory_iterator(
        impl_->root, std::filesystem::directory_options::skip_permission_denied, itEc);
    if (itEc) {
        const std::string whereUtf8 = kanariv::utils::detail::pathToUtf8(impl_->root);
        const std::string cause = itEc.message();
        auto error = makeError(
            StatusCode::Io, "cannot open scan root '" + whereUtf8 + "': " + cause);
        impl_->report(ScanIssueKind::WalkError, whereUtf8, error.message);
        impl_->walkError = error;
        return std::unexpected{std::move(error)};
    }
    impl_->opened = true;

#ifdef __EMSCRIPTEN__
    const std::size_t numWorkers = 1;
#else
    const unsigned hc = std::thread::hardware_concurrency();
    const std::size_t numWorkers = static_cast<std::size_t>(std::clamp(hc == 0 ? 4u : hc, 2u, 8u));
#endif
    impl_->activeWorkers = numWorkers;

    impl_->walkerThread = std::jthread([this, it = std::move(it)](std::stop_token) mutable {
        const std::filesystem::recursive_directory_iterator end{};
        constexpr std::size_t maxQueuedPaths = 128;
        while (it != end) {
            {
                std::lock_guard<std::mutex> lk(impl_->mtx);
                if (impl_->stopRequested)
                    break;
            }
            const auto path = it->path();
            std::error_code entryEc;
            const bool regular = it->is_regular_file(entryEc);
            if (entryEc) {
                Impl::WorkResult wr;
                wr.issue = ScanIssue{ScanIssueKind::FileSkipped,
                                     kanariv::utils::detail::pathToUtf8(path), entryEc.message()};
                std::lock_guard<std::mutex> lk(impl_->mtx);
                impl_->resultQueue.push_back(std::move(wr));
                impl_->resultCv.notify_one();
            } else if (regular && kanariv::media::hasAudioExt(path)) {
                std::unique_lock<std::mutex> lk(impl_->mtx);
                impl_->spaceCv.wait(lk, [this] {
                    return impl_->stopRequested || impl_->pathQueue.size() < maxQueuedPaths;
                });
                if (impl_->stopRequested)
                    break;
                impl_->pathQueue.push_back(path);
                impl_->workCv.notify_one();
            }
            std::error_code stepEc;
            it.increment(stepEc);
            if (stepEc) {
                const std::string whereUtf8 = kanariv::utils::detail::pathToUtf8(path);
                auto err = makeError(
                    StatusCode::Io, "directory walk failed at '" + whereUtf8 + "': " + stepEc.message());
                Impl::WorkResult wr;
                wr.issue = ScanIssue{ScanIssueKind::WalkError, whereUtf8, err.message};
                wr.walkErr = std::move(err);
                std::lock_guard<std::mutex> lk(impl_->mtx);
                impl_->resultQueue.push_back(std::move(wr));
                impl_->resultCv.notify_one();
                break;
            }
        }
        {
            std::lock_guard<std::mutex> lk(impl_->mtx);
            impl_->walkDone = true;
        }
        impl_->workCv.notify_all();
    });

    impl_->workers.reserve(numWorkers);
    for (std::size_t wi = 0; wi < numWorkers; ++wi) {
        impl_->workers.emplace_back([this](std::stop_token) {
            for (;;) {
                std::filesystem::path path;
                {
                    std::unique_lock<std::mutex> lk(impl_->mtx);
                    impl_->workCv.wait(lk, [this] {
                        return impl_->stopRequested || !impl_->pathQueue.empty() || impl_->walkDone;
                    });
                    if (impl_->stopRequested || (impl_->pathQueue.empty() && impl_->walkDone)) {
                        if (impl_->activeWorkers > 0)
                            --impl_->activeWorkers;
                        impl_->resultCv.notify_all();
                        return;
                    }
                    path = std::move(impl_->pathQueue.front());
                    impl_->pathQueue.pop_front();
                    impl_->spaceCv.notify_one();
                }
                Impl::WorkResult res;
                if (auto track = buildTrack(path, impl_->mode, impl_->fingerprint)) {
                    res.track = std::move(*track);
                } else {
                    res.issue = ScanIssue{ScanIssueKind::FileSkipped,
                                          kanariv::utils::detail::pathToUtf8(path),
                                          track.error().message};
                }
                {
                    std::lock_guard<std::mutex> lk(impl_->mtx);
                    impl_->resultQueue.push_back(std::move(res));
                }
                impl_->resultCv.notify_one();
            }
        });
    }
    return {};
}

std::optional<kanariv::types::TrackRow> ScanWalker::next() {
    if (!impl_ || !impl_->opened)
        return std::nullopt;
    for (;;) {
        Impl::WorkResult res;
        {
            std::unique_lock<std::mutex> lk(impl_->mtx);
            impl_->resultCv.wait(lk, [this] {
                return !impl_->resultQueue.empty() || impl_->activeWorkers == 0;
            });
            if (impl_->resultQueue.empty())
                return std::nullopt;
            res = std::move(impl_->resultQueue.front());
            impl_->resultQueue.pop_front();
        }
        if (res.walkErr) {
            impl_->walkError = std::move(res.walkErr);
            if (res.issue)
                impl_->report(res.issue->kind, std::move(res.issue->path),
                              std::move(res.issue->message));
            impl_->stopPipeline();
            return std::nullopt;
        }
        if (res.issue) {
            impl_->report(res.issue->kind, std::move(res.issue->path),
                          std::move(res.issue->message));
        }
        if (res.track)
            return std::move(res.track);
    }
}

const std::optional<kanariv::utils::Error>& ScanWalker::walkError() const noexcept {
    static const std::optional<kanariv::utils::Error> none{};
    return impl_ ? impl_->walkError : none;
}

kanariv::utils::Generator<kanariv::types::TrackRow>
scanTracks(const std::filesystem::path& root, const ScanOptions& opts, ScanIssueSink onIssue) {
    auto normalize = [](std::string s) {
        for (char& c : s) {
            if (c == '\\')
                c = '/';
        }
        return s;
    };
    std::vector<std::string> prefixes;
    prefixes.reserve(opts.excludedFolders.size());
    for (const auto& f : opts.excludedFolders) {
        if (!f.empty())
            prefixes.push_back(normalize(f));
    }

    for (auto t : scanTracks(root, opts.mode, std::move(onIssue))) {
        const std::string normPath = normalize(t.path);
        bool excluded = false;
        for (const auto& p : prefixes) {
            if (normPath.rfind(p, 0) == 0) {
                excluded = true;
                break;
            }
        }
        if (excluded)
            continue;
        if (opts.minDurationSec > 0 && t.duration > 0.0 &&
            t.duration < static_cast<double>(opts.minDurationSec)) {
            continue;
        }
        co_yield std::move(t);
    }
}

} // namespace kanariv::media::internal

namespace kanariv::media {

namespace {

kanariv::utils::Generator<kanariv::types::TrackRow>
scanTracksCoro(std::filesystem::path root, ScanMode mode, ScanIssueSink onIssue) {
    internal::ScanWalker walker(root, mode, std::move(onIssue));
    if (auto opened = walker.open(); !opened)
        co_return;
    while (auto track = walker.next())
        co_yield std::move(*track);
}

} // namespace

kanariv::utils::Generator<kanariv::types::TrackRow> scanTracks(const std::filesystem::path& root,
                                                               ScanMode mode) {
    return scanTracks(root, mode, ScanIssueSink{});
}

kanariv::utils::Generator<kanariv::types::TrackRow>
scanTracks(const std::filesystem::path& root, ScanMode mode, ScanIssueSink onIssue) {
    // Forward root by value into the coroutine so temporaries never dangle
    // across initial_suspend, while keeping the public signature ABI-identical.
    return scanTracksCoro(root, mode, std::move(onIssue));
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
scanTracksToVector(const std::filesystem::path& root, ScanMode mode) {
    return scanTracksToVector(root, mode, ScanIssueSink{});
}

kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
scanTracksToVector(const std::filesystem::path& root, ScanMode mode, ScanIssueSink onIssue) {
    internal::ScanWalker walker(root, mode, std::move(onIssue));
    if (auto opened = walker.open(); !opened)
        return std::unexpected{opened.error()};
    std::vector<kanariv::types::TrackRow> out;
    while (auto track = walker.next())
        out.push_back(std::move(*track));
    // Discard the partial vector: a truncated walk must not look like a
    // complete (smaller) library.
    if (const auto& walkError = walker.walkError())
        return std::unexpected{*walkError};
    return out;
}

kanariv::utils::Generator<kanariv::types::TrackRow>
scanTracks(const std::filesystem::path& root, const ScanOptions& opts, ScanIssueSink onIssue) {
    auto normalize = [](std::string s) {
        for (char& c : s) {
            if (c == '\\')
                c = '/';
        }
        return s;
    };
    std::vector<std::string> prefixes;
    prefixes.reserve(opts.excludedFolders.size());
    for (const auto& f : opts.excludedFolders) {
        if (!f.empty())
            prefixes.push_back(normalize(f));
    }

    for (auto t : scanTracks(root, opts.mode, std::move(onIssue))) {
        const std::string normPath = normalize(t.path);
        bool excluded = false;
        for (const auto& p : prefixes) {
            if (normPath.rfind(p, 0) == 0) {
                excluded = true;
                break;
            }
        }
        if (excluded)
            continue;
        if (opts.minDurationSec > 0 && t.duration > 0.0 &&
            t.duration < static_cast<double>(opts.minDurationSec)) {
            continue;
        }
        co_yield std::move(t);
    }
}

} // namespace kanariv::media
