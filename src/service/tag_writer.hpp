/**
 * @file tag_writer.hpp
 * @brief Audio file tag writing via TagLib (service-local).
 * @details Full-state writer: persists all eight editable tag fields of a
 * track row into the audio file. The service merges the edited field into
 * the row first, writes the file, then re-registers (rescan) so the DB row
 * always mirrors file bytes. Formats outside the writable set report
 * InvalidArg and leave both file and DB untouched.
 */
#pragma once

#include <cstddef>
#include <filesystem>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/status_format.hpp>
#include <span>
#include <string_view>

namespace kanariv::storage {
class TrackStore;
}

namespace kanariv::service::detail {

/**
 * @brief Reports whether TagLib can write tags for a path.
 * @param p Audio file path (extension check, case-insensitive).
 */
bool canWriteFileTags(const std::filesystem::path& p);

/**
 * @brief Writes a track row's tag fields into its audio file.
 * @param p Audio file path.
 * @param t TrackRow row carrying the desired tag state (id/path ignored).
 * @return Success or Error (InvalidArg for unsupported formats, Io for
 * TagLib open/save failures).
 */
kanariv::utils::Expected<void> writeFileTags(const std::filesystem::path& p,
                                             const kanariv::types::TrackRow& t);

/**
 * @brief Embeds or removes front-cover artwork in an audio file via TagLib.
 * @param p Audio file path (MP3, WAV, FLAC, M4A/MP4, OGG/Vorbis, Opus).
 * @param imageBytes Raw image bytes (empty clears the embedded front cover).
 * @param mimeType MIME type (e.g. "image/jpeg", "image/png").
 */
kanariv::utils::Expected<void> writeEmbeddedCoverArt(const std::filesystem::path& p,
                                                     std::span<const std::byte> imageBytes,
                                                     std::string_view mimeType);

/**
 * @brief Re-registers a track row after its file was tag-edited.
 * @param tracks TrackRow store.
 * @param t Row carrying the merged tag fields, path, and id.
 * @return Updated row or Error.
 * @details Tag fields stay as merged (what was written); fingerprint, size,
 * mtime, and audio technicals refresh from the new bytes. The id is stable:
 * lookup is path-keyed, never fingerprint-keyed (the fingerprint changed).
 */
kanariv::utils::Expected<kanariv::types::TrackRow>
reregisterTrackRow(kanariv::storage::TrackStore& tracks, kanariv::types::TrackRow t);

} // namespace kanariv::service::detail
