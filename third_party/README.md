# Vendor Directory -- Provenance Manifest

Machine-readable metadata (versions and pinned commits) lives in [`versions.json`](versions.json).

Layout convention:
- Multi-file libraries live in `third_party/<lib_name>/`
- Single-header libraries live directly at `third_party/<lib_name>.h`

| Library | Path | Upstream URL | Version / Commit | Date | License |
|---------|------|--------------|------------------|------|---------|
| sqlite3 | `third_party/sqlite3/` | https://sqlite.org | 3.55.0 | 2026-12 | Public Domain |
| blake3 | `third_party/blake3/` | https://github.com/BLAKE3-team/BLAKE3 | 1.8.9 | 2026-12 | Apache-2.0 / CC0-1.0 |
| miniaudio | `third_party/miniaudio.h` | https://github.com/mackron/miniaudio | 0.11.26 | 2026-12 | MIT |
| kissfft | `third_party/kissfft/` | https://github.com/mborgerding/kissfft | 131.1.0 | 2021-10-05 | BSD-3-Clause |
| cavacore | `third_party/cavacore/` | https://github.com/karlstav/cava | `73496b1f` | 2026-12 | MIT |
| signalsmith-stretch | `third_party/signalsmith-stretch/` | https://github.com/Signalsmith-Audio/signalsmith-stretch | 1.3.2 (`88061fd4`) | 2026-12 | MIT |
| signalsmith-linear | `third_party/signalsmith-stretch/signalsmith-linear/` | https://github.com/Signalsmith-Audio/linear | `7bb1c8f3` | 2026-12 | MIT |

## Notes

- **sqlite3**: Amalgamation source from SQLite 3.55.0 (`sqlite3.c`, `sqlite3.h`). Public Domain / Zero-clause BSD.
- **blake3**: BLAKE3 reference implementation v1.8.9 (`blake3.c`, `blake3.h`, `blake3_dispatch.c`, `blake3_impl.h`, `blake3_portable.c`). Built portable-only via `BLAKE3_NO_AVX512`, `BLAKE3_NO_AVX2`, `BLAKE3_NO_SSE41`, `BLAKE3_NO_SSE2`, `BLAKE3_USE_NEON=0`. Licensed under Apache-2.0 OR CC0-1.0.
- **miniaudio**: Single-header audio library v0.11.26. Licensed under MIT.
- **kissfft**: KissFFT v131.1.0 (tag `131.1.0`), float build (`FIXED_POINT`/`USE_SIMD` unset). Built STATIC and linked PRIVATE into `kanariv::dsp`; no installed header includes it. Licensed under BSD-3-Clause (see `third_party/kissfft/COPYING`).
- **cavacore**: Core spectrum DSP (`cavacore.c`, `cavacore.h`) from `karlstav/cava`, backed by kanariv's KissFFT-based `fftw3.h` shim. Built STATIC and linked PRIVATE into `kanariv::dsp`. Licensed under MIT (see `third_party/cavacore/LICENSE`).
- **signalsmith-stretch & signalsmith-linear**: Pure C++ header-only phase-vocoder time-stretcher (`signalsmith-stretch.h`) and its core FFT/STFT helper headers (`approx.h`, `fft.h`, `linear.h`, `stft.h`; unused `platform/` adapters removed). Included PRIVATE by `dsp_objects` only; no installed header includes it. Licensed under MIT (see `LICENSE.txt` in each directory).
