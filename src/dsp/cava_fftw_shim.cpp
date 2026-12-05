#include "cava_fftw_shim/fftw3.h"

#include <complex>
#include <cstdlib>
#include <kanariv/dsp/fft.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>
#include <span>
#include <vector>

struct kanariv_fftw_plan_s {
    int n{0};
    double* in{nullptr};
    fftw_complex* out{nullptr};
    std::unique_ptr<kanariv::dsp::fft::FftPlan> plan;
    std::vector<float> fin;
    std::vector<std::complex<float>> fout;
};

extern "C" {

double* fftw_alloc_real(size_t n) {
    return static_cast<double*>(std::calloc(n == 0 ? 1 : n, sizeof(double)));
}

fftw_complex* fftw_alloc_complex(size_t n) {
    return static_cast<fftw_complex*>(std::calloc(n == 0 ? 1 : n, sizeof(fftw_complex)));
}

void fftw_free(void* p) {
    std::free(p);
}

fftw_plan fftw_plan_dft_r2c_1d(int n, double* in, fftw_complex* out, unsigned /*flags*/) {
    if (n < 2 || !in || !out) {
        return nullptr;
    }
    auto created = kanariv::dsp::fft::FftPlan::createR2C(static_cast<std::size_t>(n));
    if (!created) {
        return nullptr;
    }
    auto* p = new kanariv_fftw_plan_s{};
    p->n = n;
    p->in = in;
    p->out = out;
    p->plan = std::move(*created);
    p->fin.resize(static_cast<std::size_t>(n));
    p->fout.resize(p->plan->outputBins());
    return p;
}

void fftw_execute(fftw_plan p) {
    if (!p || !p->plan || !p->in || !p->out) {
        return;
    }
    const auto n = static_cast<std::size_t>(p->n);
    for (std::size_t i = 0; i < n; ++i) {
        p->fin[i] = static_cast<float>(p->in[i]);
    }
    if (!p->plan->executeR2C(p->fin, p->fout)) {
        return;
    }
    const auto bins = p->fout.size();
    for (std::size_t i = 0; i < bins; ++i) {
        p->out[i][0] = static_cast<double>(p->fout[i].real());
        p->out[i][1] = static_cast<double>(p->fout[i].imag());
    }
}

void fftw_destroy_plan(fftw_plan p) {
    delete p;
}

} // extern "C"
