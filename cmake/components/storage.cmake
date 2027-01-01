# storage.cmake -- kanariv::storage (SQLite library/engine-state persistence).
# NOTE: statement/transaction/queue/migration/detail/fts/stmt_helpers live in
# src/storage/ (NOT installed) and have no module partitions. Scanning lives in
# kanariv::library (src/library/scan.cpp).
set(KANARIV_STORAGE_MODULE_SOURCES
  modules/kanariv/storage.cppm
  modules/kanariv/storage/core.cppm
  modules/kanariv/storage/maintenance.cppm
  modules/kanariv/storage/search.cppm
  modules/kanariv/storage/smart.cppm
  modules/kanariv/storage/json.cppm
)

set(KANARIV_STORAGE_SOURCES
  src/storage/core.cpp
  src/storage/track_repo.cpp
  src/storage/playlist_repo.cpp
  src/storage/queue_repo.cpp
  src/storage/history_repo.cpp
  src/storage/eq_preset_repo.cpp
  src/storage/engine_api.cpp
  src/storage/state_store.cpp
  src/storage/queue.cpp
  src/storage/search.cpp
  src/storage/smart.cpp
  src/storage/json.cpp
  src/storage/maintenance.cpp
  src/storage/migration.cpp
  src/storage/statement.cpp
  src/storage/transaction.cpp
  src/storage/fts.cpp
  src/storage/stmt_helpers.cpp
)
# INCLUDES third_party/sqlite3: src/storage/*.cpp include <sqlite3.h> from the amalgamation.
kanariv_add_component(storage SOURCES ${KANARIV_STORAGE_SOURCES} MODULE_SOURCES ${KANARIV_STORAGE_MODULE_SOURCES} DEPS kanariv::contracts kanariv::types kanariv::utils PRIVATE_DEPS kanariv::sqlite3 INCLUDES third_party/sqlite3)
kanariv_set_module_warnings(storage)
