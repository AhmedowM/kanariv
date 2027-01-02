#include <algorithm>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/media/transcoder.hpp>
#include <kanariv/utils/error.hpp>
#include <vector>

namespace kanariv::media {

namespace {

using kanariv::utils::makeError;
using kanariv::utils::StatusCode;

void writeLe16(std::ofstream& out, uint16_t v) {
    char b[2] = {static_cast<char>(v & 0xFFu), static_cast<char>((v >> 8) & 0xFFu)};
    out.write(b, 2);
}

void writeLe32(std::ofstream& out, uint32_t v) {
    char b[4] = {
        static_cast<char>(v & 0xFFu),
        static_cast<char>((v >> 8) & 0xFFu),
        static_cast<char>((v >> 16) & 0xFFu),
        static_cast<char>((v >> 24) & 0xFFu),
    };
    out.write(b, 4);
}

} // namespace

kanariv::utils::Expected<TranscodeResult>
transcodeAudio(const TranscodeRequest& req,
               const std::function<void(double progress01)>& onProgress) {
    if (req.input_path.empty() || req.output_path.empty())
        return std::unexpected{
            makeError(StatusCode::InvalidArg, "input_path and output_path are required")};
    if (req.end_ms > 0 && req.end_ms <= req.start_ms)
        return std::unexpected{
            makeError(StatusCode::InvalidArg, "end_ms must be greater than start_ms")};

    auto reader = FileReader::open(req.input_path);
    if (!reader)
        return std::unexpected{reader.error()};
    auto dec = Decoder::open(**reader);
    if (!dec)
        return std::unexpected{dec.error()};

    const uint32_t sr = (*dec)->sampleRate();
    const uint32_t ch = (*dec)->channels();
    if (sr == 0 || ch == 0)
        return std::unexpected{
            makeError(StatusCode::Corrupt, "decoded stream has invalid sample rate or channels")};

    if (req.start_ms > 0) {
        if (auto seekRes = (*dec)->seek(static_cast<double>(req.start_ms) / 1000.0); !seekRes)
            return std::unexpected{seekRes.error()};
    }

    const int64_t maxFrames =
        (req.end_ms > 0) ? ((req.end_ms - std::max<int64_t>(0, req.start_ms)) * sr) / 1000LL : -1;

    std::vector<float> pcm;
    std::vector<float> chunk(4096 * ch);
    int64_t totalFrames = 0;

    while (true) {
        DecodeStatus st = DecodeStatus::Ok;
        const std::size_t got = (*dec)->decode(chunk, &st);
        if (st == DecodeStatus::Error)
            return std::unexpected{makeError(StatusCode::Io, "decode error during transcode")};
        if (got == 0)
            break;
        std::size_t take = got;
        if (maxFrames > 0 && totalFrames + static_cast<int64_t>(take) > maxFrames) {
            take = static_cast<std::size_t>(std::max<int64_t>(0, maxFrames - totalFrames));
        }
        if (take > 0) {
            pcm.insert(pcm.end(), chunk.begin(), chunk.begin() + static_cast<std::ptrdiff_t>(take * ch));
            totalFrames += static_cast<int64_t>(take);
        }
        if (onProgress && maxFrames > 0) {
            onProgress(std::clamp(static_cast<double>(totalFrames) / static_cast<double>(maxFrames),
                                  0.0, 1.0));
        }
        if (maxFrames > 0 && totalFrames >= maxFrames)
            break;
    }

    // Apply optional fade-in and fade-out ramps.
    if (req.fade_in_ms > 0 && totalFrames > 0) {
        const int64_t fadeFrames =
            std::min<int64_t>(totalFrames, (static_cast<int64_t>(req.fade_in_ms) * sr) / 1000LL);
        for (int64_t f = 0; f < fadeFrames; ++f) {
            const float g = static_cast<float>(f) / static_cast<float>(fadeFrames);
            const std::size_t base = static_cast<std::size_t>(f) * ch;
            for (uint32_t c = 0; c < ch; ++c)
                pcm[base + c] *= g;
        }
    }
    if (req.fade_out_ms > 0 && totalFrames > 0) {
        const int64_t fadeFrames =
            std::min<int64_t>(totalFrames, (static_cast<int64_t>(req.fade_out_ms) * sr) / 1000LL);
        const int64_t startF = totalFrames - fadeFrames;
        for (int64_t f = 0; f < fadeFrames; ++f) {
            const float g =
                static_cast<float>(fadeFrames - f) / static_cast<float>(fadeFrames);
            const std::size_t base = static_cast<std::size_t>(startF + f) * ch;
            for (uint32_t c = 0; c < ch; ++c)
                pcm[base + c] *= g;
        }
    }

    if (req.format != TranscodeFormat::Wav) {
        return std::unexpected{makeError(
            StatusCode::Unsupported,
            "encoded format requires FFmpeg encoder build; WAV PCM16 is always available")};
    }

    std::error_code ec;
    if (req.output_path.has_parent_path())
        std::filesystem::create_directories(req.output_path.parent_path(), ec);

    std::ofstream out(req.output_path, std::ios::binary | std::ios::trunc);
    if (!out)
        return std::unexpected{
            makeError(StatusCode::Io, "failed to open output file: " + req.output_path.string())};

    const uint32_t dataBytes = static_cast<uint32_t>(pcm.size() * sizeof(int16_t));
    const uint32_t byteRate = sr * ch * sizeof(int16_t);
    const uint16_t blockAlign = static_cast<uint16_t>(ch * sizeof(int16_t));

    // Standard RIFF/WAVE PCM16 header (44 bytes).
    out.write("RIFF", 4);
    writeLe32(out, 36u + dataBytes);
    out.write("WAVE", 4);
    out.write("fmt ", 4);
    writeLe32(out, 16u);
    writeLe16(out, 1u); // PCM
    writeLe16(out, static_cast<uint16_t>(ch));
    writeLe32(out, sr);
    writeLe32(out, byteRate);
    writeLe16(out, blockAlign);
    writeLe16(out, 16u);
    out.write("data", 4);
    writeLe32(out, dataBytes);

    std::vector<int16_t> s16(pcm.size());
    for (std::size_t i = 0; i < pcm.size(); ++i) {
        const float clamped = std::clamp(pcm[i], -1.0f, 1.0f);
        s16[i] = static_cast<int16_t>(std::lrint(clamped * 32767.0f));
    }
    if (!s16.empty())
        out.write(reinterpret_cast<const char*>(s16.data()),
                  static_cast<std::streamsize>(dataBytes));
    out.flush();
    if (!out)
        return std::unexpected{makeError(StatusCode::Io, "failed while writing WAV output")};

    if (onProgress)
        onProgress(1.0);

    return TranscodeResult{
        .output_path = req.output_path,
        .frames_written = totalFrames,
        .bytes_written = static_cast<int64_t>(44u + dataBytes),
        .sample_rate = sr,
        .channels = ch,
    };
}

} // namespace kanariv::media
