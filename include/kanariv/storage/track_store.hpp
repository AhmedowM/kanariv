#pragma once

/**
 * @file track_store.hpp
 * @brief SQLite-backed track, bookmark, and lyrics persistence store.
 * @ingroup kanariv_storage
 */

#include <array>
#include <cstdint>
#include <kanariv/contracts/track_store.hpp>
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
class KANARIV_API TrackStore final : public kanariv::contracts::ITrackStore {
  public:
    explicit TrackStore(std::shared_ptr<SqliteConnection> conn);
    ~TrackStore() override;
    TrackStore(const TrackStore&) = delete;
    TrackStore& operator=(const TrackStore&) = delete;

    bool isOpen() const noexcept override;

    kanariv::utils::Expected<int64_t> insertTrack(const kanariv::types::TrackRow& t) override;
    kanariv::utils::Expected<void> updateTrack(const kanariv::types::TrackRow& t) override;
    kanariv::utils::Expected<void> deleteTrack(int64_t id) override;
    kanariv::utils::Expected<kanariv::types::TrackRow> getTrack(int64_t id) override;
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findByFingerprint(const std::array<uint8_t, 32>& fp) override;
    kanariv::utils::Expected<kanariv::types::TrackRow> findByPath(std::string_view path) override;
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findBySource(const kanariv::types::SourceRef& source) override;
    kanariv::utils::Expected<void> setRating(int64_t id, int32_t rating) override;

    kanariv::utils::Expected<std::vector<kanariv::types::Bookmark>>
    listBookmarks(int64_t tid) override;
    kanariv::utils::Expected<kanariv::types::Bookmark> bookmarkGet(int64_t id) override;
    kanariv::utils::Expected<void> bookmarkAdd(int64_t tid, int64_t pos,
                                               std::string_view note = {}) override;
    kanariv::utils::Expected<void> bookmarkRemove(int64_t id) override;

    kanariv::utils::Expected<void> lyricsSet(int64_t tid, std::string_view lrc_text, bool is_synced,
                                             std::string_view source) override;
    kanariv::utils::Expected<kanariv::types::Lyrics> lyricsGet(int64_t tid) override;
    kanariv::utils::Expected<void> lyricsRemove(int64_t tid) override;

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
