#include <iostream>
#include <memory>
import kanariv.storage;
import kanariv.engine;

int main() {
    auto database = kanariv::storage::Storage::open(":memory:");
    auto engine = kanariv::engine::Engine::create();
    if (!database || !engine) return 1;
    if (auto result = engine.value()->attachStorage(kanariv::storage::makeStorage(
            std::shared_ptr<kanariv::storage::Storage>(std::move(database.value()))));
        !result) return 1;
    std::cout << "module consumer ready\n";
}
