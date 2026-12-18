# utils.cmake -- kanariv::utils (core utilities over kanariv::types).
set(KANARIV_UTILS_MODULE_SOURCES
  modules/kanariv/utils.cppm
  modules/kanariv/utils/status_format.cppm
  modules/kanariv/utils/error.cppm
  modules/kanariv/utils/log.cppm
  modules/kanariv/utils/json.cppm
  modules/kanariv/utils/math.cppm
  modules/kanariv/utils/parse.cppm
  modules/kanariv/utils/ring.cppm
  modules/kanariv/utils/print.cppm
  modules/kanariv/utils/thread.cppm
  modules/kanariv/version.cppm
  modules/kanariv/utils/generator.cppm
  modules/kanariv/utils/record_json.cppm
)

set(KANARIV_UTILS_SOURCES
  src/utils/error.cpp
  src/utils/json.cpp
  src/utils/log.cpp
  src/utils/log_sink.cpp
  # Shared Track <-> Json codec (storage export/import + ipc wire). It includes the
  # header-only kanariv::types records, so no extra link dependency is added.
  src/utils/record_json.cpp
  src/utils/thread.cpp
  src/utils/version_info.cpp
)
# Glaze is scoped privately to this component: src/utils/json.cpp is the only
# TU that includes <glaze/json.hpp> (KANARIV_JSON_PRIVATE_INCLUDE, see root CMakeLists).
kanariv_add_component(utils SOURCES ${KANARIV_UTILS_SOURCES} MODULE_SOURCES ${KANARIV_UTILS_MODULE_SOURCES} DEPS kanariv::types Threads::Threads INCLUDES ${KANARIV_JSON_PRIVATE_INCLUDE})
kanariv_set_module_warnings(utils)
