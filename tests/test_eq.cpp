#include <array>
#include <catch2/catch_approx.hpp>
#include <catch2/catch_test_macros.hpp>
#include <cmath>
#include <cstddef>
#include <kanariv/dsp/eq.hpp>
#include <numbers>
#include <vector>

using namespace kanariv::dsp::eq;

namespace {

std::vector<float> makeStereoSine(std::size_t frames, double sampleRate, double freqHz,
                                  float amp = 0.5f) {
    std::vector<float> out(frames * 2);
    for (std::size_t i = 0; i < frames; ++i) {
        const auto s =
            static_cast<float>(amp * std::sin(2.0 * std::numbers::pi * freqHz *
                                              static_cast<double>(i) / sampleRate));
        out[i * 2] = s;
        out[i * 2 + 1] = s;
    }
    return out;
}

double measureRms(const std::vector<float>& interleaved, std::size_t skipFrames = 0) {
    const std::size_t start = skipFrames * 2;
    double sumSq = 0.0;
    const std::size_t count = interleaved.size() - start;
    for (std::size_t i = start; i < interleaved.size(); ++i)
        sumSq += static_cast<double>(interleaved[i]) * static_cast<double>(interleaved[i]);
    return std::sqrt(sumSq / static_cast<double>(count));
}

} // namespace

TEST_CASE("RBJ biquad design validates inputs and matches target magnitude", "[dsp][eq]") {
    constexpr double fs = 48000.0;

    CHECK_FALSE(designBiquad(fs, {.frequencyHz = 0.0}).has_value());
    CHECK_FALSE(designBiquad(fs, {.frequencyHz = fs * 0.5}).has_value());
    CHECK_FALSE(designBiquad(fs, {.q = 0.0}).has_value());
    CHECK_FALSE(designBiquad(100.0, {.frequencyHz = 20.0}).has_value());

    // +6 dB peaking filter at 1 kHz should have ~2x magnitude at 1 kHz and ~1x far away.
    auto peak = designBiquad(fs, {.type = BiquadType::Peaking,
                                  .frequencyHz = 1000.0,
                                  .q = 2.0,
                                  .gainDb = 6.0});
    REQUIRE(peak.has_value());
    CHECK(peak->magnitudeAt(fs, 1000.0) == Catch::Approx(std::pow(10.0, 6.0 / 20.0)).margin(0.01));
    CHECK(peak->magnitudeAt(fs, 50.0) == Catch::Approx(1.0).margin(0.02));
    CHECK(peak->magnitudeAt(fs, 16000.0) == Catch::Approx(1.0).margin(0.02));

    // LowPass at 1 kHz (Butterworth Q): -3 dB at cutoff, heavy attenuation at 10 kHz.
    auto lp = designBiquad(fs, {.type = BiquadType::LowPass,
                                .frequencyHz = 1000.0,
                                .q = 0.7071067811865476});
    REQUIRE(lp.has_value());
    CHECK(lp->magnitudeAt(fs, 1000.0) == Catch::Approx(1.0 / std::numbers::sqrt2).margin(0.01));
    CHECK(lp->magnitudeAt(fs, 10000.0) < 0.02);
}

TEST_CASE("SoftLimiter is transparent below threshold and caps above ceiling", "[dsp][eq]") {
    SoftLimiter lim(-1.0, 0.0);
    CHECK(lim.processSample(0.25f) == Catch::Approx(0.25f).margin(1.0e-6f));
    CHECK(lim.processSample(-0.5f) == Catch::Approx(-0.5f).margin(1.0e-6f));

    // Extreme overdrive must remain strictly bounded by 0 dBFS (1.0).
    CHECK(std::fabs(lim.processSample(5.0f)) <= 1.0f);
    CHECK(std::fabs(lim.processSample(-10.0f)) <= 1.0f);
    CHECK(lim.processSample(2.0f) > 0.9f);
}

TEST_CASE("GraphicEq10 boosts target band and stays flat when zeroed", "[dsp][eq]") {
    constexpr double fs = 48000.0;
    auto eqRes = GraphicEq10::create(fs, 2);
    REQUIRE(eqRes.has_value());
    auto eq = std::move(*eqRes);

    // Flat EQ leaves signal essentially untouched.
    auto dry = makeStereoSine(4096, fs, 1000.0, 0.2f);
    auto flat = dry;
    eq.processInterleaved(flat);
    CHECK(measureRms(flat, 512) == Catch::Approx(measureRms(dry, 512)).margin(0.005));

    // Boost 1 kHz band (index 5) by +6 dB.
    REQUIRE(eq.setBandGainDb(5, 6.0).has_value());
    CHECK(eq.bandGainDb(5) == Catch::Approx(6.0));
    eq.reset();
    auto boosted = dry;
    eq.processInterleaved(boosted);
    const double ratio = measureRms(boosted, 512) / measureRms(dry, 512);
    CHECK(ratio == Catch::Approx(std::pow(10.0, 6.0 / 20.0)).margin(0.08));

    // Invalid band index fails cleanly.
    CHECK_FALSE(eq.setBandGainDb(10, 3.0).has_value());
}

TEST_CASE("ParametricEq preamp + soft limiter prevents clipping", "[dsp][eq]") {
    auto eqRes = ParametricEq::create(48000.0, 2);
    REQUIRE(eqRes.has_value());
    auto eq = std::move(*eqRes);
    eq.setPreampDb(18.0);
    eq.setSoftLimiterEnabled(true);

    auto buf = makeStereoSine(2048, 48000.0, 440.0, 0.5f);
    eq.processInterleaved(buf);
    for (float s : buf)
        CHECK(std::fabs(s) <= 1.0001f);
}
