#include "tag_writer.hpp"

#ifdef KANARIV_ENABLE_TAG_WRITER
#include <apefile.h>
#include <apetag.h>
#include <asfattribute.h>
#include <asffile.h>
#include <asftag.h>
#include <attachedpictureframe.h>
#include <fileref.h>
#include <flacfile.h>
#include <flacpicture.h>
#include <id3v2tag.h>
#include <mp4coverart.h>
#include <mp4file.h>
#include <mp4item.h>
#include <mp4tag.h>
#include <mpcfile.h>
#include <mpegfile.h>
#include <opusfile.h>
#include <tag.h>
#include <tbytevector.h>
#include <textidentificationframe.h>
#include <tstring.h>
#include <vorbisfile.h>
#include <wavfile.h>
#include <wavpackfile.h>
#include <xiphcomment.h>
#endif

#include <algorithm>
#include <cctype>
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

kanariv::utils::Expected<void> writeEmbeddedCoverArt(const std::filesystem::path&,
                                                     std::span<const std::byte>,
                                                     std::string_view) {
    return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "file tag writing is disabled in this build"));
}

#else

namespace {

TagLib::String toTagString(const std::string& s) {
    return TagLib::String(s, TagLib::String::UTF8);
}

void setId3v2Text(TagLib::ID3v2::Tag* t2, const char* id, const std::string& v) {
    t2->removeFrames(id);
    if (v.empty())
        return;
    auto* f = new TagLib::ID3v2::TextIdentificationFrame(id, TagLib::String::UTF8);
    f->setText(toTagString(v));
    t2->addFrame(f);
}

void setXiphText(TagLib::Ogg::XiphComment* xc, const char* key, const std::string& v) {
    xc->addField(key, toTagString(v), true);
}

void setXiphExtras(TagLib::Ogg::XiphComment* xc, const kanariv::types::TrackRow& t) {
    setXiphText(xc, "ALBUMARTIST", t.album_artist);
    setXiphText(xc, "DISCNUMBER", t.disc_num > 0 ? std::to_string(t.disc_num) : std::string{});
}

void setId3v2Extras(TagLib::ID3v2::Tag* t2, const kanariv::types::TrackRow& t) {
    setId3v2Text(t2, "TPE2", t.album_artist);
    if (t.disc_num > 0)
        setId3v2Text(t2, "TPOS", std::to_string(t.disc_num));
    else
        t2->removeFrames("TPOS");
}

void setApeExtras(TagLib::APE::Tag* ape, const kanariv::types::TrackRow& t) {
    if (t.album_artist.empty())
        ape->removeItem("Album Artist");
    else
        ape->addValue("Album Artist", toTagString(t.album_artist), true);
    if (t.disc_num > 0)
        ape->addValue("Disc", toTagString(std::to_string(t.disc_num)), true);
    else
        ape->removeItem("Disc");
}

} // namespace

bool canWriteFileTags(const std::filesystem::path& p) {
    auto ext = p.extension().string();
    std::transform(ext.begin(), ext.end(), ext.begin(),
                   [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return ext == ".mp3" || ext == ".flac" || ext == ".m4a" || ext == ".mp4" || ext == ".ogg" ||
           ext == ".oga" || ext == ".opus" || ext == ".wma" || ext == ".asf" || ext == ".wav" ||
           ext == ".aiff" || ext == ".aif" || ext == ".ape" || ext == ".mpc" || ext == ".wv";
}

kanariv::utils::Expected<void> writeFileTags(const std::filesystem::path& p,
                                             const kanariv::types::TrackRow& t) {
    if (!canWriteFileTags(p)) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg,
            std::format("tag write not supported for this format: {}", p.extension().string())));
    }
    TagLib::FileRef f(p.c_str());
    if (f.isNull() || !f.file() || !f.tag()) {
        return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                         "taglib cannot open file for tag write"));
    }
    auto* tag = f.tag();
    tag->setTitle(toTagString(t.title));
    tag->setArtist(toTagString(t.artist));
    tag->setAlbum(toTagString(t.album));
    tag->setGenre(toTagString(t.genre));
    tag->setYear(t.year < 0 ? 0 : static_cast<unsigned int>(t.year));
    tag->setTrack(t.track_num < 0 ? 0 : static_cast<unsigned int>(t.track_num));

    auto* file = f.file();
    bool id3v2Done = false;
    if (auto* mpeg = dynamic_cast<TagLib::MPEG::File*>(file)) {
        if (auto* t2 = mpeg->ID3v2Tag(true)) {
            setId3v2Extras(t2, t);
            id3v2Done = true;
        }
    } else if (auto* wav = dynamic_cast<TagLib::RIFF::WAV::File*>(file)) {
        if (auto* t2 = wav->ID3v2Tag()) {
            setId3v2Extras(t2, t);
            id3v2Done = true;
        }
    } else if (auto* flac = dynamic_cast<TagLib::FLAC::File*>(file)) {
        if (auto* xc = flac->xiphComment(true))
            setXiphExtras(xc, t);
    } else if (auto* vf = dynamic_cast<TagLib::Ogg::Vorbis::File*>(file)) {
        if (auto* xc = vf->tag())
            setXiphExtras(xc, t);
    } else if (auto* of = dynamic_cast<TagLib::Ogg::Opus::File*>(file)) {
        if (auto* xc = of->tag())
            setXiphExtras(xc, t);
    } else if (auto* apef = dynamic_cast<TagLib::APE::File*>(file)) {
        if (auto* ape = apef->APETag(true))
            setApeExtras(ape, t);
    } else if (auto* mpc = dynamic_cast<TagLib::MPC::File*>(file)) {
        if (auto* ape = mpc->APETag(true))
            setApeExtras(ape, t);
    } else if (auto* wv = dynamic_cast<TagLib::WavPack::File*>(file)) {
        if (auto* ape = wv->APETag(true))
            setApeExtras(ape, t);
    }
    if (!id3v2Done) {
        if (auto* t2 = dynamic_cast<TagLib::ID3v2::Tag*>(tag))
            setId3v2Extras(t2, t);
    }
    if (auto* m4 = dynamic_cast<TagLib::MP4::Tag*>(tag)) {
        if (t.album_artist.empty())
            m4->removeItem("aART");
        else {
            TagLib::StringList sl;
            sl.append(toTagString(t.album_artist));
            m4->setItem("aART", TagLib::MP4::Item(sl));
        }
        if (t.disc_num > 0)
            m4->setItem("disk", TagLib::MP4::Item(t.disc_num, 0));
        else
            m4->removeItem("disk");
    } else if (auto* asf = dynamic_cast<TagLib::ASF::Tag*>(tag)) {
        if (t.album_artist.empty())
            asf->removeItem("WM/AlbumArtist");
        else
            asf->setAttribute("WM/AlbumArtist",
                              TagLib::ASF::Attribute(toTagString(t.album_artist)));
        if (t.disc_num > 0)
            asf->setAttribute("WM/PartOfSet",
                              TagLib::ASF::Attribute(toTagString(std::to_string(t.disc_num))));
        else
            asf->removeItem("WM/PartOfSet");
    }
    if (!f.save()) {
        return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                         "taglib failed to save file tags"));
    }
    return {};
}

kanariv::utils::Expected<void> writeEmbeddedCoverArt(const std::filesystem::path& p,
                                                     std::span<const std::byte> imageBytes,
                                                     std::string_view mimeType) {
    if (!canWriteFileTags(p)) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::InvalidArg,
            std::format("cover art write not supported for this format: {}",
                        p.extension().string())));
    }
    TagLib::FileRef f(p.c_str());
    if (f.isNull() || !f.file()) {
        return std::unexpected(kanariv::utils::makeError(kanariv::utils::StatusCode::Io,
                                                         "taglib cannot open file for cover write"));
    }
    const std::string mime = mimeType.empty() ? std::string{"image/jpeg"} : std::string{mimeType};
    TagLib::ByteVector bv;
    if (!imageBytes.empty()) {
        bv = TagLib::ByteVector(reinterpret_cast<const char*>(imageBytes.data()),
                                static_cast<unsigned int>(imageBytes.size()));
    }

    auto setId3v2Cover = [&](TagLib::ID3v2::Tag* t2) {
        if (!t2)
            return false;
        t2->removeFrames("APIC");
        if (!bv.isEmpty()) {
            auto* frame = new TagLib::ID3v2::AttachedPictureFrame();
            frame->setType(TagLib::ID3v2::AttachedPictureFrame::FrontCover);
            frame->setMimeType(toTagString(mime));
            frame->setDescription("Cover");
            frame->setPicture(bv);
            t2->addFrame(frame);
        }
        return true;
    };

    auto makeFlacPicture = [&]() {
        auto* pic = new TagLib::FLAC::Picture();
        pic->setType(TagLib::FLAC::Picture::FrontCover);
        pic->setMimeType(toTagString(mime));
        pic->setDescription("Cover");
        pic->setData(bv);
        return pic;
    };

    auto* file = f.file();
    bool handled = false;
    if (auto* mpeg = dynamic_cast<TagLib::MPEG::File*>(file)) {
        handled = setId3v2Cover(mpeg->ID3v2Tag(true));
    } else if (auto* wav = dynamic_cast<TagLib::RIFF::WAV::File*>(file)) {
        handled = setId3v2Cover(wav->ID3v2Tag());
    } else if (auto* flac = dynamic_cast<TagLib::FLAC::File*>(file)) {
        flac->removePictures();
        if (!bv.isEmpty())
            flac->addPicture(makeFlacPicture());
        handled = true;
    } else if (auto* mp4 = dynamic_cast<TagLib::MP4::File*>(file)) {
        if (auto* m4 = mp4->tag()) {
            if (bv.isEmpty()) {
                m4->removeItem("covr");
            } else {
                const auto fmt = (mime == "image/png") ? TagLib::MP4::CoverArt::PNG
                                                       : TagLib::MP4::CoverArt::JPEG;
                TagLib::MP4::CoverArtList list;
                list.append(TagLib::MP4::CoverArt(fmt, bv));
                m4->setItem("covr", TagLib::MP4::Item(list));
            }
            handled = true;
        }
    } else if (auto* vf = dynamic_cast<TagLib::Ogg::Vorbis::File*>(file)) {
        if (auto* xc = vf->tag()) {
            xc->removeAllPictures();
            if (!bv.isEmpty())
                xc->addPicture(makeFlacPicture());
            handled = true;
        }
    } else if (auto* of = dynamic_cast<TagLib::Ogg::Opus::File*>(file)) {
        if (auto* xc = of->tag()) {
            xc->removeAllPictures();
            if (!bv.isEmpty())
                xc->addPicture(makeFlacPicture());
            handled = true;
        }
    }

    if (!handled) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::Unsupported,
            std::format("embedded cover art write not supported for {}", p.extension().string())));
    }
    if (!f.save()) {
        return std::unexpected(kanariv::utils::makeError(
            kanariv::utils::StatusCode::Io, "taglib failed to save embedded cover art"));
    }
    return {};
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
