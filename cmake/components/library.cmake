# library.cmake -- kanariv::library (storage-coupled scan and ReplayGain analysis).
# The only component that depends on both media (walk, fingerprints, tags,
# loudness decode) and storage (batched upsert of the discovered rows), so storage itself
# no longer links the decoder stack (W2). Consumers that only need the scan
# entry point depend on kanariv::contracts (ILibraryScanner) instead.
# kanariv::dsp is direct: the analyze pass integrates the per-track album
# block energies itself.
set(KANARIV_LIBRARY_MODULE_SOURCES
  modules/kanariv/library.cppm
  modules/kanariv/library/scan.cppm
  modules/kanariv/library/analyze.cppm
  modules/kanariv/library/loudness.cppm
)
set(_kanariv_library_private_deps kanariv::media kanariv::types)
if(KANARIV_ENABLE_DSP)
  list(APPEND _kanariv_library_private_deps kanariv::dsp)
endif()
kanariv_add_component(library SOURCES src/library/scan.cpp src/library/analyze.cpp src/library/loudness.cpp MODULE_SOURCES ${KANARIV_LIBRARY_MODULE_SOURCES} DEPS kanariv::contracts kanariv::storage kanariv::utils PRIVATE_DEPS ${_kanariv_library_private_deps})
if(KANARIV_ENABLE_DSP)
  target_compile_definitions(library_objects PRIVATE KANARIV_ENABLE_DSP=1)
endif()
unset(_kanariv_library_private_deps)
kanariv_set_module_warnings(library)

