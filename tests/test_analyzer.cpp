#include <algorithm>
#include <catch2/catch_approx.hpp>
#include <catch2/catch_test_macros.hpp>
#include <cmath>
#include <cstddef>
#include <kanariv/dsp/analyzer.hpp>
#include <numbers>
#include <random>
#include <vector>

using namespace kanariv::dsp::analyzer;

namespace {

std::vector<float> makeSine(std::size_t n, float sampleRate, float freqHz, float amp = 0.5f) {
    std::vector<float> out(n);
    for (std::size_t i = 0; i < n; ++i) {
        out[i] = amp * std::sin(2.0f * std::numbers::pi_v<float> * freqHz *
                                static_cast<float>(i) / sampleRate);
    }
    return out;
}

std::vector<float> makeNoise(std::size_t n, float amp = 0.5f, std::uint32_t seed = 42) {
    std::mt19937 rng(seed);
    std::uniform_real_distribution<float> dist(-amp, amp);
    std::vector<float> out(n);
    for (auto& s : out)
        s = dist(rng);
    return out;
}

std::unique_ptr<AudioAnalyzer> makeAnalyzer(AnalyzerConfig cfg = {}) {
    auto res = AudioAnalyzer::create(cfg);
    REQUIRE(res.has_value());
    return std::move(*res);
}

} // namespace

TEST_CASE("analyzer rejects invalid configs", "[dsp][analyzer]") {
    AnalyzerConfig bad;
    bad.fftSize = 1000; // non-power-of-two
    CHECK_FALSE(AudioAnalyzer::create(bad).has_value());

    bad = {};
    bad.hpssTimeFrames = 8; // even
    CHECK_FALSE(AudioAnalyzer::create(bad).has_value());

    bad = {};
    bad.hopSize = 0;
    CHECK_FALSE(AudioAnalyzer::create(bad).has_value());

    bad = {};
    bad.sampleRate = 100.0f;
    CHECK_FALSE(AudioAnalyzer::create(bad).has_value());

    bad = {};
    bad.minBpm = 180.0f;
    bad.maxBpm = 120.0f;
    CHECK_FALSE(AudioAnalyzer::create(bad).has_value());
}

TEST_CASE("analyzer separates pure sine vs white noise descriptors", "[dsp][analyzer]") {
    AnalyzerConfig cfg{};
    cfg.sampleRate = 48000.0f;
    cfg.fftSize = 2048;
    cfg.hopSize = 512;

    auto a = makeAnalyzer(cfg);
    const auto sine = makeSine(cfg.fftSize, cfg.sampleRate, 1000.0f, 0.5f);
    auto sf = a->analyzeFrame(sine);
    REQUIRE(sf.has_value());

    CHECK(sf->spectral.centroidHz == Catch::Approx(1000.0f).margin(80.0f));
    CHECK(sf->spectral.flatness < 0.05f);
    CHECK(sf->spectral.rms == Catch::Approx(0.5f / std::numbers::sqrt2_v<float>).margin(0.02f));
    CHECK(sf->spectral.peak == Catch::Approx(0.5f).margin(0.01f));
    CHECK(sf->spectral.crestFactor == Catch::Approx(std::numbers::sqrt2_v<float>).margin(0.05f));
    CHECK(sf->bands[BandId::Mid] > sf->bands[BandId::SubBass]);
    CHECK(sf->bands[BandId::Mid] > sf->bands[BandId::Air]);

    a->reset();
    const auto noise = makeNoise(cfg.fftSize, 0.5f);
    auto nf = a->analyzeFrame(noise);
    REQUIRE(nf.has_value());
    CHECK(nf->spectral.flatness > 0.35f);
    CHECK(nf->spectral.centroidHz > 6000.0f);
}

TEST_CASE("analyzer HPSS scores sustained sine as harmonic", "[dsp][analyzer]") {
    AnalyzerConfig cfg{};
    cfg.sampleRate = 48000.0f;
    cfg.fftSize = 2048;
    cfg.hopSize = 512;
    auto a = makeAnalyzer(cfg);

    const auto tone = makeSine(cfg.fftSize * 12, cfg.sampleRate, 440.0f, 0.6f);
    std::optional<AudioFeatures> last;
    for (std::size_t pos = 0; pos + 256 <= tone.size(); pos += 256) {
        if (auto f = a->push(std::span<const float>{tone.data() + pos, 256}))
            last = f;
    }
    REQUIRE(last.has_value());
    CHECK(last->harmonicRatio > 0.7f);
    CHECK(last->harmonicEnergy > last->percussiveEnergy);
    CHECK(last->envelopes[BandId::LowMid] > 0.0f);
}

TEST_CASE("analyzer triggers kick onset on low-frequency burst and hat on high burst",
          "[dsp][analyzer]") {
    AnalyzerConfig cfg{};
    cfg.sampleRate = 48000.0f;
    cfg.fftSize = 2048;
    cfg.hopSize = 512;
    auto a = makeAnalyzer(cfg);

    // Silence warmup.
    const std::vector<float> silence(cfg.fftSize, 0.0f);
    for (int i = 0; i < 6; ++i)
        REQUIRE(a->analyzeFrame(silence).has_value());

    // Kick burst (55 Hz).
    const auto kick = makeSine(cfg.fftSize, cfg.sampleRate, 55.0f, 0.9f);
    auto kf = a->analyzeFrame(kick);
    REQUIRE(kf.has_value());
    CHECK(kf->onsets.kick.strength > 0.1f);
    CHECK(kf->onsets.kick.triggered);

    // Return to silence then fire a high-frequency noisy hat burst.
    for (int i = 0; i < 12; ++i)
        REQUIRE(a->analyzeFrame(silence).has_value());

    const auto hat = makeNoise(cfg.fftSize, 0.8f, 99);
    auto hf = a->analyzeFrame(hat);
    REQUIRE(hf.has_value());
    CHECK(hf->onsets.hat.strength > 0.1f);
    CHECK(hf->onsets.hat.triggered);
}

TEST_CASE("analyzer estimates BPM on a steady 120 BPM pulse train", "[dsp][analyzer]") {
    AnalyzerConfig cfg{};
    cfg.sampleRate = 48000.0f;
    cfg.fftSize = 1024;
    cfg.hopSize = 512;
    auto a = makeAnalyzer(cfg);

    constexpr float totalSeconds = 5.0f;
    constexpr float beatPeriodSec = 0.5f; // 120 BPM
    const auto totalSamples = static_cast<std::size_t>(totalSeconds * cfg.sampleRate);
    std::vector<float> track(totalSamples, 0.0f);

    for (float t = 0.0f; t < totalSeconds; t += beatPeriodSec) {
        const auto start = static_cast<std::size_t>(t * cfg.sampleRate);
        const auto len = std::min<std::size_t>(2400, totalSamples - start);
        for (std::size_t i = 0; i < len; ++i) {
            const float env = std::exp(-static_cast<float>(i) / 600.0f);
            track[start + i] +=
                0.9f * env *
                std::sin(2.0f * std::numbers::pi_v<float> * 65.0f * static_cast<float>(i) /
                         cfg.sampleRate);
        }
    }

    std::optional<AudioFeatures> last;
    for (std::size_t pos = 0; pos + cfg.hopSize <= track.size(); pos += cfg.hopSize) {
        if (auto f = a->push(std::span<const float>{track.data() + pos, cfg.hopSize}))
            last = f;
    }
    REQUIRE(last.has_value());
    CHECK(last->beat.bpm == Catch::Approx(120.0f).margin(10.0f));
    CHECK(last->beat.confidence > 0.1f);
    CHECK(last->beat.phase >= 0.0f);
    CHECK(last->beat.phase < 1.0f);
}

TEST_CASE("analyzer validates analyzeFrame size and reset clears state", "[dsp][analyzer]") {
    auto a = makeAnalyzer();
    std::vector<float> shortFrame(128, 0.0f);
    CHECK_FALSE(a->analyzeFrame(shortFrame).has_value());

    const auto tone = makeSine(a->config().fftSize, a->config().sampleRate, 1000.0f, 0.5f);
    REQUIRE(a->analyzeFrame(tone).has_value());
    CHECK(a->latest().frameIndex == 0);
    CHECK(a->latest().spectral.rms > 0.0f);

    a->reset();
    CHECK(a->latest().frameIndex == 0);
    CHECK(a->latest().spectral.rms == 0.0f);
}

TEST_CASE("SmartSpectrumAnalyzer responds to silence and sine bursts", "[dsp][analyzer]") {
    SmartSpectrumAnalyzer smart(48, 48000);
    CHECK(smart.bands() == 48);
    CHECK(smart.sampleRate() == 48000);

    const std::vector<float> silence(2048, 0.0f);
    const auto silOut = smart.execute(silence);
    REQUIRE(silOut.size() == 48);
    for (const auto v : silOut)
        CHECK(v == 0);

    const auto tone = makeSine(4096, 48000.0f, 1000.0f, 0.7f);
    const auto toneOut = smart.execute(tone);
    REQUIRE(toneOut.size() == 48);
    const auto peakVal = *std::max_element(toneOut.begin(), toneOut.end());
    CHECK(peakVal > 80);

    smart.reset();
    const auto afterReset = smart.execute(std::span<const float>{});
    REQUIRE(afterReset.size() == 48);
    CHECK(*std::max_element(afterReset.begin(), afterReset.end()) == 0);
}
