# daemon.cmake -- the kanarivd daemon executable (kanariv.exe is built by Rust kanariv-cli).

if(KANARIV_BUILD_CLI)
function(_kanariv_configure_daemon_exe tgt)
  kanariv_set_warnings(${tgt})
  if(MSVC AND KANARIV_BUILD_SHARED)
    target_compile_options(${tgt} PRIVATE /wd4251 /wd4275)
  endif()
  kanariv_set_module_warnings(${tgt})
  kanariv_apply_extra_flags(${tgt})
  target_link_options(${tgt} PRIVATE $<$<AND:$<CXX_COMPILER_ID:GNU>,$<PLATFORM_ID:Windows>>:-Wl,--allow-multiple-definition>)
  if(MSVC)
    target_link_options(${tgt} PRIVATE /INCREMENTAL:NO)
  endif()
  if(CMAKE_CXX_COMPILER_ID STREQUAL "GNU" AND WIN32 AND NOT KANARIV_ENABLE_SANITIZERS)
    target_link_options(${tgt} PRIVATE -static-libgcc -static-libstdc++)
  endif()
  if(KANARIV_ENABLE_SANITIZERS)
    kanariv_apply_sanitizers(${tgt})
  endif()
endfunction()

# kanarivd executable -- headless daemon hosting kanariv.dll (or static core).
add_executable(kanarivd
  daemon/main.cpp
)
target_include_directories(kanarivd PRIVATE
  daemon
  ${CMAKE_CURRENT_BINARY_DIR}/include
  ${CMAKE_CURRENT_SOURCE_DIR}/include)
if(KANARIV_BUILD_SHARED)
  target_link_libraries(kanarivd PRIVATE kanariv::sdk)
else()
  target_link_libraries(kanarivd PRIVATE kanariv::service kanariv::config kanariv::utils)
  if(KANARIV_ENABLE_DATABASE)
    target_link_libraries(kanarivd PRIVATE kanariv::library kanariv::storage)
  endif()
endif()
if(KANARIV_ENABLE_DATABASE)
  target_compile_definitions(kanarivd PRIVATE KANARIV_ENABLE_DATABASE=1)
endif()
_kanariv_configure_daemon_exe(kanarivd)
endif()
