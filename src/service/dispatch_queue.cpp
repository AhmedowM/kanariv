#include <algorithm>
#include <cctype>
#include <cstddef>
#include <cstdint>
#include <engine/engine_access.hpp>
#include <expected>
#include <filesystem>
#include <format>
#include <kanariv/contracts/queue_store.hpp>
#include <kanariv/engine/queue_manager.hpp>
#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif
#include <kanariv/fwd.hpp>
#include <kanariv/media/audio_ext.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/math.hpp>
#include <kanariv/utils/parse.hpp>
#include <kanariv/utils/status_format.hpp>
#include <memory>
#include <optional>
#include <span>
#include <string>
#include <string_view>
#include <system_error>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

#include "memory_queue.hpp"
#include "service_impl.hpp"

namespace kanariv::service {

namespace detail {

double durationFromDecoder(const std::filesystem::path& path) noexcept;

/** Strips leading/trailing ASCII whitespace. */
inline std::string_view trimAscii(std::string_view s) {
    const auto isSpace = [](char c) { return c == ' ' || c == '\t' || c == '\n' || c == '\r'; };
    while (!s.empty() && isSpace(s.front()))
        s.remove_prefix(1);
    while (!s.empty() && isSpace(s.back()))
        s.remove_suffix(1);
    return s;
}

inline kanariv::utils::Expected<kanariv::types::TrackRow>
ensureTrack(kanariv::contracts::Storage& storage, const std::filesystem::path& p) {
    kanariv::types::TrackRow t;
    t.path = kanariv::utils::detail::pathToUtf8(p);
    t.duration = durationFromDecoder(p);
    std::error_code ec2;
    auto sz = std::filesystem::file_size(p, ec2);
    if (!ec2)
        t.size = static_cast<int64_t>(sz);
    auto ftime = std::filesystem::last_write_time(p, ec2);
    if (!ec2)
        t.mtime = kanariv::utils::fileTimeToUnixSeconds(ftime);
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
#ifdef KANARIV_ENABLE_DATABASE
    if (auto* db = static_cast<kanariv::storage::Storage*>(storage.database.get())) {
        auto fpRes = kanariv::media::internal::computeFingerprint(p);
        if (!fpRes)
            return std::unexpected{fpRes.error()};
        t.fingerprint = *fpRes;
        auto ins = db->tracks().insertTrack(t);
        if (ins) {
            t.id = *ins;
            return t;
        }
        if (ins.error().code == kanariv::utils::StatusCode::AlreadyExists) {
            if (auto existing = db->tracks().findByFingerprint(t.fingerprint))
                return std::move(*existing);
            if (auto byPath = db->tracks().findByPath(t.path))
                return std::move(*byPath);
        }
        return std::unexpected{ins.error()};
    }
#endif
    if (auto* mq = dynamic_cast<MemoryQueueStore*>(storage.queues.get()))
        return mq->registerEphemeralTrack(std::move(t));
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                                     "no track or memory queue store")};
}

kanariv::utils::Expected<void> enqueueInChunks(kanariv::contracts::IQueueStore& queues, int64_t qid,
                                               std::span<const int64_t> ids) {
    for (std::size_t off = 0; off < ids.size(); off += kanariv::contracts::queueBatchChunk) {
        const std::size_t n = std::min(kanariv::contracts::queueBatchChunk, ids.size() - off);
        if (auto r = queues.queueEnqueueBatch(qid, ids.subspan(off, n)); !r)
            return std::unexpected{r.error()};
    }
    return {};
}

/** One parsed `#pos:<n>` / `#id:<n>` selector (A2a grammar). */
struct QueueSelector final {
    int64_t number{0};
    bool byTrackId{false};
};

kanariv::utils::Expected<QueueSelector> parseQueueSelector(std::string_view raw) {
    //   "#pos:<n>" = zero-based queue position, "#id:<n>" = track id. A bare
    //   number used to mean "position", which silently removed a different row
    //   when the client meant an id; it is rejected instead of guessed.
    std::string_view spec = trimAscii(raw);
    QueueSelector out;
    if (spec.starts_with("#id:")) {
        out.byTrackId = true;
        spec.remove_prefix(4);
    } else if (spec.starts_with("#pos:")) {
        spec.remove_prefix(5);
    } else {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                      "ambiguous idOrIndex (use #pos:<n> or #id:<n>)")};
    }
    const auto number = kanariv::utils::parseId(spec);
    if (!number) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, "invalid idOrIndex (use #pos:<n> or #id:<n>)")};
    }
    out.number = *number;
    return out;
}

/**
 * @brief Resolves one QueueAdd query to library tracks.
 * @details Audio path, library id and path lookup behave as the direct-play
 * branch; anything else falls back to a library search capped at 50 matches.
 */
kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
resolveAddQuery(kanariv::contracts::Storage& storage, std::string_view query, bool search) {
#ifdef KANARIV_ENABLE_DATABASE
    auto* db = static_cast<kanariv::storage::Storage*>(storage.database.get());
#else
    void* db = nullptr;
#endif
    if (search) {
#ifdef KANARIV_ENABLE_DATABASE
        if (!db) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::State,
                                          "database unavailable: search requires a database")};
        }
        auto sr = db->library().searchTracks(query, 50);
        if (!sr)
            return std::unexpected{sr.error()};
        if (sr->empty()) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::NotFound, std::format("no matches for: {}", query))};
        }
        return std::move(*sr);
#else
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::Unsupported, "library search is disabled in this build")};
#endif
    }
    std::filesystem::path p(query);
    std::error_code ec;
    const bool exists = std::filesystem::exists(p, ec);
    if (!ec && kanariv::media::hasAudioExt(p)) {
        if (!exists) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::NotFound, std::format("track not found: {}", query))};
        }
        auto trRes = ensureTrack(storage, p);
        if (!trRes)
            return std::unexpected{trRes.error()};
        std::vector<kanariv::types::TrackRow> single;
        single.reserve(1);
        single.push_back(std::move(*trRes));
        return single;
    }
#ifdef KANARIV_ENABLE_DATABASE
    if (!db) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::NotFound, std::format("track not found: {}", query))};
    }
    // A numeric query is a library id (paths are resolved below).
    const auto id = kanariv::utils::parseId(trimAscii(query));
    if (id && *id != 0) {
        auto tr = db->tracks().getTrack(*id);
        if (!tr)
            return std::unexpected{tr.error()};
        std::vector<kanariv::types::TrackRow> single;
        single.reserve(1);
        single.push_back(std::move(*tr));
        return single;
    }
    if (auto tr = db->tracks().findByPath(query)) {
        std::vector<kanariv::types::TrackRow> single;
        single.reserve(1);
        single.push_back(std::move(*tr));
        return single;
    }
    auto sr = db->library().searchTracks(query, 50);
    if (!sr)
        return std::unexpected{sr.error()};
    if (sr->empty()) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::NotFound, std::format("track not found: {}", query))};
    }
    return std::move(*sr);
#else
    (void)db;
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                     std::format("track not found: {}", query))};
#endif
}

double durationFromDecoder(const std::filesystem::path& path) noexcept {
    try {
        auto readerRes = kanariv::media::FileReader::open(path);
        if (!readerRes)
            return 0.0;
        auto& readerPtr = readerRes.value();
        auto decRes = kanariv::media::Decoder::open(*readerPtr);
        if (!decRes)
            return 0.0;
        auto& decPtr = decRes.value();
        std::uint32_t sr = decPtr->sampleRate();
        std::uint64_t frames = decPtr->totalFrames();
        if (sr == 0)
            return 0.0;
        return static_cast<double>(frames) / static_cast<double>(sr);
    } catch (...) {
        return 0.0;
    }
}

} // namespace detail

using kanariv::engine::detail::EngineAccess;
using namespace kanariv::ipc;
using kanariv::ipc::QueueAdd;
using kanariv::ipc::QueueClear;
using kanariv::ipc::QueueList;
using kanariv::ipc::QueueMove;
using kanariv::ipc::QueueQueues;
using kanariv::ipc::QueueRemove;
using kanariv::ipc::QueueRepeat;
using kanariv::ipc::QueueShuffle;
using kanariv::ipc::QueueSwitch;

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueList& ql) {
    if (ql.order != "playback" && ql.order != "added" && !ql.order.empty())
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, "queue list: invalid order (added|playback)")};
    int64_t qid = ql.qid.value_or(engine_->queueManager().activeQueueId());
    auto snap = engine_->queueManager().inspectQueue(qid);
    if (!snap)
        return std::unexpected{snap.error()};
    std::vector<kanariv::types::TrackRow> tracks;
    if (ql.order != "added") {
        tracks.reserve(snap->playback_order.size());
        for (int64_t eid : snap->playback_order) {
            for (std::size_t i = 0; i < snap->entries.size() && i < snap->tracks.size(); ++i) {
                if (snap->entries[i].id == eid) {
                    tracks.push_back(snap->tracks[i]);
                    break;
                }
            }
        }
    } else {
        tracks = std::move(snap->tracks);
    }
    return Result{QueueTracks{std::move(tracks)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueQueues&) {
    auto summaries = engine_->queueManager().listQueues();
    if (!summaries)
        return std::unexpected{summaries.error()};
    kanariv::ipc::Queues out{};
    out.entries.reserve(summaries->size());
    for (const auto& s : *summaries) {
        out.entries.push_back(kanariv::ipc::QueueEntry{s.queue.id, s.queue.name, s.entry_count,
                                                       s.is_active, s.queue.temp});
    }
    return Result{std::move(out)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueCreate& qc) {
    if (qc.name.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "queue create: missing name")};
    auto id = engine_->queueManager().createQueue(qc.name, false, config_.base.repeatDefault,
                                                  config_.base.shuffleCyclePolicy);
    if (!id)
        return std::unexpected{id.error()};
    return Result{kanariv::ipc::QueueCreated{*id, qc.name}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueDelete& qd) {
    auto r = engine_->queueManager().deleteQueue(qd.qid);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlayFiles& cmd) {
    stopPreview();
    if (cmd.paths.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "play files: missing paths")};
    for (auto& ps : cmd.paths) {
        std::filesystem::path p(ps);
        std::error_code ec;
        if (!std::filesystem::is_regular_file(p, ec) || ec)
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::NotFound, std::format("track not found: {}", ps))};
        if (!kanariv::media::hasAudioExt(p))
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                          std::format("unsupported file type: {}", ps))};
    }
    std::vector<int64_t> ids;
    ids.reserve(cmd.paths.size());
    for (auto& ps : cmd.paths) {
        auto trRes = detail::ensureTrack(storage_, kanariv::utils::detail::pathFromUtf8(ps));
        if (!trRes)
            return std::unexpected{trRes.error()};
        ids.push_back(trRes->id);
    }
    std::string first = kanariv::utils::detail::pathToUtf8(
        kanariv::utils::detail::pathFromUtf8(cmd.paths.front()).filename());
    auto qid = engine_->queueManager().createQueue("temp: " + first, !cmd.save);
    if (!qid)
        return std::unexpected{qid.error()};
    for (std::size_t off = 0; off < ids.size(); off += kanariv::contracts::queueBatchChunk) {
        const std::size_t n = std::min(kanariv::contracts::queueBatchChunk, ids.size() - off);
        auto er = engine_->queueManager().insertTracks(
            *qid, std::span<const int64_t>(ids).subspan(off, n),
            kanariv::types::QueueInsertTarget::Append);
        if (!er)
            return std::unexpected{er.error()};
    }
    auto act =
        engine_->queueManager().activateQueue(*qid, kanariv::types::TrackPosition::TrackStart);
    if (!act)
        return std::unexpected{act.error()};
    auto pr = engine_->play();
    if (!pr)
        return std::unexpected{pr.error()};
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueSwitch& qs) {
    auto act = engine_->queueManager().activateQueue(qs.qid, config_.base.queueActivationPolicy);
    if (!act) {
        if (act.error().code == kanariv::utils::StatusCode::NotFound) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                          "queue not found: " + std::to_string(qs.qid))};
        }
        return std::unexpected{act.error()};
    }
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueJump& qj) {
    stopPreview();
    auto pr = engine_->playTrack(qj.track_id);
    if (!pr)
        return std::unexpected{pr.error()};
    requestMediaSessionRefresh();
    return statusAfterChange("started");
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueAdd& qa) {
    int64_t qid = qa.qid.value_or(engine_->queueManager().activeQueueId());
    const auto target = qa.play_next ? kanariv::types::QueueInsertTarget::Next
                                     : kanariv::types::QueueInsertTarget::Append;
    auto resolved = detail::resolveAddQuery(storage_, qa.query, qa.search);
    if (!resolved)
        return std::unexpected{resolved.error()};
    QueueAddReport report;
    std::vector<int64_t> ids;
    ids.reserve(resolved->size());
    for (auto& t : *resolved) {
        QueueAddItem item;
        item.query = qa.query;
        item.status = "added";
        ids.push_back(t.id);
        item.track = std::move(t);
        report.items.push_back(std::move(item));
    }
    if (!ids.empty()) {
        for (std::size_t off = 0; off < ids.size(); off += kanariv::contracts::queueBatchChunk) {
            const std::size_t n = std::min(kanariv::contracts::queueBatchChunk, ids.size() - off);
            auto er = engine_->queueManager().insertTracks(
                qid, std::span<const int64_t>(ids).subspan(off, n), target);
            if (!er)
                return std::unexpected{er.error()};
        }
        noteStateChanged();
    }
    return Result{std::move(report)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueAddBatch& qb) {
    int64_t qid = qb.qid.value_or(engine_->queueManager().activeQueueId());
    const auto target = qb.play_next ? kanariv::types::QueueInsertTarget::Next
                                     : kanariv::types::QueueInsertTarget::Append;
    auto q = storage_.queues->getQueue(qid);
    if (!q)
        return std::unexpected{q.error()};
    QueueAddReport report;
    std::vector<int64_t> ids;
    std::vector<std::size_t> reportIdx;
    for (const auto& query : qb.queries) {
        auto resolved = detail::resolveAddQuery(storage_, query, qb.search);
        if (!resolved) {
            QueueAddItem item;
            item.query = query;
            item.status = "failed";
            item.detail = resolved.error().code == kanariv::utils::StatusCode::NotFound
                              ? std::string{"not found"}
                              : resolved.error().message;
            report.items.push_back(std::move(item));
            continue;
        }
        for (auto& t : *resolved) {
            QueueAddItem item;
            item.query = query;
            item.status = "added";
            ids.push_back(t.id);
            reportIdx.push_back(report.items.size());
            item.track = std::move(t);
            report.items.push_back(std::move(item));
        }
    }
    if (!ids.empty()) {
        std::size_t committed = 0;
        for (std::size_t off = 0; off < ids.size(); off += kanariv::contracts::queueBatchChunk) {
            const std::size_t n = std::min(kanariv::contracts::queueBatchChunk, ids.size() - off);
            auto er = engine_->queueManager().insertTracks(
                qid, std::span<const int64_t>(ids).subspan(off, n), target);
            if (!er) {
                for (std::size_t k = off; k < ids.size(); ++k) {
                    report.items[reportIdx[k]].status = "failed";
                    report.items[reportIdx[k]].detail = er.error().message;
                }
                if (committed == 0)
                    return std::unexpected{er.error()};
                noteStateChanged();
                return Result{std::move(report)};
            }
            committed += n;
        }
        noteStateChanged();
    }
    return Result{std::move(report)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueRemove& qr) {
    int64_t qid = engine_->queueManager().activeQueueId();
    auto selector = detail::parseQueueSelector(qr.idOrIndex);
    if (!selector) {
        return std::unexpected{kanariv::utils::makeError(
            selector.error().code, std::format("queue remove: {}", selector.error().message))};
    }
    auto snap = engine_->queueManager().inspectQueue(qid);
    if (!snap)
        return std::unexpected{snap.error()};
    int64_t entryId = 0;
    if (selector->byTrackId) {
        for (const auto& entry : snap->entries) {
            if (entry.track_id == selector->number) {
                entryId = entry.id;
                break;
            }
        }
    } else {
        if (selector->number >= 0 &&
            static_cast<std::size_t>(selector->number) < snap->entries.size()) {
            entryId = snap->entries[static_cast<std::size_t>(selector->number)].id;
        }
    }
    if (entryId == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound,
                                                         "queue item not found")};
    auto removedRes =
        engine_->queueManager().removeEntry(qid, entryId, config_.base.playingEntryPolicy);
    if (!removedRes)
        return std::unexpected{removedRes.error()};
    auto tracks = storage_.queues->tracksForQueue(qid);
    if (!tracks)
        return std::unexpected{tracks.error()};
    noteStateChanged();
    return Result{QueueTracks{std::move(*tracks)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueRemoveBatch& qb) {
    int64_t qid = engine_->queueManager().activeQueueId();
    auto q = storage_.queues->getQueue(qid);
    if (!q)
        return std::unexpected{q.error()};
    QueueRemoveReport report;
    bool changed = false;
    for (const auto& raw : qb.selectors) {
        QueueRemoveItem item;
        item.selector = raw;
        auto selector = detail::parseQueueSelector(raw);
        if (!selector) {
            item.status = "failed";
            item.detail = selector.error().message;
            report.items.push_back(std::move(item));
            continue;
        }
        auto snap = engine_->queueManager().inspectQueue(qid);
        if (!snap)
            return std::unexpected{snap.error()};
        int64_t entryId = 0;
        std::optional<std::size_t> origIdx;
        if (selector->byTrackId) {
            for (std::size_t i = 0; i < snap->entries.size(); ++i) {
                if (snap->entries[i].track_id == selector->number) {
                    entryId = snap->entries[i].id;
                    origIdx = i;
                    break;
                }
            }
        } else {
            if (selector->number >= 0 &&
                static_cast<std::size_t>(selector->number) < snap->entries.size()) {
                origIdx = static_cast<std::size_t>(selector->number);
                entryId = snap->entries[*origIdx].id;
            }
        }
        if (entryId == 0 || !origIdx || *origIdx >= snap->tracks.size()) {
            item.status = "missing";
            report.items.push_back(std::move(item));
            continue;
        }
        item.track = snap->tracks[*origIdx];
        auto removedRes =
            engine_->queueManager().removeEntry(qid, entryId, config_.base.playingEntryPolicy);
        if (!removedRes) {
            item.track = kanariv::types::TrackRow{};
            item.status = removedRes.error().code == kanariv::utils::StatusCode::NotFound
                              ? "missing"
                              : "failed";
            item.detail = removedRes.error().message;
            report.items.push_back(std::move(item));
            continue;
        }
        item.status = "removed";
        changed = true;
        report.items.push_back(std::move(item));
    }
    if (changed) {
        noteStateChanged();
    }
    return Result{std::move(report)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueMove& qm) {
    int64_t qid = engine_->queueManager().activeQueueId();
    auto snap = engine_->queueManager().inspectQueue(qid);
    if (!snap)
        return std::unexpected{snap.error()};
    if (qm.from >= snap->entries.size() || qm.to >= snap->entries.size())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "queue move: index out of range")};
    const int64_t entryId = snap->entries[qm.from].id;
    auto moved = engine_->queueManager().moveEntry(
        qid, entryId, kanariv::types::QueueInsertTarget::AtPosition, qm.to);
    if (!moved)
        return std::unexpected{moved.error()};
    auto tracks = storage_.queues->tracksForQueue(qid);
    if (!tracks)
        return std::unexpected{tracks.error()};
    noteStateChanged();
    return Result{QueueTracks{std::move(*tracks)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueClear&) {
    int64_t qid = engine_->queueManager().activeQueueId();
    const auto policy = config_.base.clearStopsPlayback
                            ? kanariv::types::PlayingEntryPolicy::Stop
                            : kanariv::types::PlayingEntryPolicy::FinishCurrent;
    auto r = engine_->queueManager().clearEntries(qid, policy);
    if (!r)
        return std::unexpected{r.error()};
    noteStateChanged();
    return Result{QueueTracks{{}}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueShuffle& qs) {
    const int64_t qid = engine_->queueManager().activeQueueId();
    const bool want = qs.on.value_or(!engine_->queueManager().activeShuffle());
    if (want) {
        (void)engine_->queueManager().setShuffleCyclePolicy(qid, config_.base.shuffleCyclePolicy);
    }
    auto r = engine_->queueManager().setShuffle(qid, want, config_.base.shuffleMode);
    if (!r)
        return std::unexpected{r.error()};
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::QueueRepeat& qr) {
    if (qr.mode.has_value()) {
        auto r =
            engine_->queueManager().setRepeat(engine_->queueManager().activeQueueId(), *qr.mode);
        if (!r)
            return std::unexpected{r.error()};
    }
    if (qr.mode.has_value())
        return statusAfterChange();
    return statusResult();
}

} // namespace kanariv::service
