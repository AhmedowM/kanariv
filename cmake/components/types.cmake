# types.cmake -- kanariv::types (dependency-free wire + record value types).
set(KANARIV_TYPES_MODULE_SOURCES
  modules/kanariv/types.cppm
  modules/kanariv/types/wire.cppm
  modules/kanariv/types/status.cppm
  modules/kanariv/types/format.cppm
  modules/kanariv/types/record.cppm
  modules/kanariv/types/command.cppm
  modules/kanariv/types/result.cppm
  modules/kanariv/types/storage.cppm
  modules/kanariv/types/engine.cppm
)
kanariv_add_header_component(types MODULE_SOURCES ${KANARIV_TYPES_MODULE_SOURCES})
