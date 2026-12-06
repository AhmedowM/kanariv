#include "cava_fftw_shim/fftw3.h"

#include <kiss_fftr.h>

#include <cstddef>
#include <cstdlib>
#include <vector>

struct kanariv_fftw_plan_s {
    int n{0};
    double* in{nullptr};
    fftw_complex* out{nullptr};
    kiss_fftr_cfg cfg{nullptr};
    std::vector<kiss_fft_scalar> fin;
    std::vector<kiss_fft_cpx> fout;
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
    // kiss_fftr requires an even transform length >= 2 (cavacore always passes powers of 2).
    if (n < 2 || (n & 1) != 0 || !in || !out) {
        return nullptr;
    }
    kiss_fftr_cfg cfg = kiss_fftr_alloc(n, 0, nullptr, nullptr);
    if (!cfg) {
        return nullptr;
    }
    auto* p = new kanariv_fftw_plan_s{};
    p->n = n;
    p->in = in;
    p->out = out;
    p->cfg = cfg;
    p->fin.resize(static_cast<std::size_t>(n));
    p->fout.resize(static_cast<std::size_t>(n / 2 + 1));
    return p;
}

void fftw_execute(fftw_plan p) {
    if (!p || !p->cfg || !p->in || !p->out) {
        return;
    }
    const auto n = static_cast<std::size_t>(p->n);
    for (std::size_t i = 0; i < n; ++i) {
        p->fin[i] = static_cast<kiss_fft_scalar>(p->in[i]);
    }
    kiss_fftr(p->cfg, p->fin.data(), p->fout.data());
    const auto bins = p->fout.size();
    for (std::size_t i = 0; i < bins; ++i) {
        p->out[i][0] = static_cast<double>(p->fout[i].r);
        p->out[i][1] = static_cast<double>(p->fout[i].i);
    }
}

void fftw_destroy_plan(fftw_plan p) {
    if (p) {
        if (p->cfg) {
            kiss_fftr_free(p->cfg);
        }
        delete p;
    }
}

} // extern "C"
