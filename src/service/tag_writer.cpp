#include "tag_writer.hpp"

#include <cstddef>
#include <cstdint>
#include <format>
#ifdef KANARIV_ENABLE_DATABASE
#include <kanariv/storage/storage.hpp>
#endif
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/fingerprint.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/math.hpp>
#include <string>
#include <system_error>

#ifdef KANARIV_ENABLE_TAG_WRITER
extern "C" {
struct KanarivTagFields {
    const char* title;
    const char* artist;
    const char* album;
    const char* album_artist;
    const char* genre;
    int32_t year;
    int32_t track_num;
    int32_t disc_num;
};

bool kanariv_tag_can_write(const char* path);
int kanariv_tag_write(const char* path, const KanarivTagFields* fields, char* err_buf,
                      size_t err_cap);
}
#endif

namespace kanariv::service::detail {

#ifndef KANARIV_ENABLE_TAG_WRITER

bool canWriteFileTags(const std::filesystem::path&) {
    return false;
}

kanariv::utils::Expected<void> writeFileTags(const std::filesystem::path&,
                                             const kanariv::types::TrackRow&) {
    return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "file tag writing is disabled in this build"));
}

#else

namespace {

std::string utf8Path(const std::filesystem::path& p) {
    auto u8 = p.u8string();
    return std::string(reinterpret_cast<const char*>(u8.data()), u8.size());
}

} // namespace

bool canWriteFileTags(const std::filesystem::path& p) {
    const auto pathUtf8 = utf8Path(p);
    return kanariv_tag_can_write(pathUtf8.c_str());
}

kanariv::utils::Expected<void> writeFileTags(const std::filesystem::path& p,
                                             const kanariv::types::TrackRow& t) {
    const auto pathUtf8 = utf8Path(p);
    if (!kanariv_tag_can_write(pathUtf8.c_str())) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg,
            std::format("tag write not supported for this format: {}", p.extension().string())));
    }

    const KanarivTagFields fields{
        t.title.c_str(),
        t.artist.c_str(),
        t.album.c_str(),
        t.album_artist.c_str(),
        t.genre.c_str(),
        static_cast<int32_t>(t.year),
        static_cast<int32_t>(t.track_num),
        static_cast<int32_t>(t.disc_num),
    };

    char errBuf[512] = {};
    const int rc = kanariv_tag_write(pathUtf8.c_str(), &fields, errBuf, sizeof(errBuf));
    if (rc == 0) {
        return {};
    }

    const auto status = rc == 1 ? kanariv::utils::StatusCode::InvalidArg
                      : rc == 2 ? kanariv::utils::StatusCode::Io
                                : kanariv::utils::StatusCode::Internal;
    return std::unexpected(
        kanariv::utils::makeError(status, errBuf[0] != '\0' ? std::string(errBuf)
                                                           : std::string("tag write failed")));
}

#endif // KANARIV_ENABLE_TAG_WRITER

#ifdef KANARIV_ENABLE_DATABASE
kanariv::utils::Expected<kanariv::types::TrackRow>
reregisterTrackRow(kanariv::storage::TrackStore& tracks, kanariv::types::TrackRow t) {
    auto fpRes = kanariv::media::internal::computeFingerprint(t.path);
    if (!fpRes)
        return std::unexpected{fpRes.error()};
    t.fingerprint = *fpRes;
    std::error_code ec;
    if (auto sz = std::filesystem::file_size(t.path, ec); !ec)
        t.size = static_cast<int64_t>(sz);
    if (auto mt = std::filesystem::last_write_time(t.path, ec); !ec)
        t.mtime = kanariv::utils::fileTimeToUnixSeconds(mt);
    if (auto meta = kanariv::media::extractMetadata(t.path); meta) {
        if (meta->duration > 0)
            t.duration = meta->duration;
        t.sample_rate = static_cast<uint32_t>(meta->sample_rate);
        t.channels = static_cast<uint32_t>(meta->channels);
        t.bitrate = meta->bitrate;
    }
    if (auto upd = tracks.updateTrack(t); !upd)
        return std::unexpected{upd.error()};
    return t;
}
#endif

} // namespace kanariv::service::detail
