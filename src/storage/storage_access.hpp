#pragma once

/**
 * @file storage_access.hpp
 * @brief Single friendship surface for `Storage`'s underlying `SqliteConnection`.
 * @ingroup kanariv_storage
 */

#include <array>
#include <cstdint>
#include <functional>
#include <kanariv/fwd.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <mutex>
#include <storage/queue.hpp>
#include <string_view>

namespace kanariv::storage {

struct KANARIV_API StorageAccess {
    static sqlite3* handle(Storage& storage) noexcept;
    static sqlite3* handleLocked(Storage& storage) noexcept;
    static std::mutex& mutex(Storage& storage) noexcept;

    static kanariv::utils::Expected<kanariv::types::TrackRow>
    findByPathLocked(Storage& storage, std::string_view path);
    static kanariv::utils::Expected<kanariv::types::TrackRow>
    findByFingerprintLocked(Storage& storage, const std::array<uint8_t, 32>& fp);
    static kanariv::utils::Expected<int64_t> insertTrackLocked(Storage& storage,
                                                               const kanariv::types::TrackRow& t);
    static kanariv::utils::Expected<void> updateTrackLocked(Storage& storage,
                                                            const kanariv::types::TrackRow& t);
    static kanariv::utils::Expected<void>
    setReplayGainLocked(Storage& storage, int64_t id, double trackGainDb, double albumGainDb);
    static kanariv::utils::Expected<void> deleteTrackLocked(Storage& storage, int64_t id);
    static kanariv::utils::Expected<void> libraryUpdateLocked(Storage& storage,
                                                              const kanariv::types::Library& l);
    static kanariv::utils::Expected<void> withTransactionLocked(Storage& storage,
                                                                const std::function<void()>& fn);
};

} // namespace kanariv::storage
