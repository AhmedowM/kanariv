# Rust workspace integration:
#
#   KANARIV_USE_RUST_BACKEND=ON  builds the unified Rust backend (`kanariv.dll` /
#                                `libkanariv.so` / `libkanariv.dylib` + `kanariv`
#                                / `kanarivd` executables) over the C++ audio/media
#                                core (`utils..engine`), staging outputs into
#                                `${CMAKE_BINARY_DIR}` and adding install/CTest rules.
#
#   KANARIV_ENABLE_TUI=ON        embeds `kanariv-tui-ffi` into the C++ `kanariv`
#                                executable when KANARIV_USE_RUST_BACKEND=OFF.

find_program(CARGO_EXECUTABLE cargo)
if(NOT CARGO_EXECUTABLE)
  message(FATAL_ERROR
    "KANARIV_USE_RUST_BACKEND/KANARIV_ENABLE_TUI require cargo on PATH "
    "(install the Rust toolchain or disable the options)")
endif()

set(KANARIV_RUST_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/target")
set(KANARIV_RUST_CARGO_ENV
  ${CMAKE_COMMAND} -E env "CARGO_TARGET_DIR=${KANARIV_RUST_TARGET_DIR}")

set(KANARIV_RUST_WORKSPACE_FILES
  "${CMAKE_CURRENT_SOURCE_DIR}/Cargo.toml"
  "${CMAKE_CURRENT_SOURCE_DIR}/Cargo.lock"
  "${CMAKE_CURRENT_SOURCE_DIR}/rust-toolchain.toml")

if(CMAKE_BUILD_TYPE STREQUAL "Debug")
  set(_kanariv_cargo_profile_dir "debug")
  set(_kanariv_cargo_profile_flags)
elseif(CMAKE_BUILD_TYPE STREQUAL "MinSizeRel")
  if(CMAKE_INTERPROCEDURAL_OPTIMIZATION)
    set(_kanariv_cargo_profile_dir "minsize-lto")
    set(_kanariv_cargo_profile_flags "--profile" "minsize-lto")
  else()
    set(_kanariv_cargo_profile_dir "minsize")
    set(_kanariv_cargo_profile_flags "--profile" "minsize")
  endif()
else()
  if(CMAKE_INTERPROCEDURAL_OPTIMIZATION)
    set(_kanariv_cargo_profile_dir "release-lto")
    set(_kanariv_cargo_profile_flags "--profile" "release-lto")
  else()
    set(_kanariv_cargo_profile_dir "release")
    set(_kanariv_cargo_profile_flags "--release")
  endif()
endif()

if(KANARIV_USE_RUST_BACKEND)

  set(_kanariv_cargo_target_flags)
  set(_kanariv_cargo_target_env)
  set(_kanariv_cargo_profile_root "${KANARIV_RUST_TARGET_DIR}/${_kanariv_cargo_profile_dir}")
  if(ANDROID)
    if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
      set(_kanariv_rust_target "aarch64-linux-android")
      set(_kanariv_ndk_triple "aarch64-linux-android")
    elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "armeabi-v7a")
      set(_kanariv_rust_target "armv7-linux-androideabi")
      set(_kanariv_ndk_triple "armv7a-linux-androideabi")
    elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "x86_64")
      set(_kanariv_rust_target "x86_64-linux-android")
      set(_kanariv_ndk_triple "x86_64-linux-android")
    elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "x86")
      set(_kanariv_rust_target "i686-linux-android")
      set(_kanariv_ndk_triple "i686-linux-android")
    else()
      message(FATAL_ERROR "Unsupported Android ABI for Rust backend: ${CMAKE_ANDROID_ARCH_ABI}")
    endif()
    get_filename_component(_kanariv_ndk_bin "${CMAKE_C_COMPILER}" DIRECTORY)
    set(_kanariv_ndk_ext "")
    if(CMAKE_HOST_WIN32)
      set(_kanariv_ndk_ext ".cmd")
    endif()
    set(_kanariv_ndk_api "${ANDROID_PLATFORM_LEVEL}")
    if(NOT _kanariv_ndk_api AND DEFINED ANDROID_NATIVE_API_LEVEL)
      string(REGEX REPLACE "^android-" "" _kanariv_ndk_api "${ANDROID_NATIVE_API_LEVEL}")
    endif()
    if(NOT _kanariv_ndk_api)
      set(_kanariv_ndk_api "${CMAKE_SYSTEM_VERSION}")
    endif()
    set(_kanariv_ndk_cc "${_kanariv_ndk_bin}/${_kanariv_ndk_triple}${_kanariv_ndk_api}-clang${_kanariv_ndk_ext}")
    set(_kanariv_ndk_cxx "${_kanariv_ndk_bin}/${_kanariv_ndk_triple}${_kanariv_ndk_api}-clang++${_kanariv_ndk_ext}")
    string(REPLACE "-" "_" _kanariv_rust_target_lower "${_kanariv_rust_target}")
    string(TOUPPER "${_kanariv_rust_target_lower}" _kanariv_rust_target_upper)
    set(_kanariv_cargo_target_flags "--target" "${_kanariv_rust_target}")
    set(_kanariv_cargo_profile_root "${KANARIV_RUST_TARGET_DIR}/${_kanariv_rust_target}/${_kanariv_cargo_profile_dir}")
    set(_kanariv_cargo_target_env
      "CC_${_kanariv_rust_target_lower}=${_kanariv_ndk_cc}"
      "CXX_${_kanariv_rust_target_lower}=${_kanariv_ndk_cxx}"
      "AR_${_kanariv_rust_target_lower}=${CMAKE_AR}"
      "CARGO_TARGET_${_kanariv_rust_target_upper}_LINKER=${_kanariv_ndk_cc}")
  elseif(EMSCRIPTEN)
    set(_kanariv_rust_target "wasm32-unknown-emscripten")
    set(_kanariv_cargo_target_flags "--target" "${_kanariv_rust_target}")
    set(_kanariv_cargo_profile_root "${KANARIV_RUST_TARGET_DIR}/${_kanariv_rust_target}/${_kanariv_cargo_profile_dir}")
    set(_kanariv_cargo_target_env
      "CC_wasm32_unknown_emscripten=${CMAKE_C_COMPILER}"
      "CXX_wasm32_unknown_emscripten=${CMAKE_CXX_COMPILER}"
      "AR_wasm32_unknown_emscripten=${CMAKE_AR}"
      "CARGO_TARGET_WASM32_UNKNOWN_EMSCRIPTEN_LINKER=${CMAKE_C_COMPILER}")
  endif()

  set(_kanariv_rust_backend_env
    ${CMAKE_COMMAND} -E env
      "CARGO_TARGET_DIR=${KANARIV_RUST_TARGET_DIR}"
      "KANARIV_CPP_BUILD_DIR=${CMAKE_BINARY_DIR}"
      ${_kanariv_cargo_target_env})

  set(_kanariv_core_deps
    utils_static
    config_static
    dsp_static
    media_static
    player_static
    engine_static
    blake3
    kissfft
    cavacore)

  # Rust's linker (cc/ld.bfd/link.exe/Apple ld64) cannot consume cross-compiler
  # LTO bitcode/GIMPLE/MSVC-/GL objects stored in C++ static archives, so keep
  # the static C++ component archives as native object files.
  foreach(_comp IN LISTS KANARIV_COMPONENTS)
    foreach(_suffix IN ITEMS objects static)
      if(TARGET "${_comp}_${_suffix}")
        set_target_properties("${_comp}_${_suffix}" PROPERTIES
          INTERPROCEDURAL_OPTIMIZATION OFF)
      endif()
    endforeach()
  endforeach()
  foreach(_vend IN ITEMS blake3 kissfft cavacore)
    if(TARGET "${_vend}")
      set_target_properties("${_vend}" PROPERTIES
        INTERPROCEDURAL_OPTIMIZATION OFF)
    endif()
  endforeach()

  file(GLOB_RECURSE KANARIV_RUST_BACKEND_SOURCES CONFIGURE_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-*/Cargo.toml"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-*/build.rs"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-*/src/*.rs"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-*/cpp/*"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-*/include/*")

  set(_kanariv_staged_exe "${CMAKE_BINARY_DIR}/kanariv${CMAKE_EXECUTABLE_SUFFIX}")

  if(KANARIV_BUILD_SHARED)
    if(WIN32)
      set(_kanariv_rust_shlib "${_kanariv_cargo_profile_root}/kanariv.dll")
      set(_kanariv_rust_implib "${_kanariv_cargo_profile_root}/kanariv.dll.lib")
      set(_kanariv_staged_shlib "${CMAKE_BINARY_DIR}/kanariv.dll")
      set(_kanariv_staged_implib "${CMAKE_BINARY_DIR}/kanariv.dll.lib")
      set(_kanariv_shlib_outputs "${_kanariv_staged_shlib}" "${_kanariv_staged_implib}")
      set(_kanariv_shlib_copy_cmds
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_shlib}" "${_kanariv_staged_shlib}"
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_implib}" "${_kanariv_staged_implib}")
    elseif(APPLE)
      set(_kanariv_rust_shlib "${_kanariv_cargo_profile_root}/libkanariv.dylib")
      set(_kanariv_staged_shlib "${CMAKE_BINARY_DIR}/libkanariv.dylib")
      set(_kanariv_shlib_outputs "${_kanariv_staged_shlib}")
      set(_kanariv_shlib_copy_cmds
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_shlib}" "${_kanariv_staged_shlib}")
    else()
      set(_kanariv_rust_shlib "${_kanariv_cargo_profile_root}/libkanariv.so")
      set(_kanariv_staged_shlib "${CMAKE_BINARY_DIR}/libkanariv.so")
      set(_kanariv_shlib_outputs "${_kanariv_staged_shlib}")
      set(_kanariv_shlib_copy_cmds
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_shlib}" "${_kanariv_staged_shlib}")
    endif()

    set(_kanariv_staged_daemon_exe "${CMAKE_BINARY_DIR}/kanarivd${CMAKE_EXECUTABLE_SUFFIX}")
    set(_kanariv_rust_outputs ${_kanariv_shlib_outputs})
    set(_kanariv_cargo_packages -p kanariv-backend)
    set(_kanariv_launcher_cmds)
    if(KANARIV_BUILD_CLI)
      set(_kanariv_rust_cli_exe "${_kanariv_cargo_profile_root}/kanariv-rs${CMAKE_EXECUTABLE_SUFFIX}")
      set(_kanariv_rust_daemon_exe "${_kanariv_cargo_profile_root}/kanariv-rs-dyn${CMAKE_EXECUTABLE_SUFFIX}")
      list(APPEND _kanariv_rust_outputs "${_kanariv_staged_exe}" "${_kanariv_staged_daemon_exe}")
      list(APPEND _kanariv_cargo_packages -p kanariv-cli)
      # kanariv-launcher links kanariv.dll.lib / libkanariv produced by kanariv-backend,
      # so it must run after kanariv-backend finishes linking.
      set(_kanariv_launcher_cmds
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_cli_exe}" "${_kanariv_staged_exe}"
        COMMAND ${_kanariv_rust_backend_env}
                "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} ${_kanariv_cargo_target_flags} -p kanariv-launcher
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_daemon_exe}" "${_kanariv_staged_daemon_exe}")
    endif()

    add_custom_command(
      OUTPUT ${_kanariv_rust_outputs}
      COMMAND ${_kanariv_rust_backend_env}
              "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} ${_kanariv_cargo_target_flags} ${_kanariv_cargo_packages}
      ${_kanariv_shlib_copy_cmds}
      ${_kanariv_launcher_cmds}
      WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
      DEPENDS
        ${KANARIV_RUST_WORKSPACE_FILES}
        ${KANARIV_RUST_BACKEND_SOURCES}
        ${_kanariv_core_deps}
      COMMENT "Building unified Rust backend (${_kanariv_cargo_profile_dir}, shared)"
      VERBATIM
    )

    add_custom_target(kanariv_rust_backend ALL
      DEPENDS ${_kanariv_rust_outputs} ${_kanariv_core_deps})

    if(WIN32)
      install(PROGRAMS "${_kanariv_staged_shlib}"
        DESTINATION "${CMAKE_INSTALL_BINDIR}" COMPONENT runtime)
      install(FILES "${_kanariv_staged_implib}"
        DESTINATION "${CMAKE_INSTALL_LIBDIR}" COMPONENT dev)
    else()
      install(PROGRAMS "${_kanariv_staged_shlib}"
        DESTINATION "${CMAKE_INSTALL_LIBDIR}" COMPONENT runtime)
    endif()
    if(KANARIV_BUILD_CLI)
      install(PROGRAMS "${_kanariv_staged_exe}" "${_kanariv_staged_daemon_exe}"
        DESTINATION "${CMAKE_INSTALL_BINDIR}" COMPONENT runtime)
    endif()
  else()
    if(EMSCRIPTEN)
      set(_kanariv_rust_staticlib "${_kanariv_cargo_profile_root}/libkanariv_wasm.a")
      set(_kanariv_wasm_js "${CMAKE_BINARY_DIR}/kanariv_rust.js")
      set(_kanariv_wasm_wasm "${CMAKE_BINARY_DIR}/kanariv_rust.wasm")
      add_custom_command(
        OUTPUT "${_kanariv_wasm_js}" "${_kanariv_wasm_wasm}"
        COMMAND ${_kanariv_rust_backend_env}
                "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} ${_kanariv_cargo_target_flags} -p kanariv-wasm
        COMMAND "${CMAKE_CXX_COMPILER}"
                -fwasm-exceptions
                -lidbfs.js
                -sMODULARIZE=1
                -sEXPORT_NAME=createKanarivRustModule
                -sALLOW_MEMORY_GROWTH=1
                -sEXIT_RUNTIME=0
                "-sEXPORTED_FUNCTIONS=['_malloc','_free','_kanariv_wasm_build_info_json','_kanariv_wasm_init','_kanariv_wasm_status_json','_kanariv_wasm_dispatch_json','_kanariv_wasm_tick','_kanariv_wasm_register_memory_source','_kanariv_wasm_shutdown']"
                "-sEXPORTED_RUNTIME_METHODS=['ccall','cwrap','UTF8ToString','HEAPU8','FS','IDBFS']"
                -Wl,--whole-archive "${_kanariv_rust_staticlib}" -Wl,--no-whole-archive
                $<TARGET_FILE:engine_static>
                $<TARGET_FILE:media_static>
                $<TARGET_FILE:player_static>
                $<TARGET_FILE:dsp_static>
                $<TARGET_FILE:utils_static>
                $<TARGET_FILE:blake3>
                $<TARGET_FILE:kissfft>
                "${FFmpeg_AVFORMAT_LIBRARY}"
                "${FFmpeg_AVCODEC_LIBRARY}"
                "${FFmpeg_SWRESAMPLE_LIBRARY}"
                "${FFmpeg_AVUTIL_LIBRARY}"
                -o "${_kanariv_wasm_js}"
        WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
        DEPENDS
          ${KANARIV_RUST_WORKSPACE_FILES}
          ${KANARIV_RUST_BACKEND_SOURCES}
          ${_kanariv_core_deps}
        COMMENT "Building unified Rust backend (${_kanariv_cargo_profile_dir}, wasm32-unknown-emscripten)"
        VERBATIM
      )
      add_custom_target(kanariv_rust_backend ALL
        DEPENDS "${_kanariv_wasm_js}" "${_kanariv_wasm_wasm}" ${_kanariv_core_deps})
    elseif(KANARIV_BUILD_CLI)
      set(_kanariv_rust_exe "${_kanariv_cargo_profile_root}/kanariv-rs${CMAKE_EXECUTABLE_SUFFIX}")
      add_custom_command(
        OUTPUT "${_kanariv_staged_exe}"
        COMMAND ${_kanariv_rust_backend_env}
                "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} ${_kanariv_cargo_target_flags} -p kanariv-cli
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_exe}" "${_kanariv_staged_exe}"
        WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
        DEPENDS
          ${KANARIV_RUST_WORKSPACE_FILES}
          ${KANARIV_RUST_BACKEND_SOURCES}
          ${_kanariv_core_deps}
        COMMENT "Building unified Rust backend (${_kanariv_cargo_profile_dir}, static)"
        VERBATIM
      )
      add_custom_target(kanariv_rust_backend ALL
        DEPENDS "${_kanariv_staged_exe}" ${_kanariv_core_deps})
      install(PROGRAMS "${_kanariv_staged_exe}"
        DESTINATION "${CMAKE_INSTALL_BINDIR}" COMPONENT runtime)
    else()
      set(_kanariv_rust_stamp "${CMAKE_CURRENT_BINARY_DIR}/rust_backend_static.stamp")
      add_custom_command(
        OUTPUT "${_kanariv_rust_stamp}"
        COMMAND ${_kanariv_rust_backend_env}
                "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} ${_kanariv_cargo_target_flags} -p kanariv-service
        COMMAND ${CMAKE_COMMAND} -E touch "${_kanariv_rust_stamp}"
        WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
        DEPENDS
          ${KANARIV_RUST_WORKSPACE_FILES}
          ${KANARIV_RUST_BACKEND_SOURCES}
          ${_kanariv_core_deps}
        COMMENT "Building Rust core crates (${_kanariv_cargo_profile_dir}, static)"
        VERBATIM
      )
      add_custom_target(kanariv_rust_backend ALL
        DEPENDS "${_kanariv_rust_stamp}" ${_kanariv_core_deps})
    endif()
  endif()

  if(KANARIV_ENABLE_TESTS)
    add_test(
      NAME rust_workspace_tests
      COMMAND ${_kanariv_rust_backend_env} "${CARGO_EXECUTABLE}" test ${_kanariv_cargo_profile_flags} --workspace
      WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
    )
    add_test(
      NAME rust_core_tests
      COMMAND ${_kanariv_rust_backend_env} "${CARGO_EXECUTABLE}" test ${_kanariv_cargo_profile_flags} -p kanariv-service --test core_bridge
      WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
    )
    set_tests_properties(rust_workspace_tests rust_core_tests PROPERTIES
      RESOURCE_LOCK cargo_target)
  endif()
endif()

if(KANARIV_BUILD_CLI AND NOT KANARIV_USE_RUST_BACKEND AND NOT EMSCRIPTEN AND NOT ANDROID)
  file(GLOB_RECURSE KANARIV_RUST_CLI_SOURCES CONFIGURE_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-cli/src/*.rs"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-tui/src/*.rs"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-ipc/src/*.rs"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-platform/src/*.rs")

  set(_kanariv_cli_cargo_features)
  if(NOT KANARIV_ENABLE_TUI)
    set(_kanariv_cli_cargo_features "--no-default-features")
  endif()

  set(_kanariv_rust_cli_exe "${KANARIV_RUST_TARGET_DIR}/${_kanariv_cargo_profile_dir}/kanariv-rs${CMAKE_EXECUTABLE_SUFFIX}")
  set(_kanariv_staged_cli_exe "${CMAKE_BINARY_DIR}/kanariv${CMAKE_EXECUTABLE_SUFFIX}")

  add_custom_command(
    OUTPUT "${_kanariv_staged_cli_exe}"
    COMMAND ${KANARIV_RUST_CARGO_ENV}
            "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} ${_kanariv_cli_cargo_features} -p kanariv-cli
    COMMAND ${CMAKE_COMMAND} -E copy_if_different "${_kanariv_rust_cli_exe}" "${_kanariv_staged_cli_exe}"
    WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
    DEPENDS
      ${KANARIV_RUST_WORKSPACE_FILES}
      "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-cli/Cargo.toml"
      "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-tui/Cargo.toml"
      "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-ipc/Cargo.toml"
      "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-platform/Cargo.toml"
      ${KANARIV_RUST_CLI_SOURCES}
    COMMENT "Building Rust CLI executable (kanariv-cli, ${_kanariv_cargo_profile_dir})"
    VERBATIM
  )

  add_custom_target(kanariv_rust_cli ALL DEPENDS "${_kanariv_staged_cli_exe}")
  install(PROGRAMS "${_kanariv_staged_cli_exe}"
    DESTINATION "${CMAKE_INSTALL_BINDIR}" COMPONENT runtime)
endif()

if(KANARIV_ENABLE_TAG_WRITER AND NOT KANARIV_USE_RUST_BACKEND AND NOT EMSCRIPTEN)
  file(GLOB_RECURSE KANARIV_RUST_TAG_SOURCES CONFIGURE_DEPENDS
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-tag/src/*.rs"
    "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-tag-ffi/src/*.rs")

  if(WIN32 AND NOT MINGW)
    set(_kanariv_tag_lib "${KANARIV_RUST_TARGET_DIR}/${_kanariv_cargo_profile_dir}/kanariv_tag_ffi.lib")
  else()
    set(_kanariv_tag_lib "${KANARIV_RUST_TARGET_DIR}/${_kanariv_cargo_profile_dir}/libkanariv_tag_ffi.a")
  endif()

  add_custom_command(
    OUTPUT "${_kanariv_tag_lib}"
    COMMAND ${KANARIV_RUST_CARGO_ENV}
            "${CARGO_EXECUTABLE}" build ${_kanariv_cargo_profile_flags} -p kanariv-tag-ffi
    WORKING_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}"
    DEPENDS
      ${KANARIV_RUST_WORKSPACE_FILES}
      "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-tag/Cargo.toml"
      "${CMAKE_CURRENT_SOURCE_DIR}/kanariv-tag-ffi/Cargo.toml"
      ${KANARIV_RUST_TAG_SOURCES}
    COMMENT "Building embedded Rust tag writer staticlib (kanariv-tag-ffi)"
    VERBATIM
  )

  add_custom_target(kanariv_tag_ffi_build DEPENDS "${_kanariv_tag_lib}")

  add_library(kanariv_tag_ffi STATIC IMPORTED GLOBAL)
  set_target_properties(kanariv_tag_ffi PROPERTIES
    IMPORTED_LOCATION "${_kanariv_tag_lib}")
  add_dependencies(kanariv_tag_ffi kanariv_tag_ffi_build)
  if(WIN32)
    set_property(TARGET kanariv_tag_ffi PROPERTY
      INTERFACE_LINK_LIBRARIES ws2_32 userenv bcrypt ntdll advapi32 synchronization)
  elseif(APPLE)
    set_property(TARGET kanariv_tag_ffi PROPERTY
      INTERFACE_LINK_LIBRARIES "-framework Security" "-framework Foundation" pthread dl)
  elseif(UNIX)
    set_property(TARGET kanariv_tag_ffi PROPERTY
      INTERFACE_LINK_LIBRARIES pthread dl m)
  endif()
  add_library(kanariv::tag_ffi ALIAS kanariv_tag_ffi)
endif()
