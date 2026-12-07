#pragma once

/**
 * @file playlist_store.hpp
 * @brief SQLite-backed playlist persistence store.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <kanariv/contracts/playlist_store.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <span>
#include <string_view>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Playlist persistence over a shared SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API PlaylistStore final : public kanariv::contracts::IPlaylistStore {
  public:
    explicit PlaylistStore(std::shared_ptr<SqliteConnection> conn);
    ~PlaylistStore() override;
    PlaylistStore(const PlaylistStore&) = delete;
    PlaylistStore& operator=(const PlaylistStore&) = delete;

    bool isOpen() const noexcept override;

    kanariv::utils::Expected<int64_t> createPlaylist(std::string_view name, int type = 0,
                                                     std::string_view smart_query = {}) override;
    kanariv::utils::Expected<kanariv::types::Playlist> getPlaylist(int64_t id) override;
    kanariv::utils::Expected<void> deletePlaylist(int64_t id) override;
    kanariv::utils::Expected<void> renamePlaylist(int64_t id, std::string_view newName) override;
    kanariv::utils::Expected<int64_t>
    createPlaylistFromTracks(std::string_view name, std::span<const int64_t> trackIds) override;
    kanariv::utils::Expected<std::vector<kanariv::types::Playlist>> listPlaylists() override;
    kanariv::utils::Expected<void> playlistAddTrack(int64_t pid, int64_t tid,
                                                    int64_t pos = -1) override;
    kanariv::utils::Expected<void> playlistRemoveTrack(int64_t pid, int64_t tid) override;
    kanariv::utils::Expected<void> playlistReorder(int64_t pid, int64_t from, int64_t to) override;
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>>
    playlistGetTracks(int64_t pid) override;

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
