#pragma once

#include <expected>
#include <filesystem>
#include <kanariv/storage/storage.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <string_view>
#include <utility>

namespace kanariv::test_helpers {

inline kanariv::utils::Expected<std::unique_ptr<kanariv::engine::Engine>>
openEngineWithDatabase(std::string_view path, const kanariv::engine::EngineConfig& config) {
    auto Storage = kanariv::storage::Storage::open(path);
    if (!Storage)
        return std::unexpected(Storage.error());

    auto engine = kanariv::engine::Engine::create(config);
    if (!engine)
        return std::unexpected(engine.error());

    auto instance = std::move(engine.value());
    std::shared_ptr<kanariv::storage::Storage> sharedDatabase(std::move(Storage.value()));
    if (auto attached =
            instance->attachStorage(kanariv::storage::makeStorage(std::move(sharedDatabase)));
        !attached)
        return std::unexpected(attached.error());
    return instance;
}
inline kanariv::utils::Expected<std::unique_ptr<kanariv::service::Service>>
openServiceWithDatabase(std::string_view path, const kanariv::service::ServiceConfig& config) {
    auto Storage = kanariv::storage::Storage::open(path);
    if (!Storage)
        return std::unexpected(Storage.error());

    return kanariv::service::Service::create(config,
                                             kanariv::storage::makeStorage(std::move(Storage.value())));
}

} // namespace kanariv::test_helpers
