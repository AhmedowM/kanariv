# engine.cmake -- kanariv::engine (playback state machine + persistence).
# NOTE: history lives in src/engine/ (NOT installed), no partitions.
set(KANARIV_ENGINE_MODULE_SOURCES
  modules/kanariv/engine.cppm
  modules/kanariv/engine/config.cppm
  modules/kanariv/engine/core.cppm
)
set(KANARIV_ENGINE_SOURCES
  src/engine/engine.cpp
  src/engine/engine_transport.cpp
  src/engine/engine_persistence.cpp
  src/engine/engine_queue.cpp
  src/engine/engine_decode.cpp
  src/engine/history.cpp
)
kanariv_add_component(engine SOURCES ${KANARIV_ENGINE_SOURCES} MODULE_SOURCES ${KANARIV_ENGINE_MODULE_SOURCES} DEPS kanariv::contracts kanariv::types kanariv::utils Threads::Threads PRIVATE_DEPS kanariv::player kanariv::media)
ca_set_module_warnings(engine)

if(KANARIV_BUILD_SHARED)
  kanariv_add_shared_variant(engine)
endif()
