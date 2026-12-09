/**
 * @file loudness.cpp
 * @brief Decode + EBU R128 measurement of a media file.
 * @ingroup kanariv_library
 */

#include <cstddef>
#include <cstdint>
#include <expected>
#include <filesystem>
#ifdef KANARIV_ENABLE_DSP
#include <kanariv/dsp/loudness.hpp>
#endif
#include <kanariv/fwd.hpp>
#include <kanariv/library/loudness.hpp>
#include <kanariv/media/decoder.hpp>
#include <kanariv/media/reader.hpp>
#include <kanariv/utils/error.hpp>
#include <span>
#include <string>
#include <utility>
#include <vector>

namespace kanariv::library {

kanariv::utils::Expected<LoudnessAnalysis> analyzeLoudness(std::string_view path) {
#ifndef KANARIV_ENABLE_DSP
    (void)path;
    return std::unexpected{kanariv::utils::makeError(kanariv::utils::StatusCode::Unsupported,
                                                     "DSP support is disabled in this build")};
#else
    auto readerRes = kanariv::media::FileReader::open(std::filesystem::path{path});
    if (!readerRes) {
        return std::unexpected{readerRes.error()};
    }
    auto decRes = kanariv::media::Decoder::open(**readerRes);
    if (!decRes) {
        return std::unexpected{decRes.error()};
    }
    auto& decoder = *decRes.value();

    const uint32_t sr = decoder.sampleRate() ? decoder.sampleRate() : 48000;
    const uint32_t ch = decoder.channels() ? decoder.channels() : 2;

    auto meterRes = kanariv::dsp::loudness::LoudnessMeter::create(static_cast<double>(sr), ch);
    if (!meterRes) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::Unsupported,
            "loudness meter: " + meterRes.error().message)};
    }
    auto meter = std::move(*meterRes);

    constexpr std::size_t kChunkFrames = 4096;
    std::vector<float> buf(kChunkFrames * ch);
    uint64_t totalSamples = 0;

    for (;;) {
        auto status = kanariv::media::DecodeStatus::Ok;
        const std::size_t frames = decoder.decode(buf, &status);
        if (frames > 0) {
            const std::size_t samples = frames * ch;
            if (!meter->addFrames(std::span<const float>(buf.data(), samples))) {
                return std::unexpected{kanariv::utils::makeError(
                    kanariv::utils::StatusCode::Internal,
                    "loudness meter rejected decoded frames")};
            }
            totalSamples += samples;
        }
        if (status == kanariv::media::DecodeStatus::Eof) {
            break;
        }
        if (status == kanariv::media::DecodeStatus::Error) {
            return std::unexpected{kanariv::utils::makeError(
                kanariv::utils::StatusCode::Io, "decode failed during loudness analysis")};
        }
        if (frames == 0) {
            break;
        }
    }

    if (totalSamples == 0) {
        return std::unexpected{kanariv::utils::makeError(
            kanariv::utils::StatusCode::Internal, "no audio samples decoded")};
    }

    const auto measured = meter->result();
    LoudnessAnalysis analysis;
    analysis.integratedLufs = measured.integratedLufs;
    analysis.truePeakDbtp = measured.truePeakDbtp;
    analysis.gainDb = kanariv::dsp::loudness::replayGainDb(measured);
    const auto energies = meter->blockEnergies();
    analysis.blockEnergies.assign(energies.begin(), energies.end());
    return analysis;
#endif
}

} // namespace kanariv::library
