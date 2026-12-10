add_executable(kanariv_wasm exports.cpp)
set_target_properties(kanariv_wasm PROPERTIES
  OUTPUT_NAME "kanariv_cpp"
  SUFFIX ".js"
)
target_link_libraries(kanariv_wasm PRIVATE
  kanariv::service
  kanariv::engine
  kanariv::player
  kanariv::media
  kanariv::utils
)
foreach(_wasm_opt_dep IN ITEMS kanariv::ipc kanariv::storage kanariv::dsp)
  if(TARGET ${_wasm_opt_dep})
    target_link_libraries(kanariv_wasm PRIVATE ${_wasm_opt_dep})
  endif()
endforeach()
unset(_wasm_opt_dep)
target_compile_features(kanariv_wasm PRIVATE cxx_std_23)
set(_kanariv_wasm_exports
  "'_malloc'" "'_free'"
  "'_kanariv_build_info_json'"
  "'_kanariv_wasm_init'" "'_kanariv_wasm_shutdown'"
  "'_kanariv_wasm_probe_memory'" "'_kanariv_wasm_register_memory_track'"
  "'_kanariv_wasm_status_json'" "'_kanariv_wasm_status_struct'"
  "'_kanariv_wasm_tick'" "'_kanariv_wasm_play'" "'_kanariv_wasm_pause'"
  "'_kanariv_wasm_stop'" "'_kanariv_wasm_resume'" "'_kanariv_wasm_next'"
  "'_kanariv_wasm_prev'" "'_kanariv_wasm_seek'" "'_kanariv_wasm_set_volume'"
  "'_kanariv_wasm_spectrum'"
)
if(KANARIV_ENABLE_IPC)
  list(APPEND _kanariv_wasm_exports "'_kanariv_wasm_dispatch_json'")
endif()
string(JOIN "," _kanariv_wasm_exports_csv ${_kanariv_wasm_exports})
target_link_options(kanariv_wasm PRIVATE
  "-lidbfs.js"
  "-sMODULARIZE=1"
  "-sEXPORT_NAME=createKanarivCppModule"
  "-sALLOW_MEMORY_GROWTH=1"
  "-sEXIT_RUNTIME=0"
  "-sEXPORTED_FUNCTIONS=[${_kanariv_wasm_exports_csv}]"
  "-sEXPORTED_RUNTIME_METHODS=['ccall','cwrap','UTF8ToString','stringToUTF8','HEAPU8','FS','IDBFS']"
)
unset(_kanariv_wasm_exports)
unset(_kanariv_wasm_exports_csv)
if(KANARIV_WASM_PTHREADS)
  target_link_options(kanariv_wasm PRIVATE "-sPTHREAD_POOL_SIZE=4")
endif()
kanariv_apply_extra_flags(kanariv_wasm)
