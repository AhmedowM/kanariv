#include <algorithm>
#include <catch2/catch_approx.hpp>
#include <catch2/catch_test_macros.hpp>
#include <cmath>
#include <cstddef>
#include <kanariv/dsp/crossfeed.hpp>
#include <kanariv/dsp/autoeq_parser.hpp>
#include <kanariv/dsp/effects.hpp>
#include <kanariv/dsp/silence_detector.hpp>
#include <kanariv/media/cue_parser.hpp>
#include <kanariv/media/lrc_parser.hpp>
#include <kanariv/dsp/timestretch.hpp>
#include <kanariv/dsp/waveform.hpp>
#include <numbers>
#include <vector>

TEST_CASE("Crossfeed Off is bit-transparent and presets bleed L into R", "[dsp][crossfeed]") {
    using namespace kanariv::dsp::crossfeed;
    CHECK_FALSE(Crossfeed::create(100.0).has_value());

    auto offRes = Crossfeed::create(48000.0, CrossfeedPreset::Off);
    REQUIRE(offRes.has_value());
    auto off = std::move(*offRes);

    // Hard-panned left signal (L=0.8, R=0.0).
    std::vector<float> buf(512 * 2, 0.0f);
    for (std::size_t i = 0; i < 512; ++i)
        buf[i * 2] = 0.8f;
    auto copyOff = buf;
    off.processInterleaved(copyOff, 2);
    CHECK(copyOff == buf);

    auto bs2bRes = Crossfeed::create(48000.0, CrossfeedPreset::Default);
    REQUIRE(bs2bRes.has_value());
    auto bs2b = std::move(*bs2bRes);
    auto copyOn = buf;
    bs2b.processInterleaved(copyOn, 2);
    // Right ear should now receive crossfed low-frequency energy from left ear.
    CHECK(std::fabs(copyOn[500 * 2 + 1]) > 0.05f);
    CHECK(std::fabs(copyOn[500 * 2]) <= 1.0f);
}

TEST_CASE("Waveform computeOverview computes min/max/rms and normalized peaks",
          "[dsp][waveform]") {
    using namespace kanariv::dsp::waveform;
    CHECK_FALSE(computeOverview({}, 0, 16).has_value());
    CHECK_FALSE(computeOverview({}, 2, 0).has_value());

    constexpr std::size_t frames = 4096;
    std::vector<float> stereo(frames * 2, 0.0f);
    for (std::size_t i = 0; i < frames; ++i) {
        const float env = (i < frames / 2) ? 0.25f : 0.9f;
        const float s = env * std::sin(2.0f * std::numbers::pi_v<float> * 440.0f *
                                       static_cast<float>(i) / 48000.0f);
        stereo[i * 2] = s;
        stereo[i * 2 + 1] = s;
    }

    auto ov = computeOverview(stereo, 2, 32);
    REQUIRE(ov.has_value());
    CHECK(ov->totalFrames == frames);
    CHECK(ov->buckets.size() == 32);
    CHECK(ov->globalPeak == Catch::Approx(0.9f).margin(0.02f));

    const auto peaks = ov->normalizedPeaks();
    REQUIRE(peaks.size() == 32);
    CHECK(peaks[24] > peaks[4]);
    CHECK(peaks[24] > 230);
}

TEST_CASE("TimeStretcher preserves passthrough at 1.0 and stretches duration at 0.5/2.0",
          "[dsp][timestretch]") {
    using namespace kanariv::dsp::timestretch;
    CHECK_FALSE(TimeStretcher::create(100.0, 2).has_value());
    CHECK_FALSE(TimeStretcher::create(48000.0, 0).has_value());

    auto stRes = TimeStretcher::create(48000.0, 1);
    REQUIRE(stRes.has_value());
    auto st = std::move(*stRes);

    constexpr std::size_t n = 24000; // 0.5 s mono
    std::vector<float> tone(n);
    for (std::size_t i = 0; i < n; ++i) {
        tone[i] = 0.5f * std::sin(2.0f * std::numbers::pi_v<float> * 440.0f *
                                  static_cast<float>(i) / 48000.0f);
    }

    st.setRate(1.0);
    auto unity = st.process(tone);
    CHECK(unity.size() == tone.size());

    st.setRate(2.0);
    auto fast = st.process(tone);
    CHECK(fast.size() == Catch::Approx(static_cast<double>(n / 2)).margin(200.0));

    st.setRate(0.5);
    auto slow = st.process(tone);
    CHECK(slow.size() == Catch::Approx(static_cast<double>(n * 2)).margin(200.0));
}

TEST_CASE("TimeStretcher processStreaming stretches 1024-frame stereo chunks accurately",
          "[dsp][timestretch]") {
    using namespace kanariv::dsp::timestretch;
    auto stRes = TimeStretcher::create(48000.0, 2);
    REQUIRE(stRes.has_value());
    auto st = std::move(*stRes);

    constexpr std::size_t totalFrames = 48000; // 1.0 s stereo
    std::vector<float> stereo(totalFrames * 2);
    for (std::size_t i = 0; i < totalFrames; ++i) {
        const float s = 0.5f * std::sin(2.0f * std::numbers::pi_v<float> * 440.0f *
                                        static_cast<float>(i) / 48000.0f);
        stereo[i * 2] = s;
        stereo[i * 2 + 1] = s;
    }

    auto runChunked = [&](double rate) {
        st.reset();
        st.setRate(rate);
        std::vector<float> out;
        constexpr std::size_t chunkFrames = 1024;
        for (std::size_t off = 0; off < totalFrames; off += chunkFrames) {
            const std::size_t n = (std::min)(chunkFrames, totalFrames - off);
            auto part =
                st.processStreaming(std::span<const float>(stereo.data() + off * 2, n * 2));
            out.insert(out.end(), part.begin(), part.end());
        }
        auto tail = st.flush();
        out.insert(out.end(), tail.begin(), tail.end());
        return out.size() / 2; // output frames
    };

    CHECK(runChunked(1.0) == totalFrames);
    CHECK(runChunked(2.0) == Catch::Approx(static_cast<double>(totalFrames / 2)).margin(2500.0));
    CHECK(runChunked(1.5) ==
          Catch::Approx(static_cast<double>(totalFrames) / 1.5).margin(2500.0));
    CHECK(runChunked(0.5) == Catch::Approx(static_cast<double>(totalFrames * 2)).margin(4000.0));
}

TEST_CASE("TimeStretcher pitch shift +12 semitones doubles frequency at rate 1.0",
          "[dsp][timestretch]") {
    using namespace kanariv::dsp::timestretch;
    auto stRes = TimeStretcher::create(48000.0, 1);
    REQUIRE(stRes.has_value());
    auto st = std::move(*stRes);

    constexpr std::size_t totalFrames = 24000; // 0.5 s mono
    std::vector<float> mono(totalFrames);
    for (std::size_t i = 0; i < totalFrames; ++i) {
        mono[i] = 0.5f * std::sin(2.0f * std::numbers::pi_v<float> * 220.0f *
                                  static_cast<float>(i) / 48000.0f);
    }

    // Neutral rate=1.0, pitch=0.0 is exact passthrough.
    st.setRate(1.0);
    st.setPitchSemitones(0.0);
    auto pass = st.process(mono);
    REQUIRE(pass.size() == mono.size());
    for (std::size_t i = 0; i < mono.size(); ++i)
        CHECK(pass[i] == Catch::Approx(mono[i]).margin(1e-6f));

    // +12 semitones at rate=1.0 preserves frame count and doubles zero-crossing rate.
    st.reset();
    st.setPitchSemitones(12.0);
    CHECK(st.pitchSemitones() == Catch::Approx(12.0));
    auto pitched = st.process(mono);
    REQUIRE(pitched.size() == mono.size());

    auto countZeroCrossings = [](std::span<const float> s, std::size_t start, std::size_t end) {
        std::size_t zc = 0;
        for (std::size_t i = start + 1; i < end; ++i) {
            if ((s[i - 1] < 0.0f && s[i] >= 0.0f) || (s[i - 1] >= 0.0f && s[i] < 0.0f))
                ++zc;
        }
        return zc;
    };
    const auto zcIn = countZeroCrossings(mono, 4000, 20000);
    const auto zcOut = countZeroCrossings(pitched, 4000, 20000);
    CHECK(static_cast<double>(zcOut) == Catch::Approx(static_cast<double>(zcIn) * 2.0).margin(20.0));
}

TEST_CASE("parseAutoEqText parses PK/LSC/HSC, preamp, OFF filters, and rejects invalid input",
          "[dsp][autoeq]") {
    using namespace kanariv::dsp::eq;
    const std::string valid = R"(
# AutoEQ comment
Preamp: -6.2 dB
Filter 1: ON LSC Fc 105 Hz Gain 5.8 dB Q 0.70
Filter 2: OFF PK Fc 220 Hz Gain -1.6 dB Q 1.20
Filter 3: ON HSC Fc 10000 Hz Gain 2.0 dB Q 0.70
)";
    auto res = parseAutoEqText(valid, "HD 600");
    REQUIRE(res.has_value());
    CHECK(res->name == "HD 600");
    CHECK(res->preampDb == Catch::Approx(-6.2));
    REQUIRE(res->bands.size() == 3);
    CHECK(res->bands[0].enabled);
    CHECK(res->bands[0].params.type == BiquadType::LowShelf);
    CHECK(res->bands[0].params.frequencyHz == Catch::Approx(105.0));
    CHECK(res->bands[0].params.gainDb == Catch::Approx(5.8));
    CHECK(res->bands[0].params.q == Catch::Approx(0.7));
    CHECK_FALSE(res->bands[1].enabled);
    CHECK(res->bands[1].params.type == BiquadType::Peaking);
    CHECK(res->bands[2].params.type == BiquadType::HighShelf);

    auto empty = parseAutoEqText("# only comments\n\n");
    CHECK_FALSE(empty.has_value());
}

TEST_CASE("SilenceDetector skips continuous silence and applies resume splice", "[dsp]") {
    using namespace kanariv::dsp::silence;
    SilenceDetector det(48000.0, 2, SilenceConfig{.thresholdDb = -45.0, .minSilenceMs = 20.0, .spliceMs = 5.0});
    std::vector<float> quiet(2048 * 2, 0.0f);
    CHECK(det.shouldSkipBlock(quiet));
    std::vector<float> loud(1024 * 2, 0.5f);
    CHECK_FALSE(det.shouldSkipBlock(loud));
    det.applyResumeSplice(loud);
    CHECK(loud[0] == Catch::Approx(0.0f).margin(1e-4f));
    CHECK(loud.back() == Catch::Approx(0.5f).margin(1e-3f));
}

TEST_CASE("Extended DSP effects suite produces finite bounded output", "[dsp]") {
    using namespace kanariv::dsp::effects;
    std::vector<float> buf(1024 * 2);
    for (std::size_t i = 0; i < 1024; ++i) {
        const float v = 0.25f * std::sin(2.0f * 3.14159265f * 100.0f * static_cast<float>(i) / 48000.0f);
        buf[i * 2] = v;
        buf[i * 2 + 1] = v * 0.8f;
    }
    BassBoost bb;
    bb.configure(48000.0, 2);
    bb.setParams(true, 6.0f);
    bb.processInterleaved(buf);

    Reverb rev;
    rev.configure(48000.0, 2);
    rev.setParams(true, 0.6f, 0.4f, 0.3f);
    rev.processInterleaved(buf);

    StereoWidener sw;
    sw.setParams(1.5f, false);
    sw.processInterleaved(buf, 2);

    AutoPanner ap;
    ap.configure(48000.0);
    ap.setParams(true, 0.5f, 0.8f);
    ap.processInterleaved(buf, 2);

    for (float s : buf) {
        REQUIRE(std::isfinite(s));
    }
}

TEST_CASE("parseCueText parses virtual CUE tracks with start/end bounds", "[media]") {
    const char* cue =
        "REM GENRE Electronic\n"
        "REM DATE 2026\n"
        "PERFORMER \"Album Artist\"\n"
        "TITLE \"Live Set\"\n"
        "FILE \"album.flac\" WAVE\n"
        "  TRACK 01 AUDIO\n"
        "    TITLE \"Intro\"\n"
        "    INDEX 01 00:00:00\n"
        "  TRACK 02 AUDIO\n"
        "    TITLE \"Main Drop\"\n"
        "    PERFORMER \"Guest\"\n"
        "    INDEX 01 02:30:00\n";
    auto sheet = kanariv::media::parseCueText(cue);
    REQUIRE(sheet.has_value());
    CHECK(sheet->album_title == "Live Set");
    CHECK(sheet->genre == "Electronic");
    CHECK(sheet->year == 2026);
    REQUIRE(sheet->tracks.size() == 2);
    CHECK(sheet->tracks[0].start_ms == 0);
    CHECK(sheet->tracks[0].end_ms == 150000);
    CHECK(sheet->tracks[0].performer == "Album Artist");
    CHECK(sheet->tracks[1].start_ms == 150000);
    CHECK(sheet->tracks[1].end_ms == 0);
    CHECK(sheet->tracks[1].performer == "Guest");
}

TEST_CASE("parseLrc parses Enhanced LRC (ELRC) word-by-word timestamps", "[media]") {
    const char* elrc =
        "[00:12.34]<00:12.34>Hello <00:12.75>world\n"
        "[00:15.00]Plain line\n";
    auto lines = kanariv::media::parseLrc(elrc);
    REQUIRE(lines.size() == 2);
    CHECK(lines[0].start_ms == 12340);
    CHECK(lines[0].text == "Hello world");
    REQUIRE(lines[0].words.size() == 2);
    CHECK(lines[0].words[0].start_ms == 12340);
    CHECK(lines[0].words[0].end_ms == 12750);
    CHECK(lines[0].words[0].text == "Hello ");
    CHECK(lines[0].words[1].start_ms == 12750);
    CHECK(lines[0].words[1].text == "world");
    CHECK(lines[1].words.empty());
}
