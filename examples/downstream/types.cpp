#include <iostream>
#include <kanariv/engine/config.hpp>
#include <kanariv/types/storage.hpp>

int main() {
    kanariv::types::TrackRow track;
    track.title = "An in-memory track";
    track.artist = "kanariv";
    kanariv::engine::EngineConfig config;
    config.pollMs = 25;
    std::cout << track.title << " (" << config.pollMs << " ms)\n";
}
