#pragma once

/**
 * @file lyrics_store.hpp
 * @brief Lyrics persistence facade for kanariv::storage.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string_view>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Track lyrics repository backed by SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API LyricsStore final {
  public:
    explicit LyricsStore(std::shared_ptr<SqliteConnection> conn);
    ~LyricsStore();
    LyricsStore(const LyricsStore&) = delete;
    LyricsStore& operator=(const LyricsStore&) = delete;

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Stores or replaces lyrics text for track @p tid, noting whether it is time-synced.
    kanariv::utils::Expected<void> set(int64_t tid, std::string_view lrcText, bool isSynced,
                                       std::string_view source);
    /// Retrieves stored lyrics for track @p tid.
    kanariv::utils::Expected<kanariv::types::Lyrics> get(int64_t tid);
    /// Removes stored lyrics for track @p tid.
    kanariv::utils::Expected<void> remove(int64_t tid);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
