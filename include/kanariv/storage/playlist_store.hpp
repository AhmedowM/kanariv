#pragma once

/**
 * @file playlist_store.hpp
 * @brief SQLite-backed playlist persistence store.
 * @ingroup kanariv_storage
 */

#include <cstdint>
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
class KANARIV_API PlaylistStore final {
  public:
    explicit PlaylistStore(std::shared_ptr<SqliteConnection> conn);
    ~PlaylistStore();
    PlaylistStore(const PlaylistStore&) = delete;
    PlaylistStore& operator=(const PlaylistStore&) = delete;

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Creates a manual or smart playlist and returns its assigned playlist ID.
    kanariv::utils::Expected<int64_t> createPlaylist(std::string_view name, int type = 0,
                                                     std::string_view smart_query = {});
    /// Fetches a playlist record by its numeric ID.
    kanariv::utils::Expected<kanariv::types::Playlist> getPlaylist(int64_t id);
    /// Deletes playlist @p id and its track memberships.
    kanariv::utils::Expected<void> deletePlaylist(int64_t id);
    /// Renames playlist @p id to @p newName.
    kanariv::utils::Expected<void> renamePlaylist(int64_t id, std::string_view newName);
    /// Creates a new playlist populated with @p trackIds in order.
    kanariv::utils::Expected<int64_t> createPlaylistFromTracks(std::string_view name,
                                                               std::span<const int64_t> trackIds);
    /// Lists all playlists ordered by ID.
    kanariv::utils::Expected<std::vector<kanariv::types::Playlist>> listPlaylists();
    /// Appends or inserts track @p tid into playlist @p pid at @p pos (-1 appends at end).
    kanariv::utils::Expected<void> playlistAddTrack(int64_t pid, int64_t tid, int64_t pos = -1);
    /// Removes track @p tid from playlist @p pid.
    kanariv::utils::Expected<void> removeTrackFromPlaylist(int64_t pid, int64_t tid);
    /// Moves a track within playlist @p pid from index @p from to index @p to.
    kanariv::utils::Expected<void> reorderPlaylistTrack(int64_t pid, int64_t from, int64_t to);
    /// Lists all tracks belonging to playlist @p pid in playlist order.
    kanariv::utils::Expected<std::vector<kanariv::types::TrackRow>> listPlaylistTracks(int64_t pid);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
