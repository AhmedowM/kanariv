#include <algorithm>
#include <cavacore.h>
#include <cmath>
#include <kanariv/dsp/cava.hpp>
#include <vector>

namespace kanariv::dsp::cava {

struct CavaAnalyzer::Impl {
    cava_plan* plan{nullptr};
    std::vector<double> in;
    std::vector<double> out;

    Impl(std::uint16_t bands, std::uint32_t sampleRate) {
        const int nBars = std::clamp<int>(bands, 1, 128);
        const unsigned int rate = std::max<unsigned int>(sampleRate, 8000);
        plan = cava_init(nBars, rate, 1, 1, 0.77, 50, 10000);
        if (plan && plan->status != 0) {
            cava_destroy(plan);
            plan = nullptr;
        }
        out.resize(static_cast<std::size_t>(nBars), 0.0);
    }

    ~Impl() {
        if (plan) {
            cava_destroy(plan);
            plan = nullptr;
        }
    }
};

CavaAnalyzer::CavaAnalyzer(std::uint16_t bands, std::uint32_t sampleRate)
    : bands_(std::clamp<std::uint16_t>(bands, 1, 128)),
      sampleRate_(std::max<std::uint32_t>(sampleRate, 8000)),
      impl_(std::make_unique<Impl>(bands_, sampleRate_)) {}

CavaAnalyzer::~CavaAnalyzer() = default;
CavaAnalyzer::CavaAnalyzer(CavaAnalyzer&&) noexcept = default;
CavaAnalyzer& CavaAnalyzer::operator=(CavaAnalyzer&&) noexcept = default;

std::vector<std::uint8_t> CavaAnalyzer::execute(std::span<const float> pcm) {
    std::vector<std::uint8_t> result(bands_, 0);
    if (!impl_ || !impl_->plan || pcm.empty()) {
        return result;
    }
    // Feed a responsive slice (512 samples) so cavacore's integral/gravity filters
    // advance smoothly per frame without overflowing its internal ring.
    const std::size_t feedLen = std::min<std::size_t>(pcm.size(), 512);
    const auto tail = pcm.subspan(pcm.size() - feedLen);
    impl_->in.resize(feedLen);
    for (std::size_t i = 0; i < feedLen; ++i) {
        // cavacore's internal EQ normalization expects 16-bit PCM scale (-32768..32767).
        impl_->in[i] = static_cast<double>(tail[i]) * 32768.0;
    }
    cava_execute(impl_->in.data(), static_cast<int>(feedLen), impl_->out.data(), impl_->plan);
    for (std::size_t i = 0; i < bands_; ++i) {
        const double v = std::clamp(impl_->out[i], 0.0, 1.0);
        result[i] = static_cast<std::uint8_t>(std::lround(v * 255.0));
    }
    return result;
}

} // namespace kanariv::dsp::cava
