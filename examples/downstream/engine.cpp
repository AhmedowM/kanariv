#include <iostream>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/utils/error.hpp>

int main() {
    kanariv::engine::EngineConfig config;
    config.pollMs = 25;
    std::cout << "engine poll interval=" << config.pollMs << " ms\n";
}
