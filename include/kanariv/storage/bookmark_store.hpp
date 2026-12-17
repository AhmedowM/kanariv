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

    bool isOpen() const noexcept;

    kanariv::utils::Expected<std::vector<kanariv::types::Bookmark>> list(int64_t tid);
    kanariv::utils::Expected<kanariv::types::Bookmark> get(int64_t id);
    kanariv::utils::Expected<void> add(int64_t tid, int64_t pos, std::string_view note = {});
    kanariv::utils::Expected<void> remove(int64_t id);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
