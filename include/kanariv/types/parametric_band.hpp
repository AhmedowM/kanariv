#pragma once

/**
 * @file parametric_band.hpp
 * @brief Shared parametric EQ band descriptor reused across engine, player, and IPC layers.
 * @ingroup kanariv_types
 */

#include <string>

namespace kanariv::types {

/**
 * @struct ParametricBand
 * @brief Single biquad EQ band descriptor (peaking, shelf, pass, or notch).
 * @ingroup kanariv_types
 */
struct ParametricBand {
    std::string type{"peaking"}; ///< peaking|lowshelf|highshelf|lowpass|highpass|bandpass|notch
    double frequencyHz{1000.0};
    double q{0.7071067811865476};
    double gainDb{0.0};
    bool enabled{true};
};

} // namespace kanariv::types
