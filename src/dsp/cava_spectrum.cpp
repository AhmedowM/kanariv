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
    std::vector<double> in;
    std::vector<double> out;
    std::deque<double> pending;

    Impl(std::uint16_t bands, std::uint32_t sampleRate) {
        const int nBars = std::clamp<int>(bands, 1, 128);
        const unsigned int rate = std::max<unsigned int>(sampleRate, 8000);
        // Match standalone cava's default linear scaling (config.c:542).
        plan = cava_init(nBars, rate, 1, 1, 0.55, 50, 10000, CAVA_SCALING_LINEAR);
        if (plan && plan->status != 0) {
            cava_destroy(plan);
            std::free(plan);
            plan = nullptr;
        }
        out.resize(static_cast<std::size_t>(nBars), 0.0);
    }

    ~Impl() {
        if (plan) {
            cava_destroy(plan);
            std::free(plan);
            plan = nullptr;
        }
    }
};

namespace {

// Mirrors cava's monstercat neighbor-smoothing filter (cava.c / terminal output).
void applyMonstercat(std::vector<double>& bars) {
    constexpr double kMonstercat = 1.5;
    const std::size_t n = bars.size();
    for (std::size_t i = 0; i < n; ++i) {
        const double val = bars[i];
        if (val <= 0.0) {
            continue;
        }
        for (std::size_t j = 0; j < n; ++j) {
            if (i == j) {
                continue;
            }
            const double dist = static_cast<double>(i > j ? i - j : j - i);
            const double neighbor = val / std::pow(kMonstercat, dist);
            if (bars[j] < neighbor) {
                bars[j] = neighbor;
            }
        }
    }
}

} // namespace

CavaAnalyzer::CavaAnalyzer(std::uint16_t bands, std::uint32_t sampleRate)
    : bands_(std::clamp<std::uint16_t>(bands, 1, 128)),
      sampleRate_(std::max<std::uint32_t>(sampleRate, 8000)),
      impl_(std::make_unique<Impl>(bands_, sampleRate_)) {}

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
    if (impl_->pending.size() >= chunk) {
        while (impl_->pending.size() >= chunk) {
            impl_->in.assign(impl_->pending.begin(),
                             impl_->pending.begin() + static_cast<std::ptrdiff_t>(chunk));
            impl_->pending.erase(impl_->pending.begin(),
                                 impl_->pending.begin() + static_cast<std::ptrdiff_t>(chunk));
            cava_execute(impl_->in.data(), static_cast<int>(chunk), impl_->out.data(), impl_->plan);
        }
    } else if (!impl_->pending.empty()) {
        const std::size_t n = impl_->pending.size();
        impl_->in.assign(impl_->pending.begin(), impl_->pending.end());
        impl_->pending.clear();
        cava_execute(impl_->in.data(), static_cast<int>(n), impl_->out.data(), impl_->plan);
    }

    std::vector<double> smoothed = impl_->out;
    applyMonstercat(smoothed);
    for (std::size_t i = 0; i < bands_; ++i) {
        const double v = std::clamp(smoothed[i], 0.0, 1.0);
        result[i] = static_cast<std::uint8_t>(std::lround(v * 255.0));
    }
    return result;
}

} // namespace kanariv::dsp::cava
