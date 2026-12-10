module;
#include <compare>
#include <kanariv/contracts/storage.hpp>

export module kanariv.contracts:storage;

export namespace kanariv::contracts {
using ::kanariv::contracts::IPlaybackStateStore;
using ::kanariv::contracts::IQueueStore;
using ::kanariv::contracts::IStore;
using ::kanariv::contracts::Storage;
} // namespace kanariv::contracts
