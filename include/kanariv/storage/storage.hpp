#pragma once

/**
 * @file storage.hpp
 * @brief SQLite storage facade owning one connection and focused domain stores.
 * @ingroup kanariv_storage
 */

#include <filesystem>
#include <kanariv/contracts/storage.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/storage/bookmark_store.hpp>
#include <kanariv/storage/eq_preset_store.hpp>
#include <kanariv/storage/history_store.hpp>
#include <kanariv/storage/library_store.hpp>
#include <kanariv/storage/lyrics_store.hpp>
#include <kanariv/storage/playlist_store.hpp>
#include <kanariv/storage/queue_store.hpp>
#include <kanariv/storage/track_store.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string_view>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Options for opening Storage.
 * @ingroup kanariv_storage
 */
struct StorageOptions {
    kanariv::utils::Logger* logger{nullptr};
    bool allowUri{false};
};

/**
 * @brief SQLite storage handle owning a shared connection and domain stores.
 * @ingroup kanariv_storage
 */
class KANARIV_API Storage final {
  public:
    Storage();
    explicit Storage(const StorageOptions& opts);
    ~Storage();
    Storage(const Storage&) = delete;
    Storage& operator=(const Storage&) = delete;
    Storage(Storage&& o) noexcept;
    Storage& operator=(Storage&& o) noexcept;

    /// Opens or creates an SQLite storage database at @p path (or `:memory:`).
    static kanariv::utils::Expected<std::unique_ptr<Storage>> open(std::string_view path,
                                                                   const StorageOptions& opts = {});

    /// Returns true if the SQLite database connection is open.
    bool isOpen() const noexcept;
    /// Returns the logger attached to this storage instance, or nullptr if none.
    kanariv::utils::Logger* logger() const noexcept;
    /// Returns the filesystem path the database was opened with (empty for `:memory:`).
    [[nodiscard]] const std::filesystem::path& path() const noexcept;

    /// Returns the mutable track persistence facade.
    [[nodiscard]] TrackStore& tracks() noexcept {
        return *tracks_;
    }
    /// Returns the const track persistence facade.
    [[nodiscard]] const TrackStore& tracks() const noexcept {
        return *tracks_;
    }
    /// Returns the shared track store handle.
    [[nodiscard]] std::shared_ptr<TrackStore> trackStore() const noexcept {
        return tracks_;
    }

    /// Returns the mutable playlist persistence facade.
    [[nodiscard]] PlaylistStore& playlists() noexcept {
        return *playlists_;
    }
    /// Returns the const playlist persistence facade.
    [[nodiscard]] const PlaylistStore& playlists() const noexcept {
        return *playlists_;
    }
    /// Returns the shared playlist store handle.
    [[nodiscard]] std::shared_ptr<PlaylistStore> playlistStore() const noexcept {
        return playlists_;
    }

    /// Returns the mutable queue persistence facade.
    [[nodiscard]] QueueStore& queues() noexcept {
        return *queues_;
    }
    /// Returns the const queue persistence facade.
    [[nodiscard]] const QueueStore& queues() const noexcept {
        return *queues_;
    }
    /// Returns the shared queue store handle.
    [[nodiscard]] std::shared_ptr<QueueStore> queueStore() const noexcept {
        return queues_;
    }

    /// Returns the mutable library catalogue facade.
    [[nodiscard]] LibraryStore& library() noexcept {
        return *library_;
    }
    /// Returns the const library catalogue facade.
    [[nodiscard]] const LibraryStore& library() const noexcept {
        return *library_;
    }
    /// Returns the shared library store handle.
    [[nodiscard]] std::shared_ptr<LibraryStore> libraryStore() const noexcept {
        return library_;
    }

    /// Returns the mutable playback history facade.
    [[nodiscard]] HistoryStore& history() noexcept {
        return *history_;
    }
    /// Returns the const playback history facade.
    [[nodiscard]] const HistoryStore& history() const noexcept {
        return *history_;
    }
    /// Returns the shared history store handle.
    [[nodiscard]] std::shared_ptr<HistoryStore> historyStore() const noexcept {
        return history_;
    }

    /// Returns the mutable bookmark persistence facade.
    [[nodiscard]] BookmarkStore& bookmarks() noexcept {
        return *bookmarks_;
    }
    /// Returns the const bookmark persistence facade.
    [[nodiscard]] const BookmarkStore& bookmarks() const noexcept {
        return *bookmarks_;
    }
    /// Returns the shared bookmark store handle.
    [[nodiscard]] std::shared_ptr<BookmarkStore> bookmarkStore() const noexcept {
        return bookmarks_;
    }

    /// Returns the mutable lyrics persistence facade.
    [[nodiscard]] LyricsStore& lyrics() noexcept {
        return *lyrics_;
    }
    /// Returns the const lyrics persistence facade.
    [[nodiscard]] const LyricsStore& lyrics() const noexcept {
        return *lyrics_;
    }
    /// Returns the shared lyrics store handle.
    [[nodiscard]] std::shared_ptr<LyricsStore> lyricsStore() const noexcept {
        return lyrics_;
    }

    /// Returns the mutable equalizer preset persistence facade.
    [[nodiscard]] EqPresetStore& eqPresets() noexcept {
        return *eqPresets_;
    }
    /// Returns the const equalizer preset persistence facade.
    [[nodiscard]] const EqPresetStore& eqPresets() const noexcept {
        return *eqPresets_;
    }

    kanariv::utils::Expected<void> setTrackResumePosition(int64_t trackId, int64_t positionMs);
    kanariv::utils::Expected<int64_t> getTrackResumePosition(int64_t trackId);
    kanariv::utils::Expected<void> setFolderPrefs(const kanariv::types::FolderPrefs& prefs);
    kanariv::utils::Expected<std::vector<kanariv::types::FolderPrefs>> listFolderPrefs();
    kanariv::utils::Expected<std::vector<kanariv::types::DuplicateGroup>> findDuplicates();
    /// Computes on-device listening calendar buckets, streaks, and top entities over [fromMs, toMs].
    kanariv::utils::Expected<kanariv::types::ListeningRecap>
    listeningRecap(int64_t fromMs = 0, int64_t toMs = 0, int topN = 10);
    /// Returns hierarchical child folders and direct child tracks under @p parentPath (empty = root).
    kanariv::utils::Expected<kanariv::types::FolderTree>
    listFolderTree(std::string_view parentPath = {});
    /// Lists all saved per-device audio/EQ auto-profiles.
    kanariv::utils::Expected<std::vector<kanariv::types::DeviceAudioProfile>> listDeviceProfiles();
    /// Saves or updates a per-device audio/EQ auto-profile.
    kanariv::utils::Expected<void>
    saveDeviceProfile(const kanariv::types::DeviceAudioProfile& profile);
    /// Deletes a saved per-device audio/EQ auto-profile by @p deviceKey.
    kanariv::utils::Expected<void> deleteDeviceProfile(std::string_view deviceKey);
    /// Returns the shared equalizer preset store handle.
    [[nodiscard]] std::shared_ptr<EqPresetStore> eqPresetStore() const noexcept {
        return eqPresets_;
    }

    /// Builds the backend-neutral contracts::Storage port aggregate for this instance.
    [[nodiscard]] kanariv::contracts::Storage contracts() const;

  private:
    friend struct StorageAccess;
    std::shared_ptr<SqliteConnection> conn_;
    std::shared_ptr<TrackStore> tracks_;
    std::shared_ptr<PlaylistStore> playlists_;
    std::shared_ptr<QueueStore> queues_;
    std::shared_ptr<LibraryStore> library_;
    std::shared_ptr<HistoryStore> history_;
    std::shared_ptr<BookmarkStore> bookmarks_;
    std::shared_ptr<LyricsStore> lyrics_;
    std::shared_ptr<EqPresetStore> eqPresets_;
};

/**
 * @brief Builds the contract port aggregate for one Storage instance.
 * @ingroup kanariv_storage
 */
KANARIV_API kanariv::contracts::Storage makeStorage(std::shared_ptr<Storage> storage);

} // namespace kanariv::storage
