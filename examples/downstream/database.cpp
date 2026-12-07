#include <kanariv/storage/storage.hpp>
#include <kanariv/utils/error.hpp>
#include <iostream>

int main() {
    auto result = kanariv::storage::Storage::open(":memory:");
    if (!result) return 1;
    std::cout << "database opened\n";
}
