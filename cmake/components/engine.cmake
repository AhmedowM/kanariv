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
set(_kanariv_engine_private_deps kanariv::player kanariv::media)
if(TARGET kanariv::dsp)
  list(APPEND _kanariv_engine_private_deps kanariv::dsp)
endif()
if(TARGET kanariv::storage)
  list(APPEND _kanariv_engine_private_deps kanariv::storage)
endif()
kanariv_add_component(engine SOURCES ${KANARIV_ENGINE_SOURCES} MODULE_SOURCES ${KANARIV_ENGINE_MODULE_SOURCES} DEPS kanariv::contracts kanariv::types kanariv::utils PRIVATE_DEPS ${_kanariv_engine_private_deps})
if(TARGET kanariv::dsp)
  target_compile_definitions(engine_objects PRIVATE KANARIV_ENABLE_DSP=1)
endif()
if(TARGET kanariv::storage)
  target_compile_definitions(engine_objects PRIVATE KANARIV_ENABLE_DATABASE=1)
endif()
unset(_kanariv_engine_private_deps)
kanariv_set_module_warnings(engine)

