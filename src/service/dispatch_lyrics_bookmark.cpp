/**
 * @file dispatch_lyrics_bookmark.cpp
 * @brief History, bookmark and lyrics commands.
 * @ingroup kanariv_service
 */

#include <cstdint>
#include <expected>
#include <kanariv/fwd.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/lrc.hpp>
#include <string>
#include <utility>

#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif
#include "service_impl.hpp"

namespace kanariv::service {

using namespace kanariv::ipc;

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::HistoryList& cmd) {
    int limit = cmd.limit.value_or(50);
    if (limit <= 0)
        limit = 50;
    auto hist = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                    ->history()
                    .listHistory(limit);
    if (!hist)
        return std::unexpected{hist.error()};
    return Result{kanariv::ipc::History{std::move(*hist)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::HistoryClear&) {
    auto r =
        static_cast<kanariv::storage::Storage*>(storage_.database.get())->history().clearHistory();
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkList& cmd) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    if (!cmd.track_id.has_value()) {
        auto list = db->bookmarks().listAll();
        if (!list)
            return std::unexpected{list.error()};
        return Result{kanariv::ipc::Bookmarks{std::move(*list)}};
    }
    int64_t tid = *cmd.track_id;
    if (tid == 0)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "no current track")};
    auto list = db->bookmarks().list(tid);
    if (!list)
        return std::unexpected{list.error()};
    return Result{kanariv::ipc::Bookmarks{std::move(*list)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkAdd& cmd) {
    if (cmd.position_ms < 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "bookmark: negative position")};
    int64_t tid = cmd.track_id.value_or(engine_->currentTrack().id());
    if (tid == 0)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "no current track")};
    if (auto tr = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                      ->tracks()
                      .getTrack(tid);
        !tr)
        return std::unexpected{tr.error()};
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                 ->bookmarks()
                 .add(tid, cmd.position_ms, cmd.note);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkRemove& cmd) {
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                 ->bookmarks()
                 .remove(cmd.id);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkGoto& cmd) {
    auto b =
        static_cast<kanariv::storage::Storage*>(storage_.database.get())->bookmarks().get(cmd.id);
    if (!b)
        return std::unexpected{b.error()};
    auto pr = engine_->playTrack(b->track_id);
    if (!pr)
        return std::unexpected{pr.error()};
    if (auto sr = engine_->seek(static_cast<double>(b->position_ms) / 1000.0); !sr)
        return std::unexpected{sr.error()};
    return statusAfterChange();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LyricsGet& cmd) {
    int64_t tid = cmd.track_id.value_or(engine_->currentTrack().id());
    if (tid == 0)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "no current track")};
    auto l = static_cast<kanariv::storage::Storage*>(storage_.database.get())->lyrics().get(tid);
    if (!l)
        return std::unexpected{l.error()};
    auto parsedLines = kanariv::utils::parseLrcLines(l->lrc_text);
    return Result{kanariv::ipc::Lyrics{l->id, l->track_id, std::move(l->lrc_text), l->is_synced,
                                       std::move(l->source), l->fetched_at, std::move(parsedLines)}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LyricsSet& cmd) {
    if (cmd.lrc_text.empty())
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "lyrics: empty text")};
    int64_t tid = cmd.track_id.value_or(engine_->currentTrack().id());
    if (tid == 0)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "no current track")};
    if (auto tr = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                      ->tracks()
                      .getTrack(tid);
        !tr)
        return std::unexpected{tr.error()};
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                 ->lyrics()
                 .set(tid, cmd.lrc_text, cmd.is_synced, cmd.source);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LyricsRemove& cmd) {
    int64_t tid = cmd.track_id.value_or(engine_->currentTrack().id());
    if (tid == 0)
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::NotFound, "no current track")};
    auto r = static_cast<kanariv::storage::Storage*>(storage_.database.get())->lyrics().remove(tid);
    if (!r)
        return std::unexpected{r.error()};
    return Result{Empty{}};
}
} // namespace kanariv::service
