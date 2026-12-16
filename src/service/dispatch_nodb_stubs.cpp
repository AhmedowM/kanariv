/**
 * @file dispatch_nodb_stubs.cpp
 * @brief Stub handlers when KANARIV_ENABLE_DATABASE=OFF.
 * @ingroup kanariv_service
 */

#include <cstddef>
#include <expected>
#include <filesystem>
#include <kanariv/types/command.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include "service_impl.hpp"

namespace kanariv::service {

namespace {
kanariv::utils::Expected<kanariv::ipc::Result> unsupportedDb() {
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "database support is disabled in this build")};
}
} // namespace

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryScan&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryAnalyze&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibrarySearch&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryStats&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryList&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryAdd&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryRemove&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LibraryMaintenance&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Info&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::Preview&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TrackRate&) {
    return unsupportedDb();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistList&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistTracks&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistLoad&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistSave&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistCreate&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistAdd&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistRemove&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistReorder&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistDelete&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistRename&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistExport&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::PlaylistImport&) {
    return unsupportedDb();
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::HistoryList&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::HistoryClear&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkList&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkAdd&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkRemove&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::BookmarkGoto&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LyricsGet&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LyricsSet&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::LyricsRemove&) {
    return unsupportedDb();
}

kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::TagEdit&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result> Service::Impl::handle(const kanariv::ipc::TagGet&) {
    return unsupportedDb();
}
kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TagBatchEdit&) {
    return unsupportedDb();
}

std::optional<std::pair<std::vector<std::byte>, std::string>>
extractEmbeddedCoverArt(const std::filesystem::path&, kanariv::utils::Logger*) {
    return std::nullopt;
}

} // namespace kanariv::service
