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

    bool isOpen() const noexcept;

    kanariv::utils::Expected<void> set(int64_t tid, std::string_view lrcText, bool isSynced,
                                       std::string_view source);
    kanariv::utils::Expected<kanariv::types::Lyrics> get(int64_t tid);
    kanariv::utils::Expected<void> remove(int64_t tid);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
