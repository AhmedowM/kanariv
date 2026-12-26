#pragma once

/**
 * @file bookmark_store.hpp
 * @brief Bookmark persistence facade for kanariv::storage.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string_view>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Track bookmark repository backed by SqliteConnection.
 * @ingroup kanariv_storage
 */
class KANARIV_API BookmarkStore final {
  public:
    explicit BookmarkStore(std::shared_ptr<SqliteConnection> conn);
    ~BookmarkStore();
    BookmarkStore(const BookmarkStore&) = delete;
    BookmarkStore& operator=(const BookmarkStore&) = delete;

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Lists all bookmarks associated with track @p tid.
    kanariv::utils::Expected<std::vector<kanariv::types::Bookmark>> list(int64_t tid);
    /// Lists all bookmarks across the entire library, newest first.
    kanariv::utils::Expected<std::vector<kanariv::types::Bookmark>> listAll();
    /// Fetches a single bookmark by its numeric ID.
    kanariv::utils::Expected<kanariv::types::Bookmark> get(int64_t id);
    /// Adds a bookmark on track @p tid at position @p pos (milliseconds) with an optional note.
    kanariv::utils::Expected<void> add(int64_t tid, int64_t pos, std::string_view note = {});
    /// Deletes the bookmark with ID @p id.
    kanariv::utils::Expected<void> remove(int64_t id);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
