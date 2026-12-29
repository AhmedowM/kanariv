#include <catch2/catch_test_macros.hpp>

#include <cmath>
#include <kanariv/dsp/visualizer.hpp>
#include <numbers>
#include <vector>

using namespace kanariv::dsp::visualizer;

namespace {

std::vector<float> sineWave(std::size_t samples, float freqHz, float sampleRate, float amplitude) {
    std::vector<float> out(samples);
    const float w = 2.0f * std::numbers::pi_v<float> * freqHz / sampleRate;
    for (std::size_t i = 0; i < samples; ++i)
        out[i] = amplitude * std::sin(w * static_cast<float>(i));
    return out;
}

} // namespace

TEST_CASE("VisualizerTracker preset parsing round-trips", "[dsp][visualizer]") {
    CHECK(parseReactivityPreset("calm") == ReactivityPreset::Calm);
    CHECK(parseReactivityPreset("CALM") == ReactivityPreset::Calm);
    CHECK(parseReactivityPreset("balanced") == ReactivityPreset::Balanced);
    CHECK(parseReactivityPreset("punchy") == ReactivityPreset::Punchy);
    CHECK(parseReactivityPreset("unknown") == ReactivityPreset::Balanced);
    CHECK(toString(ReactivityPreset::Calm) == "calm");
    CHECK(toString(ReactivityPreset::Balanced) == "balanced");
    CHECK(toString(ReactivityPreset::Punchy) == "punchy");
}

TEST_CASE("VisualizerTracker silence stays near zero", "[dsp][visualizer]") {
    VisualizerTracker tracker(48000, ReactivityPreset::Balanced);
    std::vector<float> silence(4800, 0.0f);
    const auto sig = tracker.push(silence);
    CHECK(sig.bassEnergy == 0.0f);
    CHECK(sig.bassPunch == 0.0f);
    CHECK(sig.midPunch == 0.0f);
    CHECK(sig.highEnergy == 0.0f);
    CHECK(sig.overallEnergy == 0.0f);
}

TEST_CASE("VisualizerTracker sustained bass drone settles while kick burst punches",
          "[dsp][visualizer]") {
    constexpr std::uint32_t kRate = 48000;
    VisualizerTracker tracker(kRate, ReactivityPreset::Punchy);

    // Feed 3 seconds of sustained 60 Hz drone.
    const auto drone = sineWave(kRate * 3, 60.0f, static_cast<float>(kRate), 0.35f);
    const auto settled = tracker.push(drone);
    CHECK(settled.bassEnergy > 0.2f);
    // Transient punch must have settled close to zero on a steady drone.
    CHECK(settled.bassPunch < 0.05f);

    // Inject a sudden loud 60 Hz kick burst on top of silence/drone.
    const auto kick = sineWave(kRate / 20, 65.0f, static_cast<float>(kRate), 0.95f);
    const auto punched = tracker.push(kick);
    CHECK(punched.bassPunch > settled.bassPunch + 0.15f);
    CHECK(punched.bassPunch <= 1.0f);
}

TEST_CASE("VisualizerTracker treble signal drives highEnergy more than bassEnergy",
          "[dsp][visualizer]") {
    constexpr std::uint32_t kRate = 48000;
    VisualizerTracker tracker(kRate, ReactivityPreset::Balanced);
    const auto hi = sineWave(kRate / 2, 8000.0f, static_cast<float>(kRate), 0.5f);
    const auto sig = tracker.push(hi);
    CHECK(sig.highEnergy > sig.bassEnergy);
}
