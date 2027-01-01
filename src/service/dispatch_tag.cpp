/**
 * @file dispatch_tag.cpp
 * @brief Tag read/write commands and embedded cover-art extraction.
 * @ingroup kanariv_service
 */

#ifdef KANARIV_ENABLE_TAG_WRITER
#include <attachedpictureframe.h>
#include <fileref.h>
#include <flacfile.h>
#include <flacpicture.h>
#include <id3v2tag.h>
#include <mp4coverart.h>
#include <mp4file.h>
#include <mp4item.h>
#include <mp4tag.h>
#include <mpegfile.h>
#include <opusfile.h>
#include <tstring.h>
#include <vorbisfile.h>
#include <xiphcomment.h>
#endif

#include <array>
#include <cstddef>
#include <cstring>
#include <engine/engine_access.hpp>
#include <exception>
#include <expected>
#include <filesystem>
#include <format>
#include <fstream>
#include <iterator>
#include <kanariv/fwd.hpp>
#include <kanariv/service/service.hpp>
#include <kanariv/storage/storage.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/types/storage.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/utils/base64.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/log.hpp>
#include <kanariv/utils/status_format.hpp>
#include <optional>
#include <span>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <utils/path_utf8.hpp>
#include <vector>

#include "service_impl.hpp"
#include "tag_writer.hpp"

namespace kanariv::service {

using kanariv::engine::detail::EngineAccess;
using namespace kanariv::ipc;

std::optional<std::pair<std::vector<std::byte>, std::string>>
extractEmbeddedCoverArt(const std::filesystem::path& path, kanariv::utils::Logger* logger) {
#ifndef KANARIV_ENABLE_TAG_WRITER
    (void)path;
    (void)logger;
    return std::nullopt;
#else
    std::string pathStr;
    try {
        pathStr = kanariv::utils::detail::pathToUtf8(path);
    } catch (...) {
        return std::nullopt;
    }

    TagLib::FileRef file(pathStr.c_str());
    if (!file.file()) {
        if (logger)
            logger->debug("cover art: cannot open file {}", pathStr);
        return std::nullopt;
    }
    if (logger)
        logger->debug("cover art: file opened: {}", pathStr);

    auto copyBytes = [](const TagLib::ByteVector& bv) {
        std::vector<std::byte> out;
        out.reserve(bv.size());
        for (auto b : bv)
            out.push_back(static_cast<std::byte>(b));
        return out;
    };

    TagLib::ID3v2::Tag id3v2(file.file(), 0);
    if (logger)
        logger->debug("cover art: ID3v2 tag read, {} APIC frames", id3v2.frameList("APIC").size());
    for (auto* f : id3v2.frameList("APIC")) {
        auto* apic = dynamic_cast<TagLib::ID3v2::AttachedPictureFrame*>(f);
        if (!apic || apic->type() != TagLib::ID3v2::AttachedPictureFrame::FrontCover)
            continue;
        auto mime = apic->mimeType().to8Bit(true);
        std::string mimeStr(mime.data(), mime.size());
        if (mimeStr.empty())
            mimeStr = "image/jpeg";
        if (logger)
            logger->debug("cover art: found ID3v2 APIC front cover, {} bytes",
                          apic->picture().size());
        return std::make_pair(copyBytes(apic->picture()), mimeStr);
    }
    if (logger)
        logger->debug("cover art: no ID3v2 APIC front cover frame found");

    if (auto* flac = dynamic_cast<TagLib::FLAC::File*>(file.file())) {
        auto pics = flac->pictureList();
        if (logger)
            logger->debug("cover art: FLAC file, {} pictures", pics.size());
        for (const auto* pic : pics) {
            if (pic->type() == TagLib::FLAC::Picture::FrontCover) {
                std::string mimeStr(pic->mimeType().to8Bit(true).data());
                if (mimeStr.empty())
                    mimeStr = "image/png";
                if (logger)
                    logger->debug("cover art: found FLAC front cover picture, {} bytes",
                                  pic->data().size());
                return std::make_pair(copyBytes(pic->data()), mimeStr);
            }
        }
    }

    if (auto* mp4 = dynamic_cast<TagLib::MP4::File*>(file.file())) {
        if (auto* m4 = mp4->tag(); m4 && m4->contains("covr")) {
            auto covers = m4->item("covr").toCoverArtList();
            if (!covers.isEmpty()) {
                const auto& c = covers.front();
                const std::string mimeStr = (c.format() == TagLib::MP4::CoverArt::PNG)
                                                ? "image/png"
                                                : "image/jpeg";
                return std::make_pair(copyBytes(c.data()), mimeStr);
            }
        }
    }

    auto tryXiphPictures = [&](TagLib::Ogg::XiphComment* xc)
        -> std::optional<std::pair<std::vector<std::byte>, std::string>> {
        if (!xc)
            return std::nullopt;
        auto pics = xc->pictureList();
        for (const auto* pic : pics) {
            if (pic->type() == TagLib::FLAC::Picture::FrontCover || pics.size() == 1) {
                std::string mimeStr(pic->mimeType().to8Bit(true));
                if (mimeStr.empty())
                    mimeStr = "image/jpeg";
                return std::make_pair(copyBytes(pic->data()), mimeStr);
            }
        }
        return std::nullopt;
    };
    if (auto* vf = dynamic_cast<TagLib::Ogg::Vorbis::File*>(file.file())) {
        if (auto got = tryXiphPictures(vf->tag()))
            return got;
    } else if (auto* of = dynamic_cast<TagLib::Ogg::Opus::File*>(file.file())) {
        if (auto got = tryXiphPictures(of->tag()))
            return got;
    }

    if (logger)
        logger->debug("cover art: no cover art found in file {}",
                      kanariv::utils::detail::pathToUtf8(path));
    return std::nullopt;
#endif // KANARIV_ENABLE_TAG_WRITER
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TagEdit& cmd) {
    if (cmd.id == 0)
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "tag edit: invalid id")};
    static const std::array<std::string_view, 8> allowed{
        "title", "artist", "album", "album_artist", "genre", "year", "track_number", "disc_number"};
    bool ok = false;
    for (auto a : allowed)
        if (a == cmd.field) {
            ok = true;
            break;
        }
    if (!ok)
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, std::format("invalid field: {}", cmd.field))};
    auto trRes =
        static_cast<kanariv::storage::Storage*>(storage_.database.get())->tracks().getTrack(cmd.id);
    if (!trRes)
        return std::unexpected{trRes.error()};
    kanariv::types::TrackRow t = std::move(*trRes);
    if (cmd.field == "title")
        t.title = cmd.value;
    else if (cmd.field == "artist")
        t.artist = cmd.value;
    else if (cmd.field == "album")
        t.album = cmd.value;
    else if (cmd.field == "album_artist")
        t.album_artist = cmd.value;
    else if (cmd.field == "genre")
        t.genre = cmd.value;
    else if (cmd.field == "year") {
        try {
            size_t pos = 0;
            int v = std::stoi(cmd.value, &pos);
            if (pos != cmd.value.size())
                throw std::invalid_argument("extra");
            t.year = v;
        } catch (...) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                          std::format("invalid year: {}", cmd.value))};
        }
    } else if (cmd.field == "track_number") {
        try {
            size_t pos = 0;
            int v = std::stoi(cmd.value, &pos);
            if (pos != cmd.value.size())
                throw std::invalid_argument("extra");
            t.track_num = v;
        } catch (...) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                          std::format("invalid track_number: {}", cmd.value))};
        }
    } else if (cmd.field == "disc_number") {
        try {
            size_t pos = 0;
            int v = std::stoi(cmd.value, &pos);
            if (pos != cmd.value.size())
                throw std::invalid_argument("extra");
            t.disc_num = v;
        } catch (...) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                          std::format("invalid disc_number: {}", cmd.value))};
        }
    }
    // File-first-then-rescan: the audio file is the source of truth, so the
    // DB row can never diverge from it silently.
    if (!detail::canWriteFileTags(t.path)) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg,
            std::format("tag write not supported for this format: {}",
                        kanariv::utils::detail::pathToUtf8(
                            kanariv::utils::detail::pathFromUtf8(t.path).extension())))};
    }
    // A loaded (playing or paused) track holds the file open through the
    // decoder: suspend to release the handles, write + re-register, reopen.
    auto& eng = *engine_;
    bool loaded = (eng.playbackState() == kanariv::types::PlaybackState::Playing ||
                   eng.playbackState() == kanariv::types::PlaybackState::Paused) &&
                  eng.currentTrack().id() == t.id;
    double resumePos = 0.0;
    bool wasPaused = false;
    if (loaded) {
        resumePos = eng.currentTrack().positionSeconds();
        wasPaused = (eng.playbackState() == kanariv::types::PlaybackState::Paused);
        if (auto s = EngineAccess::suspendCurrentTrack(eng); !s)
            return std::unexpected{s.error()};
    }
    auto wr = detail::writeFileTags(t.path, t);
    if (!wr) {
        // Reopen either way so playback is never left suspended; the DB row
        // is untouched and still matches the (unmodified) file.
        if (logger_)
            logger_->warn("tag write failed file={} field={} err={}", t.path, cmd.field,
                          wr.error().message);
        if (loaded)
            (void)EngineAccess::resumeAfterTagWrite(eng, t, resumePos, wasPaused);
        return std::unexpected{wr.error()};
    }
    auto reg = detail::reregisterTrackRow(
        static_cast<kanariv::storage::Storage*>(storage_.database.get())->tracks(), t);
    if (!reg) {
        if (loaded)
            (void)EngineAccess::resumeAfterTagWrite(eng, t, resumePos, wasPaused);
        return std::unexpected{reg.error()};
    }
    if (loaded) {
        if (auto r = EngineAccess::resumeAfterTagWrite(eng, *reg, resumePos, wasPaused); !r)
            return std::unexpected{r.error()};
    }
    if (logger_)
        logger_->info("tag edit id={} field={} file={} suspended={}", cmd.id, cmd.field, t.path,
                      loaded);
    return Result{Empty{}};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TagBatchEdit& cmd) {
    static const std::array<std::string_view, 8> allowed{
        "title", "artist", "album", "album_artist", "genre", "year", "track_number", "disc_number"};

    TagBatchEditResult out{};
    for (const auto& entry : cmd.entries) {
        TagBatchEditEntryResult er{};
        er.field = entry.field;
        if (entry.path.has_value())
            er.path = *entry.path;

        // Resolve track id.
        int64_t id = 0;
        if (entry.id.has_value()) {
            id = *entry.id;
            er.id = id;
        } else if (entry.path.has_value()) {
            auto fpRes = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                             ->tracks()
                             .findByPath(*entry.path);
            if (!fpRes) {
                er.ok = false;
                er.error = std::format("track not found for path '{}'", *entry.path);
                out.results.push_back(std::move(er));
                ++out.failed;
                continue;
            }
            id = fpRes->id;
            er.id = id;
        } else {
            er.ok = false;
            er.error = "no id or path specified";
            out.results.push_back(std::move(er));
            ++out.failed;
            continue;
        }

        // Validate field.
        bool ok = false;
        for (auto a : allowed)
            if (a == entry.field) {
                ok = true;
                break;
            }
        if (!ok) {
            er.ok = false;
            er.error = std::format("invalid field: {}", entry.field);
            out.results.push_back(std::move(er));
            ++out.failed;
            continue;
        }

        if (cmd.dry_run) {
            er.ok = true;
            out.results.push_back(std::move(er));
            ++out.succeeded;
            continue;
        }

        // Fetch the track row, merge the field, write file tags, re-register.
        auto trRes =
            static_cast<kanariv::storage::Storage*>(storage_.database.get())->tracks().getTrack(id);
        if (!trRes) {
            er.ok = false;
            er.error = trRes.error().message;
            out.results.push_back(std::move(er));
            ++out.failed;
            continue;
        }
        kanariv::types::TrackRow t = std::move(*trRes);
        if (entry.field == "title")
            t.title = entry.value;
        else if (entry.field == "artist")
            t.artist = entry.value;
        else if (entry.field == "album")
            t.album = entry.value;
        else if (entry.field == "album_artist")
            t.album_artist = entry.value;
        else if (entry.field == "genre")
            t.genre = entry.value;
        else if (entry.field == "year") {
            try {
                size_t pos = 0;
                int v = std::stoi(entry.value, &pos);
                if (pos != entry.value.size())
                    throw std::invalid_argument("extra");
                t.year = v;
            } catch (...) {
                er.ok = false;
                er.error = std::format("invalid year: {}", entry.value);
                out.results.push_back(std::move(er));
                ++out.failed;
                continue;
            }
        } else if (entry.field == "track_number") {
            try {
                size_t pos = 0;
                int v = std::stoi(entry.value, &pos);
                if (pos != entry.value.size())
                    throw std::invalid_argument("extra");
                t.track_num = v;
            } catch (...) {
                er.ok = false;
                er.error = std::format("invalid track_number: {}", entry.value);
                out.results.push_back(std::move(er));
                ++out.failed;
                continue;
            }
        } else if (entry.field == "disc_number") {
            try {
                size_t pos = 0;
                int v = std::stoi(entry.value, &pos);
                if (pos != entry.value.size())
                    throw std::invalid_argument("extra");
                t.disc_num = v;
            } catch (...) {
                er.ok = false;
                er.error = std::format("invalid disc_number: {}", entry.value);
                out.results.push_back(std::move(er));
                ++out.failed;
                continue;
            }
        }

        if (!detail::canWriteFileTags(t.path)) {
            er.ok = false;
            er.error = std::format("tag write not supported for this format: {}", t.path);
            out.results.push_back(std::move(er));
            ++out.failed;
            continue;
        }

        auto& eng = *engine_;
        bool loaded = (eng.playbackState() == kanariv::types::PlaybackState::Playing ||
                       eng.playbackState() == kanariv::types::PlaybackState::Paused) &&
                      eng.currentTrack().id() == t.id;
        double resumePos = 0.0;
        bool wasPaused = false;
        if (loaded) {
            resumePos = eng.currentTrack().positionSeconds();
            wasPaused = (eng.playbackState() == kanariv::types::PlaybackState::Paused);
            if (auto s = EngineAccess::suspendCurrentTrack(eng); !s) {
                er.ok = false;
                er.error = s.error().message;
                out.results.push_back(std::move(er));
                ++out.failed;
                continue;
            }
        }
        auto wr = detail::writeFileTags(t.path, t);
        if (!wr) {
            if (loaded)
                (void)EngineAccess::resumeAfterTagWrite(eng, t, resumePos, wasPaused);
            er.ok = false;
            er.error = wr.error().message;
            out.results.push_back(std::move(er));
            ++out.failed;
            continue;
        }
        auto reg = detail::reregisterTrackRow(
            static_cast<kanariv::storage::Storage*>(storage_.database.get())->tracks(), t);
        if (!reg) {
            if (loaded)
                (void)EngineAccess::resumeAfterTagWrite(eng, t, resumePos, wasPaused);
            er.ok = false;
            er.error = reg.error().message;
            out.results.push_back(std::move(er));
            ++out.failed;
            continue;
        }
        if (loaded) {
            if (auto r = EngineAccess::resumeAfterTagWrite(eng, *reg, resumePos, wasPaused); !r) {
                er.ok = false;
                er.error = r.error().message;
                out.results.push_back(std::move(er));
                ++out.failed;
                continue;
            }
        }
        er.ok = true;
        er.id = reg->id;
        out.results.push_back(std::move(er));
        ++out.succeeded;
    }
    return Result{std::move(out)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TagGet& cmd) {
    int64_t trackId = 0;
    if (cmd.id.has_value()) {
        trackId = *cmd.id;
    } else if (cmd.path.has_value()) {
        // Resolve path to track id.
        auto tr = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                      ->tracks()
                      .findByPath(*cmd.path);
        if (!tr)
            return std::unexpected{tr.error()};
        trackId = tr->id;
    } else {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "tag get: id or path required")};
    }
    auto tr = static_cast<kanariv::storage::Storage*>(storage_.database.get())
                  ->tracks()
                  .getTrack(trackId);
    if (!tr) {
        if (tr.error().message.empty())
            return std::unexpected{kanariv::utils::makeError(
                tr.error().code, std::format("track not found: {}", trackId))};
        return std::unexpected{tr.error()};
    }
    kanariv::ipc::SingleTrack st{std::move(*tr)};
    if (cmd.cover) {
        // Cover art: prefer the stored cover_art_path file, then fall back to
        // embedded cover art (APIC / FLAC picture / MP4 cover art / etc.)
        // extracted from the audio file itself.
        if (!st.track.cover_art_path.empty()) {
            std::ifstream ifs(st.track.cover_art_path, std::ios::binary | std::ios::ate);
            if (ifs) {
                const auto sz = ifs.tellg();
                if (sz > 0) {
                    ifs.seekg(0, std::ios::beg);
                    std::vector<std::byte> data(static_cast<std::size_t>(sz));
                    if (ifs.read(reinterpret_cast<char*>(data.data()), sz)) {
                        st.cover_mime =
                            kanariv::utils::Base64::mimeTypeFromPath(st.track.cover_art_path);
                        if (cmd.binary) {
                            st.cover_bytes = std::move(data);
                        } else {
                            st.cover_data = kanariv::utils::Base64::encode(
                                std::span<const std::byte>(data.data(), data.size()));
                        }
                    }
                }
            }
        }
        if (st.cover_data.empty() && st.cover_bytes.empty() && !st.track.path.empty()) {
            auto embedded = extractEmbeddedCoverArt(st.track.path, logger_.get());
            if (embedded) {
                st.cover_mime = embedded->second;
                if (cmd.binary) {
                    st.cover_bytes = std::move(embedded->first);
                } else {
                    st.cover_data = kanariv::utils::Base64::encode(
                        std::span<const std::byte>(embedded->first.data(), embedded->first.size()));
                }
            }
        }
        if (st.cover_data.empty() && st.cover_bytes.empty())
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::NotFound,
                std::format("tag get: no cover art for track {}", trackId))};
    }
    return Result{std::move(st)};
}

kanariv::utils::Expected<kanariv::ipc::Result>
Service::Impl::handle(const kanariv::ipc::TagSetCover& cmd) {
    auto* db = static_cast<kanariv::storage::Storage*>(storage_.database.get());
    std::optional<kanariv::types::TrackRow> trOpt;
    if (cmd.id.has_value() && *cmd.id > 0) {
        auto r = db->tracks().getTrack(*cmd.id);
        if (!r)
            return std::unexpected{r.error()};
        trOpt = std::move(*r);
    } else if (cmd.path.has_value() && !cmd.path->empty()) {
        auto r = db->tracks().findByPath(*cmd.path);
        if (!r)
            return std::unexpected{r.error()};
        trOpt = std::move(*r);
    } else if (engine_ && engine_->currentTrack().id() != 0) {
        auto r = db->tracks().getTrack(engine_->currentTrack().id());
        if (!r)
            return std::unexpected{r.error()};
        trOpt = std::move(*r);
    } else {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg, "tag set cover: specify id or path")};
    }

    kanariv::types::TrackRow t = std::move(*trOpt);
    if (!detail::canWriteFileTags(t.path)) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg,
            std::format("cover write not supported for this format: {}",
                        kanariv::utils::detail::pathToUtf8(
                            kanariv::utils::detail::pathFromUtf8(t.path).extension())))};
    }

    std::vector<std::byte> imgBytes;
    std::string mime = "image/jpeg";
    if (!cmd.image_path.empty()) {
        const auto imgPath = kanariv::utils::detail::pathFromUtf8(cmd.image_path);
        std::ifstream ifs(imgPath, std::ios::binary | std::ios::ate);
        if (!ifs) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::NotFound,
                std::format("cover image not found: {}", cmd.image_path))};
        }
        const auto sz = ifs.tellg();
        if (sz <= 0 || sz > 24 * 1024 * 1024) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::InvalidArg,
                "cover image must be between 1 byte and 24 MiB")};
        }
        ifs.seekg(0, std::ios::beg);
        imgBytes.resize(static_cast<std::size_t>(sz));
        if (!ifs.read(reinterpret_cast<char*>(imgBytes.data()), sz)) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::Io, "failed reading cover image file")};
        }
        // Detect MIME from file header magic bytes, falling back to extension.
        if (imgBytes.size() >= 8 &&
            static_cast<unsigned char>(imgBytes[0]) == 0x89 &&
            static_cast<unsigned char>(imgBytes[1]) == 0x50 &&
            static_cast<unsigned char>(imgBytes[2]) == 0x4E &&
            static_cast<unsigned char>(imgBytes[3]) == 0x47) {
            mime = "image/png";
        } else if (imgBytes.size() >= 3 &&
                   static_cast<unsigned char>(imgBytes[0]) == 0xFF &&
                   static_cast<unsigned char>(imgBytes[1]) == 0xD8 &&
                   static_cast<unsigned char>(imgBytes[2]) == 0xFF) {
            mime = "image/jpeg";
        } else {
            mime = kanariv::utils::Base64::mimeTypeFromPath(cmd.image_path);
        }
    }

    auto& eng = *engine_;
    const bool loaded = (eng.playbackState() == kanariv::types::PlaybackState::Playing ||
                         eng.playbackState() == kanariv::types::PlaybackState::Paused) &&
                        eng.currentTrack().id() == t.id;
    double resumePos = 0.0;
    bool wasPaused = false;
    if (loaded) {
        resumePos = eng.currentTrack().positionSeconds();
        wasPaused = (eng.playbackState() == kanariv::types::PlaybackState::Paused);
        if (auto s = EngineAccess::suspendCurrentTrack(eng); !s)
            return std::unexpected{s.error()};
    }

    auto wr = detail::writeEmbeddedCoverArt(kanariv::utils::detail::pathFromUtf8(t.path),
                                            imgBytes, mime);
    if (!wr) {
        if (loaded)
            (void)EngineAccess::resumeAfterTagWrite(eng, t, resumePos, wasPaused);
        return std::unexpected{wr.error()};
    }

    // Clear external cover_art_path override so embedded artwork takes precedence.
    t.cover_art_path.clear();
    auto reg = detail::reregisterTrackRow(db->tracks(), t);
    if (!reg) {
        if (loaded)
            (void)EngineAccess::resumeAfterTagWrite(eng, t, resumePos, wasPaused);
        return std::unexpected{reg.error()};
    }
    if (loaded) {
        if (auto r = EngineAccess::resumeAfterTagWrite(eng, *reg, resumePos, wasPaused); !r)
            return std::unexpected{r.error()};
    }
    noteStateChanged();
    requestMediaSessionRefresh();
    if (logger_)
        logger_->info("tag set cover id={} bytes={} mime={}", t.id, imgBytes.size(), mime);
    return Result{Empty{}};
}
} // namespace kanariv::service
