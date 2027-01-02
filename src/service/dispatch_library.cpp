/**
 * @file dispatch_library.cpp
 * @brief Library, scan, search, rating and maintenance commands.
 * @ingroup kanariv_service
 * @details Tag editing lives in `dispatch_tag.cpp`, playlists in
 * `dispatch_playlist.cpp`, and history/bookmarks/lyrics in
 * `dispatch_lyrics_bookmark.cpp`.
 */

#include <chrono>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <expected>
#include <filesystem>
#include <format>
#include <kanariv/fwd.hpp>
#include <kanariv/library/analyze.hpp>
#include <kanariv/library/scan.hpp>
#include <kanariv/media/audio_ext.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/media/filename_pattern.hpp>
#include <kanariv/media/scan.hpp>
#include <kanariv/media/transcoder.hpp>
#include <kanariv/player/player.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/math.hpp>
#include <kanariv/utils/parse.hpp>
#include <kanariv/utils/status_format.hpp>
#include <kanariv/utils/time.hpp>
#include <span>
#include <string>
#include <system_error>
#include <thread>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

#include "service_impl.hpp"

namespace kanariv::service {

using namespace kanariv::ipc;

namespace detail {
double durationFromDecoder(const std::filesystem::path& path) noexcept;
} // namespace detail

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryScan& cmd) {
    std::filesystem::path root;
    if (cmd.path)
        // Command paths travel as UTF-8 (see src/utils/path_utf8.hpp).
        root = kanariv::utils::detail::pathFromUtf8(*cmd.path);
    else {
        auto pp = config_.base.dbPath.parent_path();
        if (pp.empty())
            pp = std::filesystem::current_path();
        root = pp / "music";
    }
    const auto mode =
        (cmd.full_hash ? kanariv::media::ScanMode::Full : kanariv::media::ScanMode::Sampled);
    auto dbShared = std::static_pointer_cast<kanariv::storage::Storage>(storage_.database);
    if (dbShared) {
        if (auto libs = dbShared->library().listLibraries(); libs) {
            for (auto& l : *libs) {
                if (kanariv::utils::detail::pathFromUtf8(l.path) == root) {
                    std::size_t before = 0;
                    if (auto st = dbShared->library().libraryStats())
                        before = st->tracks;
                    kanariv::library::Scanner scanner(dbShared);
                    auto sr = scanner.scanLibrary(l.id, {}, mode);
                    if (!sr) {
                        if (logger_)
                            logger_->error("scan failed root={} err={}", l.path,
                                           sr.error().message);
                        return std::unexpected{sr.error()};
                    }
                    std::size_t after = before;
                    if (auto st = dbShared->library().libraryStats())
                        after = st->tracks;
                    return Result{kanariv::ipc::ScanReport{after >= before ? after - before : 0}};
                }
            }
        }
    }
    // Fallback: simple insert (the scanner path above is per-500 transactional).
    // Files already recorded with matching size+mtime are skipped, so rescans
    // (including cross-mode ones) do not duplicate untouched files. This is the
    // path every first scan takes (no library row matches yet), so it reports
    // its own summary like the scanner does.
    const std::string rootStr = kanariv::utils::detail::pathToUtf8(root);
    if (logger_)
        logger_->info("scan started root={} mode={} (direct)", rootStr,
                      cmd.full_hash ? "full" : "sampled");
    std::size_t n = 0;
    std::size_t seen = 0;
    std::string lastFile;
    try {
        kanariv::media::ScanOptions scanOpts;
        scanOpts.mode = mode;
        scanOpts.excludedFolders = config_.base.excludedFolders;
        scanOpts.minDurationSec = config_.base.minTrackDurationSec;
        if (auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get())) {
            if (auto prefs = db->listFolderPrefs()) {
                for (const auto& p : *prefs) {
                    if (p.excluded && !p.path.empty())
                        scanOpts.excludedFolders.push_back(p.path);
                }
            }
        }
        for (auto t : kanariv::media::scanTracks(root, scanOpts, {})) {
            ++seen;
            lastFile = t.path;
            if (auto ex = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                              ->tracks()
                              .findByPath(t.path);
                ex && ex->size == t.size && ex->mtime == t.mtime)
                continue;
            if (t.date_added == 0)
                t.date_added = kanariv::utils::unixMillis();
            auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                         ->tracks()
                         .insertTrack(t);
            if (r) {
                ++n;
            } else if (logger_) {
                // Report the file, not just a count: a single unreadable or
                // duplicate row should be traceable from the daemon log.
                logger_->warn("scan insert failed file={} err={}: {}", t.path,
                              kanariv::utils::toString(r.error().code), r.error().message);
            }
        }
    } catch (const std::exception& e) {
        // Without this the exception escaped into the IPC thread, which
        // closed the pipe and left the client with only
        // `ReadFile hdr failed: 109` (ERROR_BROKEN_PIPE).
        if (logger_)
            logger_->error("scan aborted after file={} err={}", lastFile, e.what());
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::Io,
            std::format("scan aborted at '{}': {}", lastFile.empty() ? rootStr : lastFile,
                        e.what()))};
    }
    if (logger_)
        logger_->info("scan finished root={} scanned={} added={}", rootStr, seen, n);
    return Result{kanariv::ipc::ScanReport{n}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryAnalyze& cmd) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                      "database unavailable: command requires a database")};
    }
    auto report = kanariv::library::analyzeLibrary(*db, cmd.library_id.value_or(0),
                                                   kanariv::library::AnalyzeOptions{cmd.reanalyze});
    if (!report)
        return std::unexpected{report.error()};
    return Result{kanariv::ipc::AnalyzeReport{report->tracks, report->analyzed, report->failed,
                                              report->skipped}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibrarySearch& cmd) {
    auto tracks = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                      ->library()
                      .searchTracks(cmd.query, cmd.limit);
    if (!tracks)
        return std::unexpected{tracks.error()};
    // fallback to like handled inside search; if empty still return
    std::span<const kanariv::types::TrackRow> span{*tracks};
    std::vector<kanariv::types::TrackRow> out(span.begin(), span.end());
    return Result{kanariv::ipc::SearchResults{cmd.query, std::move(out)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryStats& cmd) {
    auto st = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                  ->library()
                  .libraryStats(cmd.top_tracks, cmd.top_albums, cmd.top_genres, cmd.top_artists,
                                cmd.since_ms);
    if (!st)
        return std::unexpected{st.error()};
    return Result{std::move(*st)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryList& cmd) {
    kanariv::types::TrackQuery q{};
    // Non-positive wire values mean "unset" (no limit / no offset).
    if (cmd.limit > 0)
        q.limit = static_cast<std::size_t>(cmd.limit);
    if (cmd.offset > 0)
        q.offset = static_cast<std::size_t>(cmd.offset);
    q.sort = cmd.sort;
    q.order = cmd.order;
    if (cmd.query.has_value())
        q.search = *cmd.query;
    if (cmd.artist.has_value())
        q.artist = *cmd.artist;
    if (cmd.album.has_value())
        q.album = *cmd.album;
    if (cmd.genre.has_value())
        q.genre = *cmd.genre;
    if (cmd.rating.has_value())
        q.rating = *cmd.rating;
    auto tracks =
        static_cast<kanariv::storage::Storage*>(storage_.database.get())->library().listTracks(q);
    if (!tracks)
        return std::unexpected{tracks.error()};
    return Result{Tracks{std::move(*tracks)}};
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Info&) {
    // Get current track from engine status
    int64_t track_id = engine_->currentTrack().id();
    if (track_id == 0) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "no track currently playing")};
    }
    auto tr = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                  ->tracks()
                  .getTrack(track_id);
    if (!tr)
        return std::unexpected{tr.error()};
    kanariv::ipc::TrackInfo ti{};
    ti.track = std::move(*tr);
    ti.play_count = ti.track.play_count;
    ti.last_played = ti.track.last_played;
    return Result{std::move(ti)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryAdd& cmd) {
    if (cmd.path.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "library add: missing path")};
    std::filesystem::path p = kanariv::utils::detail::pathFromUtf8(cmd.path);
    std::error_code ec;
    bool exists = std::filesystem::exists(p, ec);
    if (ec || !exists)
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::NotFound, std::format("path not found: {}", cmd.path))};
    auto addSingleFile = [&](const std::filesystem::path& fp) -> kanariv::utils::Expected<void> {
        if (!kanariv::media::hasAudioExt(fp))
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::Unsupported,
                std::format("unsupported file type: {}", kanariv::utils::detail::pathToUtf8(fp)))};
        auto fpRes = kanariv::media::internal::computeFingerprint(fp);
        if (!fpRes)
            return std::unexpected{fpRes.error()};
        kanariv::types::TrackRow t;
        t.path = kanariv::utils::detail::pathToUtf8(fp);
        t.fingerprint = *fpRes;
        t.duration = detail::durationFromDecoder(fp);
        std::error_code ec2;
        auto sz = std::filesystem::file_size(fp, ec2);
        if (!ec2)
            t.size = static_cast<int64_t>(sz);
        auto ftime = std::filesystem::last_write_time(fp, ec2);
        if (!ec2)
            t.mtime = kanariv::utils::fileTimeToUnixSeconds(ftime);
        t.date_added = kanariv::utils::unixMillis();
        // Extract metadata (title, artist, album, etc.)
        if (auto meta = kanariv::media::extractMetadata(t.path); meta) {
            t.title = std::move(meta->title);
            t.artist = std::move(meta->artist);
            t.album = std::move(meta->album);
            t.album_artist = std::move(meta->album_artist);
            t.genre = std::move(meta->genre);
            t.year = meta->year;
            t.track_num = meta->track_num;
            t.disc_num = meta->disc_num;
            if (meta->duration > 0)
                t.duration = meta->duration;
            t.sample_rate = static_cast<uint32_t>(meta->sample_rate);
            t.channels = static_cast<uint32_t>(meta->channels);
            t.bitrate = meta->bitrate;
        }
        auto ins = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                       ->tracks()
                       .insertTrack(t);
        if (!ins) {
            if (ins.error().code == kanariv::utils::StatusCode::AlreadyExists) {
                auto existing = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                                    ->tracks()
                                    .findByFingerprint(t.fingerprint);
                if (existing)
                    return {};
                auto byPath = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                                  ->tracks()
                                  .findByPath(t.path);
                if (byPath)
                    return {};
            }
            return std::unexpected{ins.error()};
        }
        return {};
    };
    if (std::filesystem::is_regular_file(p, ec)) {
        auto r = addSingleFile(p);
        if (!r)
            return std::unexpected{r.error()};
        return Result{Empty{}};
    } else if (std::filesystem::is_directory(p, ec)) {
        std::size_t added = 0;
        std::error_code iterEc;
        if (cmd.recursive) {
            for (auto it = std::filesystem::recursive_directory_iterator(
                     p, std::filesystem::directory_options::skip_permission_denied, iterEc);
                 it != std::filesystem::recursive_directory_iterator(); ++it) {
                if (iterEc)
                    break;
                std::error_code e3;
                if (it->is_regular_file(e3) && !e3 && kanariv::media::hasAudioExt(it->path())) {
                    auto r = addSingleFile(it->path());
                    if (r)
                        ++added;
                }
            }
        } else {
            for (auto it = std::filesystem::directory_iterator(p, iterEc);
                 it != std::filesystem::directory_iterator(); ++it) {
                if (iterEc)
                    break;
                std::error_code e3;
                if (it->is_regular_file(e3) && !e3 && kanariv::media::hasAudioExt(it->path())) {
                    auto r = addSingleFile(it->path());
                    if (r)
                        ++added;
                }
            }
        }
        if (added == 0) {
            // check if any audio files existed but failed?
            // Return Empty still if dir was empty -- not an error.
        }
        return Result{Empty{}};
    } else {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                      std::format("not a file or directory: {}", cmd.path))};
    }
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryRemove& cmd) {
    if (cmd.query.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "library remove: missing id")};
    std::string q = cmd.query;
    // trim
    q.erase(0, q.find_first_not_of(" \t\r\n"));
    q.erase(q.find_last_not_of(" \t\r\n") + 1);
    // A digits-only query is a library id; anything else falls through to a
    // path lookup, as before.
    if (const auto id = kanariv::utils::parseId(q); id && *id != 0) {
        auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                     ->tracks()
                     .deleteTrack(*id);
        if (r)
            return Result{Empty{}};
        if (r.error().code != kanariv::utils::StatusCode::NotFound)
            return std::unexpected{r.error()};
        // fallthrough to path lookup
    }
    // try by path (separator-insensitive: stored rows mix native and
    // generic forms depending on which command added them)
    auto byPath = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                      ->tracks()
                      .findByPath(cmd.query);
    if (!byPath) {
        std::string alt = cmd.query;
        bool changed = false;
        for (char& c : alt) {
#ifdef _WIN32
            if (c == '/') {
                c = '\\';
                changed = true;
            }
#else
            if (c == '\\') {
                c = '/';
                changed = true;
            }
#endif
        }
        if (changed)
            byPath = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                         ->tracks()
                         .findByPath(alt);
    }
    if (byPath) {
        auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                     ->tracks()
                     .deleteTrack(byPath->id);
        if (!r)
            return std::unexpected{r.error()};
        return Result{Empty{}};
    }
    // also try trimmed path
    if (q != cmd.query) {
        auto byPath2 = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                           ->tracks()
                           .findByPath(q);
        if (byPath2) {
            auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                         ->tracks()
                         .deleteTrack(byPath2->id);
            if (!r)
                return std::unexpected{r.error()};
            return Result{Empty{}};
        }
    }
    return std::unexpected{kanariv::utils::makeError(
        kanariv::utils::StatusCode::NotFound, std::format("track not found: {}", cmd.query))};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::Preview& cmd) {
    if (cmd.stop) {
        stopPreview(/*resumeDuckedQueue=*/true);
        return Result{Empty{}};
    }
    if (cmd.seek_sec.has_value()) {
        if (!std::isfinite(*cmd.seek_sec) || *cmd.seek_sec < 0.0) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg, "preview: invalid seek_sec")};
        }
        std::lock_guard<std::mutex> lk(previewMtx_);
        if (!previewPlayer_) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::State, "preview: no active preview")};
        }
        double target = *cmd.seek_sec;
        if (previewDuration_ > 0.0 && target > previewDuration_)
            target = previewDuration_;
        if (auto sr = previewPlayer_->seek(target); !sr)
            return std::unexpected{sr.error()};
        return Result{Empty{}};
    }
    if (cmd.file.empty()) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "preview: missing file path")};
    }
    const auto filePath = kanariv::utils::detail::pathFromUtf8(cmd.file);
    std::error_code ec;
    if (!std::filesystem::exists(filePath, ec)) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                      std::format("preview: file not found {}", cmd.file))};
    }

    // Stop any previous preview player while preserving whether we already paused the queue.
    std::unique_ptr<kanariv::player::Player> oldPreview;
    bool alreadyPausedQueue = false;
    {
        std::lock_guard<std::mutex> lk(previewMtx_);
        oldPreview = std::move(previewPlayer_);
        alreadyPausedQueue = previewPausedQueue_;
    }
    if (oldPreview) {
        (void)oldPreview->stop();
        oldPreview.reset();
    }

    // Auto-pause active queue playback while auditioning so the two streams do not overlap.
    bool pausedNow = alreadyPausedQueue;
    if (!pausedNow && engine_ &&
        engine_->playbackState() == kanariv::types::PlaybackState::Playing) {
        if (engine_->pause()) {
            pausedNow = true;
            requestMediaSessionRefresh();
            noteStateChanged();
        }
    }

    double durSec = 0.0;
    if (auto meta = kanariv::media::extractMetadata(cmd.file); meta && meta->duration > 0.0)
        durSec = meta->duration;
    if (durSec <= 0.0)
        durSec = detail::durationFromDecoder(filePath);

    kanariv::player::PlayerOptions opts{};
    opts.logger = logger_.get();
    auto playerRes = kanariv::player::Player::create(opts);
    if (!playerRes) {
        if (pausedNow && !alreadyPausedQueue && engine_)
            (void)engine_->resume();
        return std::unexpected{playerRes.error()};
    }
    auto player = std::move(*playerRes);
    if (auto openRes = player->open(cmd.file); !openRes) {
        if (pausedNow && !alreadyPausedQueue && engine_)
            (void)engine_->resume();
        return std::unexpected{openRes.error()};
    }
    if (auto playRes = player->play(); !playRes) {
        if (pausedNow && !alreadyPausedQueue && engine_)
            (void)engine_->resume();
        return std::unexpected{playRes.error()};
    }
    {
        std::lock_guard<std::mutex> lk(previewMtx_);
        previewPlayer_ = std::move(player);
        previewFile_ = cmd.file;
        previewDuration_ = durSec;
        previewPausedQueue_ = pausedNow;
    }
    noteStateChanged();
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryExport& cmd) {
    if (cmd.path.empty()) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, "library export: missing path")};
    }
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                 ->library()
                 .exportLibraryJson(kanariv::utils::detail::pathFromUtf8(cmd.path));
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryImport& cmd) {
    if (cmd.path.empty()) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, "library import: missing path")};
    }
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                 ->library()
                 .importLibraryJson(kanariv::utils::detail::pathFromUtf8(cmd.path));
    if (!r)
        return std::unexpected{r.error()};
    noteStateChanged();
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TrackRate& cmd) {
    if (cmd.track_id == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "track rate: invalid id")};
    if (cmd.rating < 0 || cmd.rating > 5)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "track rate: rating must be 0..5")};
    if (!static_cast<kanariv::storage::Storage*>(storage_.database.get())
             ->tracks()
             .getTrack(cmd.track_id))
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                      std::format("track not found: {}", cmd.track_id))};
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                 ->tracks()
                 .setRating(cmd.track_id, cmd.rating);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryMaintenance& cmd) {
    if (cmd.action == "report") {
        auto report = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                          ->library()
                          .generateMaintenanceReport(cmd.library_id);
        if (!report)
            return std::unexpected{report.error()};
        kanariv::ipc::LibraryMaintenanceReport rep{};
        rep.tracks_checked = report->tracks_checked;
        for (const auto& t : report->missing_tracks)
            rep.missing_tracks.push_back(t);
        rep.duplicate_groups = report->duplicate_groups.size();
        rep.duplicate_tracks = report->duplicateTracks();
        return Result{std::move(rep)};
    }
    if (cmd.action == "prune") {
        kanariv::types::LibraryMaintenanceOptions opts{};
        opts.dry_run = cmd.dry_run;
        opts.prune_missing = true;
        auto report = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                          ->library()
                          .libraryApplyMaintenance(cmd.library_id, opts);
        if (!report)
            return std::unexpected{report.error()};
        if (cmd.dry_run) {
            kanariv::ipc::LibraryMaintenanceReport rep{};
            rep.tracks_checked = report->tracks_checked;
            for (const auto& t : report->missing_tracks)
                rep.missing_tracks.push_back(t);
            rep.duplicate_groups = report->duplicate_groups.size();
            rep.duplicate_tracks = report->duplicateTracks();
            return Result{std::move(rep)};
        }
        return Result{Empty{}};
    }
    return std::unexpected{kanariv::utils::makeError(
        kanariv::utils::StatusCode::InvalidArg,
        std::format("library maintenance: unknown action '{}' (expected 'report' or 'prune')",
                    cmd.action))};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::FolderPrefsSet& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    kanariv::types::FolderPrefs prefs;
    prefs.path = req.path;
    if (auto existing = db->listFolderPrefs()) {
        for (const auto& p : *existing) {
            if (p.path == req.path) {
                prefs = p;
                break;
            }
        }
    }
    if (req.remember_position.has_value())
        prefs.remember_position = *req.remember_position;
    if (req.excluded.has_value())
        prefs.excluded = *req.excluded;
    if (auto r = db->setFolderPrefs(prefs); !r)
        return std::unexpected{r.error()};
    return handle(FolderPrefsList{});
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::FolderPrefsList&) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto items = db->listFolderPrefs();
    if (!items)
        return std::unexpected{items.error()};
    return Result{FolderPrefsResult{.items = std::move(*items)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TrackResumeSet& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    if (auto r = db->setTrackResumePosition(req.track_id, req.position_ms); !r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryDuplicates&) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto groups = db->findDuplicates();
    if (!groups)
        return std::unexpected{groups.error()};
    return Result{DuplicatesResult{.groups = std::move(*groups)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::StatsRecap& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto recap = db->listeningRecap(req.from_ms, req.to_ms, req.top_n);
    if (!recap)
        return std::unexpected{recap.error()};
    return Result{ListeningRecapResult{.recap = std::move(*recap)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryFolderTree& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto tree = db->listFolderTree(req.parent_path);
    if (!tree)
        return std::unexpected{tree.error()};
    return Result{FolderTreeResult{.tree = std::move(*tree)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DeviceProfileList&) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto profiles = db->listDeviceProfiles();
    if (!profiles)
        return std::unexpected{profiles.error()};
    return Result{DeviceProfilesResult{.profiles = std::move(*profiles)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DeviceProfileSave& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    if (auto r = db->saveDeviceProfile(req.profile); !r)
        return std::unexpected{r.error()};
    return handle(DeviceProfileList{});
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::DeviceProfileDelete& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    if (auto r = db->deleteDeviceProfile(req.device_key); !r)
        return std::unexpected{r.error()};
    return handle(DeviceProfileList{});
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TagsFromFilename& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    PatternBatchResult res{};
    res.dry_run = req.dry_run;
    for (int64_t tid : req.track_ids) {
        auto trRes = db->tracks().getTrack(tid);
        if (!trRes) {
            res.items.push_back(PatternBatchItem{
                .track_id = tid, .error = trRes.error().message});
            continue;
        }
        auto tr = *trRes;
        auto parsed = kanariv::media::parseTagsFromFilename(tr.path, req.pattern);
        if (!parsed) {
            res.items.push_back(PatternBatchItem{
                .track_id = tid, .source = tr.path, .error = parsed.error().message});
            continue;
        }
        std::string preview;
        if (parsed->artist) {
            tr.artist = *parsed->artist;
            preview += "artist=" + *parsed->artist + "; ";
        }
        if (parsed->title) {
            tr.title = *parsed->title;
            preview += "title=" + *parsed->title + "; ";
        }
        if (parsed->album) {
            tr.album = *parsed->album;
            preview += "album=" + *parsed->album + "; ";
        }
        if (parsed->album_artist)
            tr.album_artist = *parsed->album_artist;
        if (parsed->genre)
            tr.genre = *parsed->genre;
        if (parsed->track_num) {
            tr.track_num = *parsed->track_num;
            preview += "track=" + std::to_string(*parsed->track_num) + "; ";
        }
        if (parsed->disc_num)
            tr.disc_num = *parsed->disc_num;
        if (parsed->year)
            tr.year = *parsed->year;

        bool applied = false;
        std::string err;
        if (!req.dry_run) {
            if (auto u = db->tracks().updateTrack(tr); !u)
                err = u.error().message;
            else
                applied = true;
        }
        res.items.push_back(PatternBatchItem{
            .track_id = tid,
            .source = tr.path,
            .target = std::move(preview),
            .applied = applied,
            .error = std::move(err),
        });
    }
    return Result{std::move(res)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::RenameFromTags& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    PatternBatchResult res{};
    res.dry_run = req.dry_run;
    for (int64_t tid : req.track_ids) {
        auto trRes = db->tracks().getTrack(tid);
        if (!trRes) {
            res.items.push_back(PatternBatchItem{
                .track_id = tid, .error = trRes.error().message});
            continue;
        }
        auto tr = *trRes;
        auto stemRes = kanariv::media::formatFilenameFromTags(tr, req.pattern);
        if (!stemRes) {
            res.items.push_back(PatternBatchItem{
                .track_id = tid, .source = tr.path, .error = stemRes.error().message});
            continue;
        }
        const std::filesystem::path oldPath(tr.path);
        const std::filesystem::path newPath =
            oldPath.parent_path() / (*stemRes + oldPath.extension().string());
        bool applied = false;
        std::string err;
        if (!req.dry_run && newPath != oldPath) {
            std::error_code ec;
            if (std::filesystem::exists(newPath, ec)) {
                err = "target file already exists";
            } else {
                std::filesystem::rename(oldPath, newPath, ec);
                if (ec) {
                    err = ec.message();
                } else {
                    tr.path = newPath.string();
                    if (tr.source.kind == kanariv::types::SourceKind::Path)
                        tr.source.key = tr.path;
                    if (auto u = db->tracks().updateTrack(tr); !u)
                        err = u.error().message;
                    else
                        applied = true;
                }
            }
        }
        res.items.push_back(PatternBatchItem{
            .track_id = tid,
            .source = oldPath.string(),
            .target = newPath.string(),
            .applied = applied,
            .error = std::move(err),
        });
    }
    return Result{std::move(res)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::AudioExport& req) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!db)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::State, "no storage attached")};
    auto tr = db->tracks().getTrack(req.track_id);
    if (!tr)
        return std::unexpected{tr.error()};
    kanariv::media::TranscodeRequest treq{};
    treq.input_path = tr->path;
    treq.output_path = req.output_path;
    treq.bitrate_kbps = req.bitrate_kbps;
    treq.start_ms = req.start_ms;
    treq.end_ms = req.end_ms;
    treq.fade_in_ms = req.fade_in_ms;
    treq.fade_out_ms = req.fade_out_ms;
    if (req.format == "flac")
        treq.format = kanariv::media::TranscodeFormat::Flac;
    else if (req.format == "aac")
        treq.format = kanariv::media::TranscodeFormat::Aac;
    else if (req.format == "opus")
        treq.format = kanariv::media::TranscodeFormat::Opus;
    else
        treq.format = kanariv::media::TranscodeFormat::Wav;
    auto expRes = kanariv::media::transcodeAudio(treq);
    if (!expRes)
        return std::unexpected{expRes.error()};
    return Result{Empty{}};
}

} // namespace kanariv::service
