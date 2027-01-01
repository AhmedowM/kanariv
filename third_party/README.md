# Vendor Directory -- Provenance Manifest

| File | Upstream URL | Version/Tag | Date | License |
|------|--------------|-------------|------|---------|
| sqlite3.c, sqlite3.h | https://sqlite.org | 3.55.0 | 2026-12 | Public Domain |
| blake3.c, blake3.h, blake3_dispatch.c, blake3_impl.h, blake3_portable.c | https://github.com/BLAKE3-team/BLAKE3 | 1.8.9 | 2026-12 | Apache-2.0 / CC0 |
| miniaudio.h | https://github.com/mackron/miniaudio | 0.11.26 | 2026-12 | MIT |
| kissfft/kiss_fft.c, kiss_fft.h, kiss_fft_log.h, _kiss_fft_guts.h, kiss_fftr.c, kiss_fftr.h | https://github.com/mborgerding/kissfft | 131.1.0 | 2021-10-05 | BSD-3-Clause |
| cavacore/cavacore.c, cavacore.h, LICENSE | https://github.com/karlstav/cava | 73496b1f5fc67dbfced5da278e685fc7991226d9 | 2026-12 | MIT |
| signalsmith-stretch/signalsmith-stretch.h, LICENSE.txt | https://github.com/Signalsmith-Audio/signalsmith-stretch | 88061fd4eda56a2353c5d65c74aa3f4ccf76f9da (v1.3.2) | 2026-12 | MIT |
| signalsmith-stretch/signalsmith-linear/*.h, LICENSE.txt | https://github.com/Signalsmith-Audio/linear | 7bb1c8f36794d6980080ce817c91f8da8fe56a66 | 2026-12 | MIT |

## Notes

- **sqlite3**: Amalgamation source from SQLite 3.55.0. Public Domain / Zero-clause BSD.
- **blake3**: BLAKE3 reference implementation v1.8.9 (`blake3.c`, `blake3.h`, `blake3_dispatch.c`, `blake3_impl.h`, and `blake3_portable.c`). Built portable-only via `BLAKE3_NO_AVX512`, `BLAKE3_NO_AVX2`, `BLAKE3_NO_SSE41`, `BLAKE3_NO_SSE2`, `BLAKE3_USE_NEON=0`. Licensed under Apache-2.0 OR CC0-1.0.
- **miniaudio**: Single-header audio library v0.11.26. Licensed under MIT.
- **kissfft**: KissFFT v131.1.0 (tag `131.1.0`), float build (`FIXED_POINT`/`USE_SIMD` unset). Only the core real/complex transforms are vendored; the `tools/` helpers are not. Built STATIC and linked PRIVATE into `kanariv::dsp`; no installed header includes it. Licensed under BSD-3-Clause (see `third_party/kissfft/COPYING`).
- **cavacore**: Core spectrum DSP (`cavacore.c`, `cavacore.h`) from `karlstav/cava`, backed by kanariv's KissFFT-based `fftw3.h` shim. Built STATIC and linked PRIVATE into `kanariv::dsp`. Licensed under MIT (see `third_party/cavacore/LICENSE`).
- **signalsmith-stretch & signalsmith-linear**: Header-only phase-vocoder time-stretcher (`signalsmith-stretch.h`) and its FFT/STFT helper headers (`signalsmith-linear/*.h`). Included PRIVATE by `dsp_objects` only; no installed header includes it. Licensed under MIT (see `LICENSE.txt` in each directory).