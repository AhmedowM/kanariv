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

    // Feed 5 seconds of sustained 60 Hz drone.
    const auto drone = sineWave(kRate * 5, 60.0f, static_cast<float>(kRate), 0.35f);
    const auto settled = tracker.push(drone);
    CHECK(settled.bassEnergy > 0.2f);
    // Transient punch must have settled close to zero on a steady drone.
    CHECK(settled.bassPunch < 0.08f);

    // Inject a sudden loud 60 Hz kick burst on top of the drone.
    const auto kick = sineWave(kRate / 20, 65.0f, static_cast<float>(kRate), 0.95f);
    const auto punched = tracker.push(kick);
    CHECK(punched.bassPunch > settled.bassPunch + 0.15f);
    CHECK(punched.bassPunch <= 1.0f);
}

TEST_CASE("VisualizerTracker repeated kicks during a loud drop keep punching",
          "[dsp][visualizer]") {
    constexpr std::uint32_t kRate = 48000;
    VisualizerTracker tracker(kRate, ReactivityPreset::Punchy);

    // Quiet intro (2s).
    const auto intro = sineWave(kRate * 2, 440.0f, static_cast<float>(kRate), 0.08f);
    (void)tracker.push(intro);

    // Repeating 120 BPM drop: 80 ms kick + 420 ms quiet gap, 10 beats (5s).
    const auto kick = sineWave(static_cast<std::size_t>(kRate * 0.08), 60.0f,
                               static_cast<float>(kRate), 0.85f);
    const auto gap = sineWave(static_cast<std::size_t>(kRate * 0.42), 200.0f,
                              static_cast<float>(kRate), 0.08f);
    std::vector<float> peaks;
    for (int beat = 0; beat < 10; ++beat) {
        const auto hit = tracker.push(kick);
        peaks.push_back(hit.bassPunch);
        (void)tracker.push(gap);
    }
    // Kick #1 AND late kicks (#8, #9, #10) must all stay strongly punchy!
    CHECK(peaks.front() > 0.45f);
    CHECK(peaks[7] > 0.45f);
    CHECK(peaks[8] > 0.45f);
    CHECK(peaks[9] > 0.45f);
}

TEST_CASE("VisualizerTracker treble signal drives highEnergy more than bassEnergy",
          "[dsp][visualizer]") {
    constexpr std::uint32_t kRate = 48000;
    VisualizerTracker tracker(kRate, ReactivityPreset::Balanced);
    const auto hi = sineWave(kRate / 2, 8000.0f, static_cast<float>(kRate), 0.5f);
    const auto sig = tracker.push(hi);
    CHECK(sig.highEnergy > sig.bassEnergy);
}

TEST_CASE("VisualizerTracker Butterworth biquads isolate bass vs treble and stereo push matches mono",
          "[dsp][visualizer]") {
    constexpr std::uint32_t kRate = 48000;
    const auto bassMono = sineWave(kRate / 2, 60.0f, static_cast<float>(kRate), 0.5f);
    std::vector<float> bassStereo(bassMono.size() * 2);
    for (std::size_t i = 0; i < bassMono.size(); ++i) {
        bassStereo[i * 2] = bassMono[i];
        bassStereo[i * 2 + 1] = bassMono[i];
    }

    VisualizerTracker monoTracker(kRate, ReactivityPreset::Balanced);
    VisualizerTracker stereoTracker(kRate, ReactivityPreset::Balanced);
    const auto m = monoTracker.push(bassMono);
    const auto s = stereoTracker.pushInterleavedStereo(bassStereo);

    CHECK(std::fabs(m.bassEnergy - s.bassEnergy) < 1.0e-5f);
    CHECK(std::fabs(m.bassPunch - s.bassPunch) < 1.0e-5f);
    CHECK(m.bassEnergy > 0.3f);
    // 2nd-order Butterworth 4 kHz HPF must strongly reject a 60 Hz sub-bass tone.
    CHECK(m.highEnergy < 0.02f);
}
