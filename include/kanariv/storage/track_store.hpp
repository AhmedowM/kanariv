#pragma once

/**
 * @file track_store.hpp
 * @brief SQLite-backed track, bookmark, and lyrics persistence store.
 * @ingroup kanariv_storage
 */

#include <array>
#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string_view>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Track, bookmark, and lyrics persistence over a shared SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API TrackStore final {
  public:
    explicit TrackStore(std::shared_ptr<SqliteConnection> conn);
    ~TrackStore();
    TrackStore(const TrackStore&) = delete;
    TrackStore& operator=(const TrackStore&) = delete;

    bool isOpen() const noexcept;

    kanariv::utils::Expected<int64_t> insertTrack(const kanariv::types::TrackRow& t);
    kanariv::utils::Expected<void> updateTrack(const kanariv::types::TrackRow& t);
    kanariv::utils::Expected<void> deleteTrack(int64_t id);
    kanariv::utils::Expected<kanariv::types::TrackRow> getTrack(int64_t id);
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findByFingerprint(const std::array<uint8_t, 32>& fp);
    kanariv::utils::Expected<kanariv::types::TrackRow> findByPath(std::string_view path);
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findBySource(const kanariv::types::SourceRef& source);
    kanariv::utils::Expected<void> setRating(int64_t id, int32_t rating);

    kanariv::utils::Expected<std::vector<kanariv::types::Bookmark>>
    listBookmarks(int64_t tid);
    kanariv::utils::Expected<kanariv::types::Bookmark> bookmarkGet(int64_t id);
    kanariv::utils::Expected<void> bookmarkAdd(int64_t tid, int64_t pos,
                                               std::string_view note = {});
    kanariv::utils::Expected<void> bookmarkRemove(int64_t id);

    kanariv::utils::Expected<void> lyricsSet(int64_t tid, std::string_view lrc_text, bool is_synced,
                                             std::string_view source);
    kanariv::utils::Expected<kanariv::types::Lyrics> lyricsGet(int64_t tid);
    kanariv::utils::Expected<void> lyricsRemove(int64_t tid);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
