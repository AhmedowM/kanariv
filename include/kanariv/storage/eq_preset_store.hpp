#pragma once

/**
 * @file eq_preset_store.hpp
 * @brief Named equalizer preset persistence facade for kanariv::storage.
 * @ingroup kanariv_storage
 */

#include <cstdint>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::storage {

struct SqliteConnection;

/**
 * @brief Stored equalizer preset record backed by `eq_presets`.
 * @ingroup kanariv_storage
 */
struct EqPreset {
    int64_t id{0};
    std::string name;
    std::string bandsJson;
};

/**
 * @brief Equalizer preset repository backed by SqliteConnection (`eq_presets` table).
 * @ingroup kanariv_storage
 */
class KANARIV_API EqPresetStore final {
  public:
    explicit EqPresetStore(std::shared_ptr<SqliteConnection> conn);
    ~EqPresetStore();
    EqPresetStore(const EqPresetStore&) = delete;
    EqPresetStore& operator=(const EqPresetStore&) = delete;

    /// Returns true if the underlying SQLite connection is open.
    bool isOpen() const noexcept;

    /// Inserts or replaces an equalizer preset by @p name and returns its row id.
    kanariv::utils::Expected<int64_t> save(std::string_view name, std::string_view bandsJson);
    /// Retrieves a preset by @p name.
    kanariv::utils::Expected<EqPreset> get(std::string_view name);
    /// Lists all saved presets ordered by name.
    kanariv::utils::Expected<std::vector<EqPreset>> list();
    /// Removes a preset by @p name.
    kanariv::utils::Expected<void> remove(std::string_view name);

  private:
    std::shared_ptr<SqliteConnection> conn_;
};

} // namespace kanariv::storage
