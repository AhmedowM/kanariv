module;
#include <kanariv/storage/search.hpp>

export module kanariv.storage:search;

export namespace kanariv::storage {
using ::kanariv::storage::sanitizeFtsTerm;
using ::kanariv::storage::search;
using ::kanariv::storage::searchFts;
using ::kanariv::storage::searchLike;
} // namespace kanariv::storage
