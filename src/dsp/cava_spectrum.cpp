#include <algorithm>
#include <cavacore.h>
#include <cmath>
#include <cstdlib>
#include <deque>
#include <kanariv/dsp/cava.hpp>
#include <vector>

namespace kanariv::dsp::cava {

struct CavaAnalyzer::Impl {
    cava_plan* plan{nullptr};
    bool stereo{false};
    int barsPerChannel{0};
    std::vector<double> in;
    std::vector<double> out;
    std::deque<double> pending;

    Impl(std::uint16_t bands, std::uint32_t sampleRate, bool useStereo) : stereo(useStereo) {
        const int totalBars = std::clamp<int>(bands, 1, 128);
        const int channels = (stereo && totalBars >= 2) ? 2 : 1;
        stereo = (channels == 2);
        barsPerChannel = stereo ? (totalBars / 2) : totalBars;
        const unsigned int rate = std::max<unsigned int>(sampleRate, 8000);
        // Match standalone cava's defaults: linear scaling (config.c:542),
        // noise_reduction = 0.77 (config.c:856), 50..10000 Hz, autosens = 1.
        plan = cava_init(barsPerChannel, rate, channels, 1, 0.77, 50, 10000, CAVA_SCALING_LINEAR);
        if (plan && plan->status != 0) {
            cava_destroy(plan);
            std::free(plan);
            plan = nullptr;
        }
        out.resize(static_cast<std::size_t>(barsPerChannel * channels), 0.0);
    }

    ~Impl() {
        if (plan) {
            cava_destroy(plan);
            std::free(plan);
            plan = nullptr;
        }
    }
};

CavaAnalyzer::CavaAnalyzer(std::uint16_t bands, std::uint32_t sampleRate, bool stereo)
    : bands_(std::clamp<std::uint16_t>(bands, 1, 128)),
      sampleRate_(std::max<std::uint32_t>(sampleRate, 8000)),
      stereo_(stereo && bands_ >= 2),
      impl_(std::make_unique<Impl>(bands_, sampleRate_, stereo_)) {}

CavaAnalyzer::~CavaAnalyzer() = default;
CavaAnalyzer::CavaAnalyzer(CavaAnalyzer&&) noexcept = default;
CavaAnalyzer& CavaAnalyzer::operator=(CavaAnalyzer&&) noexcept = default;

std::vector<std::uint8_t> CavaAnalyzer::execute(std::span<const float> pcm) {
    std::vector<std::uint8_t> result(bands_, 0);
    if (!impl_ || !impl_->plan) {
        return result;
    }

    // Queue drained samples and feed steady ~60fps chunks (rate / 60) so cavacore's
    // internal framerate and gravity_mod stay consistent despite IPC poll jitter.
    // Partial chunks are held until a full chunk accumulates (never fed short).
    for (float s : pcm) {
        impl_->pending.push_back(static_cast<double>(s) * 32768.0);
    }
    const std::size_t maxPending = static_cast<std::size_t>(sampleRate_) / 6;
    if (impl_->pending.size() > maxPending) {
        impl_->pending.erase(impl_->pending.begin(),
                             impl_->pending.begin() +
                                 static_cast<std::ptrdiff_t>(impl_->pending.size() - maxPending));
    }

    const std::size_t chunk = std::max<std::size_t>(sampleRate_ / 60, 256);
    while (impl_->pending.size() >= chunk) {
        impl_->in.assign(impl_->pending.begin(),
                         impl_->pending.begin() + static_cast<std::ptrdiff_t>(chunk));
        impl_->pending.erase(impl_->pending.begin(),
                             impl_->pending.begin() + static_cast<std::ptrdiff_t>(chunk));
        cava_execute(impl_->in.data(), static_cast<int>(chunk), impl_->out.data(), impl_->plan);
    }

    // Official cava defaults to monstercat = 0 (disabled, config.c:854).
    for (std::size_t i = 0; i < bands_ && i < impl_->out.size(); ++i) {
        const double v = std::clamp(impl_->out[i], 0.0, 1.0);
        result[i] = static_cast<std::uint8_t>(std::lround(v * 255.0));
    }
    return result;
}

std::vector<std::uint8_t> CavaAnalyzer::executeStereo(std::span<const float> interleavedStereo) {
    std::vector<std::uint8_t> result(bands_, 0);
    if (!impl_ || !impl_->plan) {
        return result;
    }
    if (!impl_->stereo) {
        // Fallback when bands_ < 2: average to mono.
        std::vector<float> mono;
        mono.reserve(interleavedStereo.size() / 2);
        for (std::size_t i = 0; i + 1 < interleavedStereo.size(); i += 2) {
            mono.push_back(0.5f * (interleavedStereo[i] + interleavedStereo[i + 1]));
        }
        return execute(mono);
    }

    // Queue interleaved L/R samples and feed steady ~60fps stereo chunks.
    const std::size_t usable = interleavedStereo.size() & ~std::size_t{1};
    for (std::size_t i = 0; i < usable; ++i) {
        impl_->pending.push_back(static_cast<double>(interleavedStereo[i]) * 32768.0);
    }
    const std::size_t maxPending = (static_cast<std::size_t>(sampleRate_) / 6) * 2;
    if (impl_->pending.size() > maxPending) {
        const std::size_t drop = (impl_->pending.size() - maxPending) & ~std::size_t{1};
        impl_->pending.erase(impl_->pending.begin(),
                             impl_->pending.begin() + static_cast<std::ptrdiff_t>(drop));
    }

    const std::size_t chunk = std::max<std::size_t>(sampleRate_ / 60, 256) * 2;
    while (impl_->pending.size() >= chunk) {
        impl_->in.assign(impl_->pending.begin(),
                         impl_->pending.begin() + static_cast<std::ptrdiff_t>(chunk));
        impl_->pending.erase(impl_->pending.begin(),
                             impl_->pending.begin() + static_cast<std::ptrdiff_t>(chunk));
        cava_execute(impl_->in.data(), static_cast<int>(chunk), impl_->out.data(), impl_->plan);
    }

    // Mirror stereo channels around the center exactly like official cava (cava.c:1517-1531):
    //   Left half  [0..half-1]: reversed (highs -> bass at center)
    //   Right half [half..2*half-1]: forward (bass at center -> highs)
    const std::size_t half = static_cast<std::size_t>(impl_->barsPerChannel);
    for (std::size_t n = 0; n < half; ++n) {
        const double l = std::clamp(impl_->out[half - n - 1], 0.0, 1.0);
        const double r = std::clamp(impl_->out[half + n], 0.0, 1.0);
        result[n] = static_cast<std::uint8_t>(std::lround(l * 255.0));
        result[half + n] = static_cast<std::uint8_t>(std::lround(r * 255.0));
    }
    return result;
}

} // namespace kanariv::dsp::cava
