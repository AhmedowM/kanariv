#include <cstddef>
#include <cstdint>
#include <storage/storage_access.hpp>
#include <storage/transaction.hpp>
#include <expected>
#include <filesystem>
#include <functional>
#include <kanariv/storage/storage.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/library/scan.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/media/scan.hpp>
#include <kanariv/types/db.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/utils/time.hpp>
#include <mutex>
#include <optional>
#include <string>
#include <string_view>
#include <system_error>
#include <utility>
#include <utils/path_utf8.hpp>

namespace kanariv::library {

namespace {

kanariv::media::ScanMode toMediaMode(kanariv::contracts::ScanMode mode) {
    return mode == kanariv::contracts::ScanMode::Full ? kanariv::media::ScanMode::Full
                                                      : kanariv::media::ScanMode::Sampled;
}

} // namespace

Scanner::Scanner(std::shared_ptr<kanariv::storage::Storage> db) : db_(std::move(db)) {}

kanariv::utils::Expected<void>
Scanner::scanLibrary(int64_t libraryId,
                     std::function<void(int64_t, int64_t, std::string_view)> progress,
                     kanariv::contracts::ScanMode mode) {
    if (libraryId == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg)};
    auto& db = *db_;
    const auto mediaMode = toMediaMode(mode);
    auto libs = db.library().listLibraries();
    if (!libs)
        return std::unexpected{libs.error()};
    std::string libPath;
    for (auto& l : *libs)
        if (l.id == libraryId)
            libPath = l.path;
    if (libPath.empty()) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "library not found")};
    }
    std::filesystem::path root = kanariv::utils::detail::pathFromUtf8(libPath);
    std::error_code ec;
    if (!std::filesystem::exists(root, ec))
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "path not found")};
    if (auto* lg = db.logger())
        lg->info("scan started root={} mode={}", libPath,
                 mode == kanariv::contracts::ScanMode::Sampled ? "sampled" : "full");
    int64_t scanned = 0;
    int64_t added = 0;
    int64_t updated = 0;
    int64_t failed = 0;
    constexpr size_t batchSize = 500;
    std::vector<kanariv::types::TrackRow> batch;
    batch.reserve(batchSize);

    auto flushBatch = [&]() -> kanariv::utils::Expected<void> {
        if (batch.empty())
            return {};
        std::unique_lock<std::mutex> batchLock(kanariv::storage::StorageAccess::mutex(db));
        sqlite3* h = kanariv::storage::StorageAccess::handleLocked(db);
        if (!h) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::Internal, "no db")};
        }
        auto tx = kanariv::storage::DbTransaction::begin(h);
        if (!tx) {
            return std::unexpected{tx.error()};
        }
        for (auto& trk : batch) {
            auto existingPath = kanariv::storage::StorageAccess::findByPathLocked(db, trk.path);
            if (existingPath && existingPath->size == trk.size &&
                existingPath->mtime == trk.mtime) {
                continue;
            }
            auto byFp = kanariv::storage::StorageAccess::findByFingerprintLocked(db, trk.fingerprint);
            if (byFp) {
                kanariv::types::TrackRow upd = *byFp;
                upd.path = trk.path;
                upd.size = trk.size;
                upd.mtime = trk.mtime;
                upd.library_id = libraryId;
                upd.source.kind = kanariv::types::SourceKind::Path;
                upd.source.key = trk.path;
                upd.source.display_name = trk.path;
                upd.source.available = true;
                upd.title = std::move(trk.title);
                upd.artist = std::move(trk.artist);
                upd.album = std::move(trk.album);
                upd.album_artist = std::move(trk.album_artist);
                upd.genre = std::move(trk.genre);
                upd.year = trk.year;
                upd.track_num = trk.track_num;
                upd.disc_num = trk.disc_num;
                upd.duration = trk.duration;
                upd.sample_rate = trk.sample_rate;
                upd.channels = trk.channels;
                upd.bitrate = trk.bitrate;
                if (kanariv::storage::StorageAccess::updateTrackLocked(db, upd))
                    updated++;
                else
                    failed++;
                if (existingPath && existingPath->id != byFp->id) {
                    (void)kanariv::storage::StorageAccess::deleteTrackLocked(db, existingPath->id);
                }
            } else if (existingPath) {
                kanariv::types::TrackRow upd = *existingPath;
                const int64_t keepPlay = upd.play_count;
                const int keepRating = upd.rating;
                const int64_t keepAdded = upd.date_added;
                upd.fingerprint = trk.fingerprint;
                upd.size = trk.size;
                upd.mtime = trk.mtime;
                upd.library_id = libraryId;
                upd.title = std::move(trk.title);
                upd.artist = std::move(trk.artist);
                upd.album = std::move(trk.album);
                upd.album_artist = std::move(trk.album_artist);
                upd.genre = std::move(trk.genre);
                upd.year = trk.year;
                upd.track_num = trk.track_num;
                upd.disc_num = trk.disc_num;
                upd.duration = trk.duration;
                upd.sample_rate = trk.sample_rate;
                upd.channels = trk.channels;
                upd.bitrate = trk.bitrate;
                upd.dirty = false;
                upd.play_count = keepPlay;
                upd.rating = keepRating;
                upd.date_added = keepAdded;
                if (kanariv::storage::StorageAccess::updateTrackLocked(db, upd))
                    updated++;
                else {
                    failed++;
                    if (auto* lg = db.logger())
                        lg->warn("scan update failed file={}", trk.path);
                }
            } else {
                trk.library_id = libraryId;
                trk.date_added = kanariv::utils::unixMillis();
                if (kanariv::storage::StorageAccess::insertTrackLocked(db, trk))
                    added++;
                else {
                    failed++;
                    if (auto* lg = db.logger())
                        lg->warn("scan insert failed file={}", trk.path);
                }
            }
        }
        batch.clear();
        return tx->commit();
    };

    // Per-file discovery problems are logged as they happen (M8): a skipped file
    // is counted as failed so the final summary does not claim a clean scan.
    auto onIssue = [&db, &failed](const kanariv::media::ScanIssue& issue) {
        auto* lg = db.logger();
        if (issue.kind == kanariv::media::ScanIssueKind::WalkError) {
            if (lg)
                lg->error("scan walk error: {} ({})", issue.path, issue.message);
            return;
        }
        failed++;
        if (lg)
            lg->warn("scan skipped file={} reason={}", issue.path, issue.message);
    };

    for (auto trk : kanariv::media::scanTracks(root, mediaMode, onIssue)) {
        // Backstop (M8): an all-zero fingerprint is the "unfingerprinted" sentinel
        // and collides with itself in the UNIQUE index, which would make every
        // later file look like a duplicate of the first. Never persist one.
        if (kanariv::media::internal::isZeroFingerprint(trk.fingerprint)) {
            failed++;
            scanned++;
            if (auto* lg = db.logger())
                lg->error("scan: refusing to store all-zero fingerprint file={}", trk.path);
            if (progress)
                progress(scanned, 0, trk.path);
            continue;
        }
        scanned++;
        if (progress)
            progress(scanned, 0, trk.path);
        batch.push_back(std::move(trk));
        if (batch.size() >= batchSize) {
            auto c = flushBatch();
            if (!c)
                return std::unexpected{c.error()};
        }
    }
    if (!batch.empty()) {
        auto c = flushBatch();
        if (!c)
            return std::unexpected{c.error()};
    }
    if (auto* lg = db.logger())
        lg->info("scan finished root={} scanned={} added={} updated={} failed={}", libPath, scanned,
                 added, updated, failed);

    // Album gain is not derived here: it is a property of the loudness analysis
    // pass (library::analyzeLibrary), which measures whole album groups. A scan
    // only discovers and upserts rows.

    auto libs2 = db.library().listLibraries();
    if (libs2) {
        for (auto& l : *libs2)
            if (l.id == libraryId) {
                l.last_scanned = kanariv::utils::unixMillis();
                {
                    std::unique_lock<std::mutex> lk(kanariv::storage::StorageAccess::mutex(db));
                    // Single UPDATE, no explicit transaction: a failed write is
                    // reported without re-entering the (non-recursive) mutex.
                    if (auto stored = kanariv::storage::StorageAccess::libraryUpdateLocked(db, l);
                        !stored) {
                        if (auto* lg = db.logger())
                            lg->warn("scan: recording last_scanned failed: {}",
                                     stored.error().message);
                    }
                }
                break;
            }
    }
    return {};
}

} // namespace kanariv::library
