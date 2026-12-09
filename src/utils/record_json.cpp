#include <array>
#include <cstdint>
#include <exception>
#include <expected>
#if defined(__OPTIMIZE_SIZE__)
#define GLZ_DEFAULT_OPTIMIZATION_SIZE
#define GLZ_DISABLE_ALWAYS_INLINE
#endif
#include <glaze/json.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/math.hpp>
#include <kanariv/utils/record_json.hpp>
#include <kanariv/utils/status_format.hpp>
#include <span>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace kanariv::utils {

namespace {

std::array<uint8_t, 32> fallbackFingerprint(std::string_view path) noexcept {
    uint64_t h = 1469598103934665603ULL;
    for (char c : path) {
        h ^= static_cast<uint8_t>(c);
        h *= 1099511628211ULL;
    }
    std::array<uint8_t, 32> out{};
    for (int i = 0; i < 32; i++) {
        out[i] = static_cast<uint8_t>(h >> ((i % 8) * 8));
        h = h * 6364136223846793005ULL + 1;
    }
    return out;
}

void writeHex64(const std::array<uint8_t, 32>& bytes, std::array<char, 64>& out) noexcept {
    static constexpr char kHex[] = "0123456789abcdef";
    for (std::size_t i = 0; i < 32; ++i) {
        out[i * 2] = kHex[(bytes[i] >> 4) & 0xF];
        out[i * 2 + 1] = kHex[bytes[i] & 0xF];
    }
}

} // namespace

namespace detail {

struct SourceWire {
    std::string_view kind;
    std::string_view key;
    std::string_view display_name;
    bool available{};
};

struct TrackRowWire {
    int64_t id{};
    int64_t size{};
    int64_t mtime{};
    double duration{};
    double replay_gain_track{};
    double replay_gain_album{};
    uint32_t sample_rate{};
    uint32_t channels{};
    int32_t bitrate{};
    int32_t year{};
    int32_t track_num{};
    int32_t disc_num{};
    int32_t rating{};
    int64_t play_count{};
    int64_t last_played{};
    int64_t date_added{};
    int64_t last_scanned{};
    bool dirty{};
    int64_t library_id{};
    std::string_view fingerprint;
    std::string_view path;
    SourceWire source{};
    std::string_view title;
    std::string_view artist;
    std::string_view album;
    std::string_view album_artist;
    std::string_view genre;
    std::string_view cover_art_path;
};

} // namespace detail

Json trackToJson(const kanariv::types::TrackRow& t) {
    Json j;
    j["id"] = t.id;
    j["size"] = t.size;
    j["mtime"] = t.mtime;
    j["duration"] = t.duration;
    j["replay_gain_track"] = t.replayGainTrack;
    j["replay_gain_album"] = t.replayGainAlbum;
    j["sample_rate"] = t.sample_rate;
    j["channels"] = t.channels;
    j["bitrate"] = t.bitrate;
    j["year"] = t.year;
    j["track_num"] = t.track_num;
    j["disc_num"] = t.disc_num;
    j["rating"] = t.rating;
    j["play_count"] = t.play_count;
    j["last_played"] = t.last_played;
    j["date_added"] = t.date_added;
    j["last_scanned"] = t.last_scanned;
    j["dirty"] = t.dirty;
    j["library_id"] = t.library_id;
    j["fingerprint"] = toHex(t.fingerprint);
    j["path"] = t.path;
    {
        const auto source = kanariv::types::normalizedSource(t);
        Json s;
        s["kind"] = std::string(kanariv::types::sourceKindName(source.kind));
        s["key"] = source.key;
        s["display_name"] = source.display_name;
        s["available"] = source.available;
        j["source"] = std::move(s);
    }
    j["title"] = t.title;
    j["artist"] = t.artist;
    j["album"] = t.album;
    j["album_artist"] = t.album_artist;
    j["genre"] = t.genre;
    j["cover_art_path"] = t.cover_art_path;
    return j;
}

kanariv::utils::Expected<kanariv::types::TrackRow> trackFromJson(const Json& j) {
    try {
        kanariv::types::TrackRow t;
        auto getI64 = [&](const char* k, int64_t& out, int64_t def = 0) {
            if (j.contains(k) && !j[k].isNull()) {
                if (j[k].isNumber())
                    out = j[k].getOrThrow<int64_t>();
                else
                    out = def;
            } else
                out = def;
        };
        auto getInt = [&](const char* k, int& out, int def = 0) {
            int64_t v = def;
            getI64(k, v, def);
            out = static_cast<int>(v);
        };
        auto getDbl = [&](const char* k, double& out, double def = 0) {
            if (j.contains(k) && !j[k].isNull() && j[k].isNumber())
                out = j[k].getOrThrow<double>();
            else
                out = def;
        };
        auto getStr = [&](const char* k, std::string& out) {
            if (j.contains(k) && !j[k].isNull() && j[k].isString())
                out = j[k].getOrThrow<std::string>();
            else
                out.clear();
        };
        getI64("id", t.id, 0);
        getI64("size", t.size, 0);
        getI64("mtime", t.mtime, 0);
        getDbl("duration", t.duration, 0);
        getDbl("replay_gain_track", t.replayGainTrack, 0);
        getDbl("replay_gain_album", t.replayGainAlbum, 0);
        {
            int64_t v;
            getI64("sample_rate", v, 0);
            t.sample_rate = static_cast<uint32_t>(v);
        }
        {
            int64_t v;
            getI64("channels", v, 0);
            t.channels = static_cast<uint32_t>(v);
        }
        {
            int64_t v;
            getI64("bitrate", v, 0);
            t.bitrate = static_cast<int32_t>(v);
        }
        getInt("year", t.year, 0);
        getInt("track_num", t.track_num, 0);
        getInt("disc_num", t.disc_num, 0);
        getInt("rating", t.rating, 0);
        getI64("play_count", t.play_count, 0);
        getI64("last_played", t.last_played, 0);
        getI64("date_added", t.date_added, 0);
        getI64("last_scanned", t.last_scanned, 0);
        // `dirty` is written as a JSON boolean; older exports stored 0/1, so
        // accept the integer form as a fallback instead of dropping the flag.
        if (j.contains("dirty") && !j["dirty"].isNull()) {
            const Json dirty = j["dirty"];
            if (dirty.isBoolean())
                t.dirty = dirty.getOrThrow<bool>();
            else if (dirty.isNumber())
                t.dirty = dirty.getOrThrow<int64_t>() != 0;
            else
                t.dirty = false;
        } else {
            t.dirty = false;
        }
        getI64("library_id", t.library_id, kanariv::types::defaultLibraryId);
        if (t.library_id == 0)
            t.library_id = kanariv::types::defaultLibraryId;
        getStr("path", t.path);
        t.source.kind = kanariv::types::SourceKind::Path;
        t.source.key = t.path;
        t.source.display_name = t.path;
        t.source.available = true;
        if (j.contains("source") && j["source"].isObject()) {
            const Json s = j["source"];
            std::string kindName = "path";
            if (s.contains("kind") && s["kind"].isString())
                kindName = s["kind"].getOrThrow<std::string>();
            auto parsedKind = kanariv::types::sourceKindFromName(kindName);
            if (!parsedKind) {
                return std::unexpected{
                    makeError(StatusCode::Corrupt, "invalid source kind: " + kindName)};
            }
            t.source.kind = *parsedKind;
            if (s.contains("key") && s["key"].isString())
                t.source.key = s["key"].getOrThrow<std::string>();
            else
                t.source.key.clear();
            if (s.contains("display_name") && s["display_name"].isString())
                t.source.display_name = s["display_name"].getOrThrow<std::string>();
            else
                t.source.display_name.clear();
            if (s.contains("available") && s["available"].isBoolean())
                t.source.available = s["available"].getOrThrow<bool>();
            else
                t.source.available = true;
            if (t.source.kind == kanariv::types::SourceKind::Path && t.source.key.empty())
                t.source.key = t.path;
        }
        getStr("title", t.title);
        getStr("artist", t.artist);
        getStr("album", t.album);
        getStr("album_artist", t.album_artist);
        getStr("genre", t.genre);
        getStr("cover_art_path", t.cover_art_path);
        std::string fpHex;
        getStr("fingerprint", fpHex);
        if (!fpHex.empty()) {
            if (!fromHex(fpHex, t.fingerprint)) {
                t.fingerprint = fallbackFingerprint(t.path);
            }
        } else {
            t.fingerprint = fallbackFingerprint(t.path);
        }
        return t;
    } catch (const std::exception& e) {
        return std::unexpected{makeError(StatusCode::Corrupt, e.what())};
    }
}

void appendJsonString(std::string& out, std::string_view text) {
    std::string tmp;
    (void)glz::write_json(text, tmp);
    out.append(tmp);
}

void appendTracksJsonArray(std::string& out, std::span<const kanariv::types::TrackRow> tracks) {
    if (tracks.empty()) {
        out.append("[]");
        return;
    }
    std::vector<std::array<char, 64>> fps(tracks.size());
    std::vector<detail::TrackRowWire> wire;
    wire.reserve(tracks.size());
    for (std::size_t i = 0; i < tracks.size(); ++i) {
        const auto& t = tracks[i];
        writeHex64(t.fingerprint, fps[i]);
        const std::string_view srcKey =
            (t.source.kind == kanariv::types::SourceKind::Path && t.source.key.empty())
                ? std::string_view{t.path}
                : std::string_view{t.source.key};
        wire.push_back(detail::TrackRowWire{
            .id = t.id,
            .size = t.size,
            .mtime = t.mtime,
            .duration = t.duration,
            .replay_gain_track = t.replayGainTrack,
            .replay_gain_album = t.replayGainAlbum,
            .sample_rate = t.sample_rate,
            .channels = t.channels,
            .bitrate = t.bitrate,
            .year = t.year,
            .track_num = t.track_num,
            .disc_num = t.disc_num,
            .rating = t.rating,
            .play_count = t.play_count,
            .last_played = t.last_played,
            .date_added = t.date_added,
            .last_scanned = t.last_scanned,
            .dirty = t.dirty,
            .library_id = t.library_id,
            .fingerprint = std::string_view{fps[i].data(), fps[i].size()},
            .path = t.path,
            .source =
                detail::SourceWire{
                    .kind = kanariv::types::sourceKindName(t.source.kind),
                    .key = srcKey,
                    .display_name = t.source.display_name,
                    .available = t.source.available,
                },
            .title = t.title,
            .artist = t.artist,
            .album = t.album,
            .album_artist = t.album_artist,
            .genre = t.genre,
            .cover_art_path = t.cover_art_path,
        });
    }
    std::string encoded;
    encoded.reserve(tracks.size() * 448);
    (void)glz::write_json(wire, encoded);
    out.append(encoded);
}

} // namespace kanariv::utils
