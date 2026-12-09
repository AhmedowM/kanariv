#include <kanariv/contracts/storage.hpp>
#include <type_traits>

static_assert(std::is_abstract_v<kanariv::contracts::IQueueStore>);
static_assert(std::is_abstract_v<kanariv::contracts::IPlaybackStateStore>);

int main() {}
