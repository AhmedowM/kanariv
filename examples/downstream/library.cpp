#include <iostream>
#include <kanariv/storage/storage.hpp>
#include <kanariv/engine/config.hpp>
#include <kanariv/engine/engine.hpp>
#include <kanariv/utils/error.hpp>
#include <memory>

int main() {
    auto database = kanariv::storage::Storage::open(":memory:");
    if (!database)
        return 1;
    kanariv::engine::EngineConfig engineConfig;
    engineConfig.pollMs = 25;
    std::cout << "database plus engine configuration ready: " << engineConfig.pollMs << " ms\n";
}
