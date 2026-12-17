module;
#include <kanariv/player/output.hpp>

export module kanariv.player:output;

export namespace kanariv::player {
using ::kanariv::player::AudioOutput;
using ::kanariv::player::AudioOutputConfig;
using ::kanariv::player::enumerateDevices;
} // namespace kanariv::player
