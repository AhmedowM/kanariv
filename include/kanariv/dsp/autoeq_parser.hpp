#pragma once

/**
 * @file autoeq_parser.hpp
 * @brief Parser for AutoEQ / Equalizer APO `ParametricEQ.txt` profiles.
 * @ingroup kanariv_dsp_eq
 */

#include <kanariv/dsp/eq.hpp>
#include <kanariv/fwd.hpp>
#include <kanariv/utils/error.hpp>
#include <string>
#include <string_view>
#include <vector>

namespace kanariv::dsp::eq {

/**
 * @brief Parsed AutoEQ / Equalizer APO parametric EQ profile.
 * @ingroup kanariv_dsp_eq
 */
struct AutoEqProfile {
    std::string name;
    double preampDb{0.0};
    std::vector<EqBand> bands;
};

/**
 * @brief Parse AutoEQ / Equalizer APO `ParametricEQ.txt` text into an `AutoEqProfile`.
 *
 * Supports:
 * - `Preamp: -6.2 dB` (case-insensitive, optional)
 * - `Filter <N>: ON|OFF <TYPE> Fc <Hz> Hz Gain <dB> dB Q <q>`
 *   where `<TYPE>` is `PK`/`PEAKING`, `LSC`/`LS`/`LOWSHELF`, `HSC`/`HS`/`HIGHSHELF`,
 *   `LP`/`LOWPASS`, `HP`/`HIGHPASS`, `NO`/`NOTCH`, or `BP`/`BANDPASS`.
 *
 * Returns `StatusCode::InvalidArg` if zero valid filters are parsed.
 */
[[nodiscard]] KANARIV_API kanariv::utils::Expected<AutoEqProfile>
parseAutoEqText(std::string_view text, std::string_view defaultName = "AutoEQ");

} // namespace kanariv::dsp::eq
