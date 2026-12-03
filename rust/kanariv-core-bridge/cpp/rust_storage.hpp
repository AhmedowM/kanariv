#pragma once

/**
 * @file rust_storage.hpp
 * @brief `kanariv::contracts::Storage` adapters backed by Rust `kanariv-db` (`RustStorage`).
 * @details Promotes `kanariv-db` to the sole SQLite owner in the Rust daemon (Phase F):
 * `Engine` calls only the methods it actually uses (track lookup, queue inspection,
 * history, stats, and engine-state sidecar), and unused service-only contract methods
 * report `Unsupported`.
 */

#include <algorithm>
#include <array>
#include <cstdint>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "kanariv-core-bridge/src/bridge.rs.h"

namespace kanariv::core {
namespace detail {

[[nodiscard]] inline kanariv::utils::Error make_bridge_error(std::int32_t code,
                                                             const rust::String& message) {
    return kanariv::utils::makeError(static_cast<kanariv::utils::StatusCode>(code),
                                     std::string(message.data(), message.size()));
}

[[nodiscard]] inline kanariv::utils::Expected<void> unimplemented(const char* name) {
    return std::unexpected{
        kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                  std::string("rust storage adapter does not implement ") + name)};
}

template <typename T>
[[nodiscard]] kanariv::utils::Expected<T> unimplemented_val(const char* name) {
    return std::unexpected{
        kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                  std::string("rust storage adapter does not implement ") + name)};
}

[[nodiscard]] inline std::string to_std(const rust::String& s) {
    return std::string(s.data(), s.size());
}

[[nodiscard]] inline rust::Slice<const std::uint8_t> to_rust_bytes(std::string_view sv) {
    return rust::Slice<const std::uint8_t>(reinterpret_cast<const std::uint8_t*>(sv.data()),
                                           sv.size());
}

[[nodiscard]] inline kanariv::types::TrackRow convert_track(const DbTrack& t) {
    kanariv::types::TrackRow out;
    out.id = t.id;
    out.size = t.size;
    out.mtime = t.mtime;
    out.duration = t.duration;
    out.play_count = t.play_count;
    out.last_played = t.last_played;
    out.date_added = t.date_added;
    out.last_scanned = t.last_scanned;
    out.library_id = t.library_id;
    out.path = to_std(t.path);
    out.title = to_std(t.title);
    out.artist = to_std(t.artist);
    out.album = to_std(t.album);
    out.album_artist = to_std(t.album_artist);
    out.genre = to_std(t.genre);
    out.cover_art_path = to_std(t.cover_art_path);
    const std::size_t fp_len = std::min<std::size_t>(t.fingerprint.size(), out.fingerprint.size());
    for (std::size_t i = 0; i < fp_len; ++i) {
        out.fingerprint[i] = t.fingerprint[i];
    }
    out.sample_rate = t.sample_rate;
    out.channels = t.channels;
    out.bitrate = t.bitrate;
    out.year = t.year;
    out.track_num = t.track_num;
    out.disc_num = t.disc_num;
    out.rating = t.rating;
    out.dirty = t.dirty;
    out.source.kind = static_cast<kanariv::types::SourceKind>(t.source_kind);
    out.source.key = to_std(t.source_key);
    out.source.available = t.source_available;
    out.source.display_name = to_std(t.source_display_name);
    out.replayGainTrack = t.replay_gain_track;
    out.replayGainAlbum = t.replay_gain_album;
    return out;
}

[[nodiscard]] inline kanariv::types::Queue convert_queue(const DbQueue& q) {
    kanariv::types::Queue out;
    out.id = q.id;
    out.name = to_std(q.name);
    out.repeat_mode = static_cast<kanariv::types::RepeatMode>(q.repeat_mode);
    out.temp = q.temp;
    out.library_id = q.library_id;
    return out;
}

class RustTrackStore final : public kanariv::contracts::ITrackStore {
  public:
    explicit RustTrackStore(const RustStorage& rs) : rs_(rs) {}

    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::utils::Expected<kanariv::types::TrackRow> getTrack(int64_t id) override {
        const auto res = rs_.get_track(id);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return convert_track(res.track);
    }

    kanariv::utils::Expected<kanariv::types::TrackRow> findByPath(std::string_view path) override {
        const auto res = rs_.find_by_path(to_rust_bytes(path));
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return convert_track(res.track);
    }

    kanariv::utils::Expected<int64_t> insertTrack(const kanariv::types::TrackRow&) override {
        return unimplemented_val<int64_t>("insertTrack");
    }
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findByFingerprint(const std::array<uint8_t, 32>&) override {
        return unimplemented_val<kanariv::types::TrackRow>("findByFingerprint");
    }
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findBySource(const kanariv::types::SourceRef&) override {
        return unimplemented_val<kanariv::types::TrackRow>("findBySource");
    }
    kanariv::utils::Expected<void> updateTrack(const kanariv::types::TrackRow&) override {
        return unimplemented("updateTrack");
    }
    kanariv::utils::Expected<void> deleteTrack(int64_t) override {
        return unimplemented("deleteTrack");
    }
    kanariv::utils::Expected<void> setRating(int64_t, int32_t) override {
        return unimplemented("setRating");
    }
    kanariv::utils::Expected<std::vector<kanariv::types::Bookmark>>
    listBookmarks(int64_t) override {
        return unimplemented_val<std::vector<kanariv::types::Bookmark>>("listBookmarks");
    }
    kanariv::utils::Expected<kanariv::types::Bookmark> bookmarkGet(int64_t) override {
        return unimplemented_val<kanariv::types::Bookmark>("bookmarkGet");
    }
    kanariv::utils::Expected<void> bookmarkAdd(int64_t, int64_t, std::string_view) override {
        return unimplemented("bookmarkAdd");
    }
    kanariv::utils::Expected<void> bookmarkRemove(int64_t) override {
        return unimplemented("bookmarkRemove");
    }
    kanariv::utils::Expected<void> lyricsSet(int64_t, std::string_view, bool,
                                             std::string_view) override {
        return unimplemented("lyricsSet");
    }
    kanariv::utils::Expected<kanariv::types::Lyrics> lyricsGet(int64_t) override {
        return unimplemented_val<kanariv::types::Lyrics>("lyricsGet");
    }
    kanariv::utils::Expected<void> lyricsRemove(int64_t) override {
        return unimplemented("lyricsRemove");
    }

  private:
    const RustStorage& rs_;
};

class RustQueueStore final : public kanariv::contracts::IQueueStore {
  public:
    explicit RustQueueStore(const RustStorage& rs) : rs_(rs) {}

    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::utils::Expected<kanariv::types::Queue> getQueue(int64_t qid) override {
        const auto res = rs_.get_queue(qid);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return convert_queue(res.queue);
    }

    kanariv::utils::Expected<bool> queueExists(int64_t qid) override {
        const auto res = rs_.queue_exists(qid);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return res.value;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::Queue>> listQueues() override {
        const auto res = rs_.list_queues();
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        std::vector<kanariv::types::Queue> out;
        out.reserve(res.queues.size());
        for (const auto& q : res.queues)
            out.push_back(convert_queue(q));
        return out;
    }

    kanariv::utils::Expected<std::size_t> queueCount(int64_t qid) override {
        const auto res = rs_.queue_count(qid);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return res.value;
    }

    kanariv::utils::Expected<std::optional<std::size_t>> queueIndexOf(int64_t qid,
                                                                      int64_t trackId) override {
        const auto res = rs_.queue_index_of(qid, trackId);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        if (!res.has_value)
            return std::optional<std::size_t>{std::nullopt};
        return std::optional<std::size_t>{res.value};
    }

    kanariv::utils::Expected<kanariv::types::TrackRow> queueTrackAt(int64_t qid,
                                                                    int64_t index) override {
        const auto res = rs_.queue_track_at(qid, index);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return convert_track(res.track);
    }

    kanariv::utils::Expected<std::vector<kanariv::types::QueueItem>>
    listQueueItems(int64_t) override {
        return unimplemented_val<std::vector<kanariv::types::QueueItem>>("listQueueItems");
    }
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    tracksForQueue(int64_t) override {
        return unimplemented_val<std::vector<kanariv::types::TrackRow>>("tracksForQueue");
    }
    kanariv::utils::Expected<int64_t> createQueue(std::string_view, int64_t) override {
        return unimplemented_val<int64_t>("createQueue");
    }
    kanariv::utils::Expected<void> deleteQueue(int64_t) override {
        return unimplemented("deleteQueue");
    }
    kanariv::utils::Expected<void> setQueueTemp(int64_t, bool) override {
        return unimplemented("setQueueTemp");
    }
    kanariv::utils::Expected<void> setQueueRepeat(int64_t, kanariv::types::RepeatMode) override {
        return unimplemented("setQueueRepeat");
    }
    kanariv::utils::Expected<void> queueEnqueueBatch(int64_t, std::span<const int64_t>) override {
        return unimplemented("queueEnqueueBatch");
    }
    kanariv::utils::Expected<void> queueEnqueue(int64_t, int64_t, int64_t) override {
        return unimplemented("queueEnqueue");
    }
    kanariv::utils::Expected<void> queueRemove(int64_t, int64_t) override {
        return unimplemented("queueRemove");
    }
    kanariv::utils::Expected<void> queueMove(int64_t, std::size_t, std::size_t) override {
        return unimplemented("queueMove");
    }
    kanariv::utils::Expected<void> queueClear(int64_t) override {
        return unimplemented("queueClear");
    }

  private:
    const RustStorage& rs_;
};

class RustHistoryStore final : public kanariv::contracts::IHistoryStore {
  public:
    explicit RustHistoryStore(const RustStorage& rs) : rs_(rs) {}

    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::utils::Expected<void> markPlayed(int64_t track_id, int64_t started_at, int64_t,
                                              int64_t position_ms, double completion_pct,
                                              int64_t queue_id) override {
        const auto res =
            rs_.mark_played(track_id, started_at, completion_pct, position_ms, queue_id);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return {};
    }

    kanariv::utils::Expected<std::vector<kanariv::types::HistoryEntry>>
    listHistory(int limit) override {
        const auto res = rs_.list_history(limit);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        std::vector<kanariv::types::HistoryEntry> out;
        out.reserve(res.entries.size());
        for (const auto& e : res.entries) {
            kanariv::types::HistoryEntry item;
            item.id = e.id;
            item.track_id = e.track_id;
            item.started_at = e.started_at;
            item.completed_at = e.completed_at;
            item.position_ms = e.position_ms;
            item.completion_pct = e.completion_pct;
            item.queue_id = e.queue_id;
            item.title = to_std(e.title);
            item.artist = to_std(e.artist);
            item.path = to_std(e.path);
            item.duration = e.duration;
            out.push_back(std::move(item));
        }
        return out;
    }

    kanariv::utils::Expected<void> clearHistory() override {
        const auto res = rs_.clear_history();
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return {};
    }

  private:
    const RustStorage& rs_;
};

class RustLibraryStore final : public kanariv::contracts::ILibraryStore {
  public:
    explicit RustLibraryStore(const RustStorage& rs) : rs_(rs) {}

    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::Library>> listLibraries() override {
        return unimplemented_val<std::vector<kanariv::types::Library>>("listLibraries");
    }
    kanariv::utils::Expected<int64_t> libraryAdd(std::string_view, std::string_view) override {
        return unimplemented_val<int64_t>("libraryAdd");
    }
    kanariv::utils::Expected<void> libraryUpdate(const kanariv::types::Library&) override {
        return unimplemented("libraryUpdate");
    }
    kanariv::utils::Expected<void> libraryDelete(int64_t) override {
        return unimplemented("libraryDelete");
    }
    kanariv::utils::Expected<kanariv::types::LibraryStats>
    libraryStats(std::optional<int> topTracks, std::optional<int> topAlbums,
                 std::optional<int> topGenres, std::optional<int> topArtists) override {
        if (topTracks || topAlbums || topGenres || topArtists)
            return unimplemented_val<kanariv::types::LibraryStats>("libraryStats(topN)");
        const auto res = rs_.library_stats();
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        kanariv::types::LibraryStats stats;
        stats.tracks = static_cast<std::size_t>(res.tracks);
        stats.queues = static_cast<std::size_t>(res.queues);
        stats.playlists = static_cast<std::size_t>(res.playlists);
        stats.total_duration_ms = res.total_duration_ms;
        stats.total_play_time_ms = res.total_play_time_ms;
        return stats;
    }
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    listTracks(std::optional<kanariv::types::TrackQuery>) override {
        return unimplemented_val<std::vector<kanariv::types::TrackRow>>("listTracks");
    }
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>> searchTracks(std::string_view,
                                                                                 int) override {
        return unimplemented_val<std::vector<kanariv::types::TrackRow>>("searchTracks");
    }
    kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
    libraryReport(int64_t) override {
        return unimplemented_val<kanariv::types::LibraryMaintenanceReport>("libraryReport");
    }
    kanariv::utils::Expected<kanariv::types::LibraryMaintenanceReport>
    libraryApplyMaintenance(int64_t, const kanariv::types::LibraryMaintenanceOptions&) override {
        return unimplemented_val<kanariv::types::LibraryMaintenanceReport>(
            "libraryApplyMaintenance");
    }
    kanariv::utils::Expected<void> exportJson(const std::filesystem::path&) override {
        return unimplemented("exportJson");
    }
    kanariv::utils::Expected<void> importJson(const std::filesystem::path&) override {
        return unimplemented("importJson");
    }

  private:
    const RustStorage& rs_;
};

class RustPlaylistStore final : public kanariv::contracts::IPlaylistStore {
  public:
    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::utils::Expected<std::vector<kanariv::types::Playlist>> listPlaylists() override {
        return unimplemented_val<std::vector<kanariv::types::Playlist>>("listPlaylists");
    }
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    playlistGetTracks(int64_t) override {
        return unimplemented_val<std::vector<kanariv::types::TrackRow>>("playlistGetTracks");
    }
    kanariv::utils::Expected<kanariv::types::Playlist> getPlaylist(int64_t) override {
        return unimplemented_val<kanariv::types::Playlist>("getPlaylist");
    }
    kanariv::utils::Expected<int64_t> createPlaylist(std::string_view, int,
                                                     std::string_view) override {
        return unimplemented_val<int64_t>("createPlaylist");
    }
    kanariv::utils::Expected<void> playlistAddTrack(int64_t, int64_t, int64_t) override {
        return unimplemented("playlistAddTrack");
    }
    kanariv::utils::Expected<void> playlistRemoveTrack(int64_t, int64_t) override {
        return unimplemented("playlistRemoveTrack");
    }
    kanariv::utils::Expected<void> playlistReorder(int64_t, int64_t, int64_t) override {
        return unimplemented("playlistReorder");
    }
    kanariv::utils::Expected<void> renamePlaylist(int64_t, std::string_view) override {
        return unimplemented("renamePlaylist");
    }
    kanariv::utils::Expected<int64_t> createPlaylistFromTracks(std::string_view,
                                                               std::span<const int64_t>) override {
        return unimplemented_val<int64_t>("createPlaylistFromTracks");
    }
    kanariv::utils::Expected<void> deletePlaylist(int64_t) override {
        return unimplemented("deletePlaylist");
    }
};

class RustStateStore final : public kanariv::contracts::IPlaybackStateStore {
  public:
    explicit RustStateStore(const RustStorage& rs) : rs_(rs) {}

    bool isOpen() const noexcept override {
        return true;
    }

    kanariv::utils::Expected<kanariv::types::EngineState> load() override {
        const auto res = rs_.load_state();
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        kanariv::types::EngineState out;
        out.queue_name = to_std(res.state.queue_name);
        out.cursor_pos = res.state.cursor_pos;
        out.current_path = to_std(res.state.current_path);
        if (res.state.has_current_track_id)
            out.current_track_id = res.state.current_track_id;
        out.shuffle_perm.assign(res.state.shuffle_perm.begin(), res.state.shuffle_perm.end());
        out.repeat_mode = static_cast<kanariv::types::RepeatMode>(res.state.repeat_mode);
        out.shuffle_enabled = res.state.shuffle_enabled;
        out.volume = res.state.volume;
        out.pre_mute_volume = res.state.pre_mute_volume;
        out.position_ms = res.state.position_ms;
        return out;
    }

    kanariv::utils::Expected<void> save(const kanariv::types::EngineState& state) override {
        DbEngineState wire;
        wire.queue_name = rust::String::lossy(state.queue_name);
        wire.cursor_pos = state.cursor_pos;
        wire.current_path = rust::String::lossy(state.current_path);
        wire.has_current_track_id = state.current_track_id.has_value();
        wire.current_track_id = state.current_track_id.value_or(0);
        wire.shuffle_perm.reserve(state.shuffle_perm.size());
        for (const auto p : state.shuffle_perm)
            wire.shuffle_perm.push_back(p);
        wire.repeat_mode = std::to_underlying(state.repeat_mode);
        wire.shuffle_enabled = state.shuffle_enabled;
        wire.volume = state.volume;
        wire.pre_mute_volume = state.pre_mute_volume;
        wire.position_ms = state.position_ms;
        const auto res = rs_.save_state(wire);
        if (res.code != 0)
            return std::unexpected{make_bridge_error(res.code, res.message)};
        return {};
    }

  private:
    const RustStorage& rs_;
};

} // namespace detail

[[nodiscard]] inline kanariv::contracts::Storage make_rust_storage(const RustStorage& rs) {
    kanariv::contracts::Storage s;
    s.tracks = std::make_shared<detail::RustTrackStore>(rs);
    s.queues = std::make_shared<detail::RustQueueStore>(rs);
    s.history = std::make_shared<detail::RustHistoryStore>(rs);
    s.library = std::make_shared<detail::RustLibraryStore>(rs);
    s.playlists = std::make_shared<detail::RustPlaylistStore>();
    s.state = std::make_shared<detail::RustStateStore>(rs);
    return s;
}

} // namespace kanariv::core
