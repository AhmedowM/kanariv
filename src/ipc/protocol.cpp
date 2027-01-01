#include <array>
#include <bit>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <expected>
#include <format>
#include <glaze/json.hpp>
#include <ipc/protocol_internal.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/types/command.hpp>
#include <kanariv/ipc/protocol.hpp>
#include <kanariv/types/result.hpp>
#include <kanariv/types/format.hpp>
#include <kanariv/types/record.hpp>
#include <kanariv/types/wire.hpp>
#include <kanariv/utils/error.hpp>
#include <kanariv/utils/json.hpp>
#include <kanariv/utils/record_json.hpp>
#include <kanariv/utils/status_format.hpp>
#include <optional>
#include <string>
#include <string_view>
#include <type_traits>
#include <utility>
#include <variant>
#include <vector>

namespace kanariv::ipc {

namespace detail {

struct WireReqEnvelope {
    std::optional<uint32_t> id;
    glz::raw_json cmd;
};

struct WireCmdType {
    std::string_view type;
};

struct WireStatusWait {
    int timeout_ms{5000};
    bool subscribe{false};
};

struct WireSpectrumReq {
    std::optional<uint16_t> bands;
    std::optional<std::string> backend;
    bool binary{false};
};

struct WireVisualizerFrameReq {
    std::optional<uint16_t> bands;
    std::optional<std::string> backend;
    std::optional<std::string> reactivity;
    bool binary{false};
};

struct WireSeek {
    double seconds{0.0};
};

struct WireSeekBy {
    double delta{0.0};
};

struct WireVolumeSet {
    std::optional<float> level;
    std::optional<bool> mute;
    std::optional<int> deltaPct;
};

struct WireQueueList {
    std::string order{"playback"};
    std::optional<int64_t> qid;
};

struct WireLibrarySearch {
    std::string query;
    std::optional<int> limit;
};

struct WireTagGet {
    std::optional<int64_t> id;
    std::optional<std::string> path;
    bool cover{false};
    bool binary{false};
};

constexpr glz::opts kFastOpts{.error_on_unknown_keys = false};

template <typename T>
bool parseFast(std::string_view sv, T& out) noexcept {
    return !glz::read<kFastOpts>(out, sv);
}

struct WireStatusReply {
    std::string_view type{"Status"};
    std::string state;
    int state_value{0};
    double pos{0.0};
    double dur{0.0};
    float vol{1.0f};
    bool muted{false};
    bool shuffle{false};
    std::string repeat;
    int repeat_value{0};
    int64_t track_id{0};
    std::string_view title;
    std::string_view artist;
    std::string_view path;
    size_t q_size{0};
    size_t q_idx{0};
    std::string_view version;
};

void appendStatusReplyJson(std::string& out, uint32_t id, const Status& v) {
    WireStatusReply w{
        .type = "Status",
        .state = std::format("{}", v.state),
        .state_value = static_cast<int>(std::to_underlying(v.state)),
        .pos = v.pos,
        .dur = v.dur,
        .vol = v.vol,
        .muted = v.muted,
        .shuffle = v.shuffle,
        .repeat = std::format("{}", v.repeat),
        .repeat_value = static_cast<int>(std::to_underlying(v.repeat)),
        .track_id = v.track_id,
        .title = v.title,
        .artist = v.artist,
        .path = v.path,
        .q_size = v.q_size,
        .q_idx = v.q_idx,
        .version = v.version,
    };
    out.reserve(320 + v.title.size() + v.artist.size() + v.path.size() + v.version.size() +
                v.transition.size());
    out.append("{\"id\":");
    out.append(std::to_string(id));
    out.append(",\"ok\":true,\"result\":");
    std::string resJson;
    (void)glz::write_json(w, resJson);
    if (!v.transition.empty() && resJson.size() > 1 && resJson.back() == '}') {
        resJson.pop_back();
        resJson.append(",\"transition\":");
        kanariv::utils::appendJsonString(resJson, v.transition);
        resJson.push_back('}');
    }
    out.append(resJson);
    out.push_back('}');
}

} // namespace detail

std::string serializeRequest(const IpcRequest& req) {
    Json j;
    j["id"] = req.id;
    j["cmd"] = toJson(req.cmd);
    return j.dump();
}

kanariv::utils::Expected<IpcRequest> deserializeRequest(std::string_view sv) {
    detail::WireReqEnvelope env{};
    if (!glz::read<detail::kFastOpts>(env, sv) && env.id.has_value() && !env.cmd.str.empty()) {
        detail::WireCmdType ct{};
        if (!glz::read<detail::kFastOpts>(ct, env.cmd.str)) {
            const uint32_t id = *env.id;
            const std::string_view cmdSv = env.cmd.str;
            if (ct.type == "StatusReq")
                return IpcRequest{id, StatusReq{}};
            if (ct.type == "Play")
                return IpcRequest{id, Play{}};
            if (ct.type == "Pause")
                return IpcRequest{id, Pause{}};
            if (ct.type == "Resume")
                return IpcRequest{id, Resume{}};
            if (ct.type == "Stop")
                return IpcRequest{id, Stop{}};
            if (ct.type == "Next")
                return IpcRequest{id, Next{}};
            if (ct.type == "Prev")
                return IpcRequest{id, Prev{}};
            if (ct.type == "StatusWait") {
                detail::WireStatusWait w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, StatusWait{w.timeout_ms, w.subscribe}};
            } else if (ct.type == "SpectrumReq") {
                detail::WireSpectrumReq w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, SpectrumReq{w.bands.value_or(32), std::move(w.backend),
                                                      w.binary}};
            } else if (ct.type == "VisualizerFrameReq") {
                detail::WireVisualizerFrameReq w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, VisualizerFrameReq{w.bands.value_or(32),
                                                             std::move(w.backend),
                                                             std::move(w.reactivity), w.binary}};
            } else if (ct.type == "Seek") {
                detail::WireSeek w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, Seek{w.seconds}};
            } else if (ct.type == "SeekBy") {
                detail::WireSeekBy w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, SeekBy{w.delta}};
            } else if (ct.type == "VolumeSet") {
                detail::WireVolumeSet w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, VolumeSet{w.level, w.mute, w.deltaPct}};
            } else if (ct.type == "QueueList") {
                detail::WireQueueList w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, QueueList{std::move(w.order), w.qid}};
            } else if (ct.type == "LibrarySearch") {
                detail::WireLibrarySearch w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{id, LibrarySearch{std::move(w.query), w.limit.value_or(100)}};
            } else if (ct.type == "TagGet") {
                detail::WireTagGet w{};
                if (detail::parseFast(cmdSv, w))
                    return IpcRequest{
                        id, TagGet{w.id, std::move(w.path), w.cover, w.binary}};
            }
        }
    }
    try {
        const Json j = Json::parse(sv);
        if (!j.contains("id") || !j.contains("cmd")) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                             "missing id/cmd")};
        }
        uint32_t id = j["id"].getOrThrow<uint32_t>();
        auto cmd = commandFromJson(j["cmd"]);
        if (!cmd)
            return std::unexpected{cmd.error()};
        return IpcRequest{id, std::move(*cmd)};
    } catch (const std::exception& e) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt, e.what())};
    }
}

std::string serializeReply(const IpcReply& rep) {
    if (rep.result.has_value()) {
        if (const auto* st = std::get_if<Status>(&*rep.result)) {
            std::string out;
            detail::appendStatusReplyJson(out, rep.id, *st);
            return out;
        }
        if (std::holds_alternative<Empty>(*rep.result)) {
            std::string out;
            out.reserve(64);
            out.append("{\"id\":");
            out.append(std::to_string(rep.id));
            out.append(",\"ok\":true,\"result\":{\"type\":\"Empty\"}}");
            return out;
        }
        if (const auto* sp = std::get_if<Spectrum>(&*rep.result)) {
            std::string out;
            out.reserve(96 + sp->bands.size() * 4);
            out.append("{\"id\":");
            out.append(std::to_string(rep.id));
            out.append(",\"ok\":true,\"result\":{\"type\":\"Spectrum\",\"active\":");
            out.append(sp->active ? "true" : "false");
            out.append(",\"bands\":[");
            for (std::size_t i = 0; i < sp->bands.size(); ++i) {
                if (i > 0)
                    out.push_back(',');
                out.append(std::to_string(sp->bands[i]));
            }
            out.append("]}}");
            return out;
        }
        if (const auto* tr = std::get_if<Tracks>(&*rep.result)) {
            std::string out;
            out.reserve(96 + tr->tracks.size() * 448);
            out.append("{\"id\":");
            out.append(std::to_string(rep.id));
            out.append(",\"ok\":true,\"result\":{\"type\":\"Tracks\",\"tracks\":");
            kanariv::utils::appendTracksJsonArray(out, tr->tracks);
            out.append("}}");
            return out;
        }
        if (const auto* qt = std::get_if<QueueTracks>(&*rep.result)) {
            std::string out;
            out.reserve(96 + qt->tracks.size() * 448);
            out.append("{\"id\":");
            out.append(std::to_string(rep.id));
            out.append(",\"ok\":true,\"result\":{\"type\":\"QueueTracks\",\"tracks\":");
            kanariv::utils::appendTracksJsonArray(out, qt->tracks);
            out.append("}}");
            return out;
        }
        if (const auto* sr = std::get_if<SearchResults>(&*rep.result)) {
            std::string out;
            out.reserve(128 + sr->query.size() + sr->tracks.size() * 448);
            out.append("{\"id\":");
            out.append(std::to_string(rep.id));
            out.append(",\"ok\":true,\"result\":{\"type\":\"SearchResults\",\"query\":");
            kanariv::utils::appendJsonString(out, sr->query);
            out.append(",\"tracks\":");
            kanariv::utils::appendTracksJsonArray(out, sr->tracks);
            out.append("}}");
            return out;
        }
    } else {
        const auto& err = rep.result.error();
        std::string out;
        out.reserve(112 + err.message.size());
        out.append("{\"id\":");
        out.append(std::to_string(rep.id));
        out.append(",\"ok\":false,\"error\":{\"type\":\"Error\",\"code\":");
        kanariv::utils::appendJsonString(out, kanariv::utils::toString(err.code));
        out.append(",\"code_value\":");
        out.append(std::to_string(static_cast<int>(std::to_underlying(err.code))));
        out.append(",\"message\":");
        kanariv::utils::appendJsonString(out, err.message);
        out.append("}}");
        return out;
    }
    Json j;
    j["id"] = rep.id;
    j["ok"] = true;
    j["result"] = toJson(*rep.result);
    return j.dump();
}

kanariv::utils::Expected<IpcReply> deserializeReply(std::string_view sv) {
    try {
        const Json j = Json::parse(sv);
        if (!j.contains("id")) {
            return std::unexpected{
                kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "missing id")};
        }
        uint32_t id = j["id"].getOrThrow<uint32_t>();
        // Fail closed: a reply without an explicit boolean `ok` is corrupt, not
        // a success. The old fallback treated a missing `ok` as success.
        if (!j.contains("ok") || !j["ok"].isBoolean()) {
            return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt,
                                                             "missing boolean ok")};
        }
        const bool ok = j["ok"].getOrThrow<bool>();

        if (ok) {
            if (!j.contains("result")) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "missing result")};
            }
            auto r = resultFromJson(j["result"]);
            if (!r)
                return std::unexpected{r.error()};
            return IpcReply{id, std::move(*r)};
        } else {
            // `ok == false` requires an explicit error payload (the sole
            // producer always emits one); never reinterpret `result`.
            if (!j.contains("error")) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::Corrupt, "missing error")};
            }
            Json ej = j["error"];
            auto e = detail::errorFromJson(ej);
            if (!e)
                return std::unexpected{e.error()};
            return IpcReply{id, std::unexpected{*e}};
        }
    } catch (const std::exception& e) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::Corrupt, e.what())};
    }
}

std::array<std::byte, frameHeaderBytes> encodeFrameLength(std::uint32_t length) noexcept {
    return {static_cast<std::byte>((length >> 24) & 0xFF),
            static_cast<std::byte>((length >> 16) & 0xFF),
            static_cast<std::byte>((length >> 8) & 0xFF), static_cast<std::byte>(length & 0xFF)};
}

kanariv::utils::Expected<std::uint32_t>
decodeFrameLength(std::span<const std::byte, frameHeaderBytes> header) {
    const std::uint32_t len =
        (static_cast<std::uint32_t>(std::to_integer<unsigned char>(header[0])) << 24) |
        (static_cast<std::uint32_t>(std::to_integer<unsigned char>(header[1])) << 16) |
        (static_cast<std::uint32_t>(std::to_integer<unsigned char>(header[2])) << 8) |
        static_cast<std::uint32_t>(std::to_integer<unsigned char>(header[3]));
    // Cap before any caller allocates: never honour a peer-claimed
    // multi-gigabyte length.
    if (len > maxFrameBytes) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "frame too large")};
    }
    return len;
}

kanariv::utils::Expected<std::vector<std::byte>> frame(std::string_view json) {
    // Reject before narrowing size_t -> uint32_t: an oversized payload would
    // otherwise be framed with a bogus length and desync the stream.
    if (json.size() > maxFrameBytes) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "frame too large")};
    }
    std::vector<std::byte> out;
    out.reserve(frameHeaderBytes + json.size());
    const auto header = encodeFrameLength(static_cast<std::uint32_t>(json.size()));
    out.insert(out.end(), header.begin(), header.end());
    // Bulk insert (M-2): the old per-byte push_back loop defeated the
    // reserve() above with per-byte size checks on some STLs.
    const auto* bytes = reinterpret_cast<const std::byte*>(json.data());
    out.insert(out.end(), bytes, bytes + json.size());
    return out;
}

kanariv::utils::Expected<std::vector<std::byte>> frameReply(const IpcReply& rep,
                                                            bool allowBinary) {
    if (allowBinary && rep.result.has_value()) {
        if (const auto* sp = std::get_if<Spectrum>(&*rep.result)) {
            const std::size_t payloadLen = 4 + 1 + 1 + sp->bands.size();
            if (payloadLen > maxFrameBytes) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "frame too large")};
            }
            std::vector<std::byte> out;
            out.reserve(frameHeaderBytes + payloadLen);
            const auto hdr = encodeFrameLength(binaryFrameFlag | static_cast<std::uint32_t>(payloadLen));
            const auto idBytes = encodeFrameLength(rep.id);
            out.insert(out.end(), hdr.begin(), hdr.end());
            out.insert(out.end(), idBytes.begin(), idBytes.end());
            out.push_back(static_cast<std::byte>(BinaryFrameKind::Spectrum));
            out.push_back(static_cast<std::byte>(sp->active ? 1 : 0));
            for (std::uint8_t b : sp->bands)
                out.push_back(static_cast<std::byte>(b));
            return out;
        }
        if (const auto* vf = std::get_if<VisualizerFrame>(&*rep.result)) {
            // Binary layout: [id:4BE][kind=3:1][active:1][backend:1][reactivity:1][5xf32 LE:20][bands:N]
            const std::size_t payloadLen = 4 + 1 + 1 + 1 + 1 + 20 + vf->bands.size();
            if (payloadLen > maxFrameBytes) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "frame too large")};
            }
            const std::uint8_t backendCode =
                (vf->backend == "fft") ? 1 : ((vf->backend == "smart") ? 2 : 0);
            const std::uint8_t reactCode =
                (vf->reactivity == "calm") ? 0 : ((vf->reactivity == "punchy") ? 2 : 1);

            std::vector<std::byte> out;
            out.reserve(frameHeaderBytes + payloadLen);
            const auto hdr =
                encodeFrameLength(binaryFrameFlag | static_cast<std::uint32_t>(payloadLen));
            const auto idBytes = encodeFrameLength(rep.id);
            out.insert(out.end(), hdr.begin(), hdr.end());
            out.insert(out.end(), idBytes.begin(), idBytes.end());
            out.push_back(static_cast<std::byte>(BinaryFrameKind::VisualizerFrame));
            out.push_back(static_cast<std::byte>(vf->active ? 1 : 0));
            out.push_back(static_cast<std::byte>(backendCode));
            out.push_back(static_cast<std::byte>(reactCode));
            auto appendF32Le = [&](float val) {
                const auto bits = std::bit_cast<std::uint32_t>(val);
                out.push_back(static_cast<std::byte>(bits & 0xFFu));
                out.push_back(static_cast<std::byte>((bits >> 8) & 0xFFu));
                out.push_back(static_cast<std::byte>((bits >> 16) & 0xFFu));
                out.push_back(static_cast<std::byte>((bits >> 24) & 0xFFu));
            };
            appendF32Le(vf->bass_energy);
            appendF32Le(vf->bass_punch);
            appendF32Le(vf->mid_punch);
            appendF32Le(vf->high_energy);
            appendF32Le(vf->overall_energy);
            for (std::uint8_t b : vf->bands)
                out.push_back(static_cast<std::byte>(b));
            return out;
        }
        if (const auto* st = std::get_if<SingleTrack>(&*rep.result);
            st && !st->cover_bytes.empty()) {
            SingleTrack metaOnly = *st;
            metaOnly.cover_bytes.clear();
            metaOnly.cover_data.clear();
            const std::string metaJson = toJson(Result{std::move(metaOnly)}).dump();
            const std::size_t payloadLen =
                4 + 1 + 4 + metaJson.size() + st->cover_bytes.size();
            if (payloadLen > maxFrameBytes) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::InvalidArg, "frame too large")};
            }
            std::vector<std::byte> out;
            out.reserve(frameHeaderBytes + payloadLen);
            const auto hdr =
                encodeFrameLength(binaryFrameFlag | static_cast<std::uint32_t>(payloadLen));
            const auto idBytes = encodeFrameLength(rep.id);
            const auto metaLenBytes =
                encodeFrameLength(static_cast<std::uint32_t>(metaJson.size()));
            out.insert(out.end(), hdr.begin(), hdr.end());
            out.insert(out.end(), idBytes.begin(), idBytes.end());
            out.push_back(static_cast<std::byte>(BinaryFrameKind::SingleTrackCover));
            out.insert(out.end(), metaLenBytes.begin(), metaLenBytes.end());
            const auto* metaPtr = reinterpret_cast<const std::byte*>(metaJson.data());
            out.insert(out.end(), metaPtr, metaPtr + metaJson.size());
            out.insert(out.end(), st->cover_bytes.begin(), st->cover_bytes.end());
            return out;
        }
    }
    return frame(serializeReply(rep));
}

kanariv::utils::Expected<std::string> deframe(std::span<const std::byte> buf) {
    if (buf.size() < frameHeaderBytes) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "frame too short")};
    }
    const auto declared = decodeFrameLength(buf.first<frameHeaderBytes>());
    if (!declared) {
        return std::unexpected{declared.error()};
    }
    const std::size_t len = *declared;
    const std::size_t total = frameHeaderBytes + len;
    if (buf.size() < total) {
        return std::unexpected{
            kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg, "frame incomplete")};
    }
    if (buf.size() != total) {
        return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::InvalidArg,
                                                         "trailing bytes after frame")};
    }
    std::string s;
    s.reserve(len);
    for (std::size_t i = 0; i < len; ++i) {
        s.push_back(static_cast<char>(std::to_integer<unsigned char>(buf[frameHeaderBytes + i])));
    }
    return s;
}

} // namespace kanariv::ipc
