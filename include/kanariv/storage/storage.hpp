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

    static kanariv::utils::Expected<std::unique_ptr<Storage>> open(std::string_view path,
                                                                   const StorageOptions& opts = {});

    bool isOpen() const noexcept;
    kanariv::utils::Logger* logger() const noexcept;
    [[nodiscard]] const std::filesystem::path& path() const noexcept;

    [[nodiscard]] TrackStore& tracks() noexcept {
        return *tracks_;
    }
    [[nodiscard]] const TrackStore& tracks() const noexcept {
        return *tracks_;
    }
    [[nodiscard]] std::shared_ptr<TrackStore> trackStore() const noexcept {
        return tracks_;
    }

    [[nodiscard]] PlaylistStore& playlists() noexcept {
        return *playlists_;
    }
    [[nodiscard]] const PlaylistStore& playlists() const noexcept {
        return *playlists_;
    }
    [[nodiscard]] std::shared_ptr<PlaylistStore> playlistStore() const noexcept {
        return playlists_;
    }

    [[nodiscard]] QueueStore& queues() noexcept {
        return *queues_;
    }
    [[nodiscard]] const QueueStore& queues() const noexcept {
        return *queues_;
    }
    [[nodiscard]] std::shared_ptr<QueueStore> queueStore() const noexcept {
        return queues_;
    }

    [[nodiscard]] LibraryStore& library() noexcept {
        return *library_;
    }
    [[nodiscard]] const LibraryStore& library() const noexcept {
        return *library_;
    }
    [[nodiscard]] std::shared_ptr<LibraryStore> libraryStore() const noexcept {
        return library_;
    }

    [[nodiscard]] HistoryStore& history() noexcept {
        return *history_;
    }
    [[nodiscard]] const HistoryStore& history() const noexcept {
        return *history_;
    }
    [[nodiscard]] std::shared_ptr<HistoryStore> historyStore() const noexcept {
        return history_;
    }

    [[nodiscard]] BookmarkStore& bookmarks() noexcept {
        return *bookmarks_;
    }
    [[nodiscard]] const BookmarkStore& bookmarks() const noexcept {
        return *bookmarks_;
    }
    [[nodiscard]] std::shared_ptr<BookmarkStore> bookmarkStore() const noexcept {
        return bookmarks_;
    }

    [[nodiscard]] LyricsStore& lyrics() noexcept {
        return *lyrics_;
    }
    [[nodiscard]] const LyricsStore& lyrics() const noexcept {
        return *lyrics_;
    }
    [[nodiscard]] std::shared_ptr<LyricsStore> lyricsStore() const noexcept {
        return lyrics_;
    }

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
};

/**
 * @brief Builds the contract port aggregate for one Storage instance.
 * @ingroup kanariv_storage
 */
KANARIV_API kanariv::contracts::Storage makeStorage(std::shared_ptr<Storage> storage);

} // namespace kanariv::storage
