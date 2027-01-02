#pragma once

/**
 * @file dsp.hpp
 * @brief Umbrella header for the kanariv.dsp module.
 * @ingroup kanariv_dsp
 * @defgroup kanariv_dsp kanariv dsp
 *
 * Signal processing over float sample blocks, independent of where the samples
 * came from:
 * - FFT plans (real and complex) with windowing helpers
 * - Real-time multi-feature audio analysis (bands, onsets, HPSS, descriptors, beat)
 * - Biquad filters, 10-band graphic EQ, parametric EQ, and soft limiter
 * - Bauer bs2b headphone crossfeed, WSOLA time-stretching, and waveform overview peaks
 * - EBU R128 integrated loudness and true peak (ReplayGain 2.0)
 *
 * `kanariv::media` stays the file/descriptor side (read, decode, tags, scan)
 * and depends on this module when it needs analysis, not the other way round.
 */

#include <kanariv/dsp/analyzer.hpp>
#include <kanariv/dsp/autoeq_parser.hpp>
#include <kanariv/dsp/crossfeed.hpp>
#include <kanariv/dsp/effects.hpp>
#include <kanariv/dsp/eq.hpp>
#include <kanariv/dsp/fft.hpp>
#include <kanariv/dsp/silence_detector.hpp>
#include <kanariv/dsp/visualizer.hpp>
#include <kanariv/dsp/loudness.hpp>
#include <kanariv/dsp/timestretch.hpp>
#include <kanariv/dsp/waveform.hpp>
