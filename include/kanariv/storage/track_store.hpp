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

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Inserts a new track row and returns its assigned track ID.
    kanariv::utils::Expected<int64_t> insertTrack(const kanariv::types::TrackRow& t);
    /// Updates metadata and file fields for an existing track row.
    kanariv::utils::Expected<void> updateTrack(const kanariv::types::TrackRow& t);
    /// Soft-deletes or removes a track by its numeric ID.
    kanariv::utils::Expected<void> deleteTrack(int64_t id);
    /// Fetches a track by its numeric ID.
    kanariv::utils::Expected<kanariv::types::TrackRow> getTrack(int64_t id);
    /// Looks up a track by its 32-byte sampled audio fingerprint.
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findByFingerprint(const std::array<uint8_t, 32>& fp);
    /// Looks up a track by its canonical filesystem path.
    kanariv::utils::Expected<kanariv::types::TrackRow> findByPath(std::string_view path);
    /// Looks up a track by its media SourceRef descriptor.
    kanariv::utils::Expected<kanariv::types::TrackRow>
    findBySource(const kanariv::types::SourceRef& source);
    /// Updates the user rating (0..5) for track @p id.
    kanariv::utils::Expected<void> setRating(int64_t id, int32_t rating);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
