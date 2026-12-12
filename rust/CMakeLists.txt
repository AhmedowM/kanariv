# Rust workspace integration:
#
#   KANARIV_BUILD_CLI=ON         builds the standalone `kanariv` CLI/TUI binary
#                                (`kanariv-cli` + `kanariv-tui` when
#                                `KANARIV_ENABLE_TUI=ON`).
#
#   KANARIV_ENABLE_TAG_WRITER=ON builds `kanariv-tag-ffi` (`lofty` staticlib)
#                                linked into the C++ `service` component.

find_program(CARGO_EXECUTABLE cargo)
if(NOT CARGO_EXECUTABLE)
  message(FATAL_ERROR
    "KANARIV_BUILD_CLI / KANARIV_ENABLE_TUI / KANARIV_ENABLE_TAG_WRITER require cargo on PATH "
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

if(KANARIV_BUILD_CLI AND NOT EMSCRIPTEN AND NOT ANDROID)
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

if(KANARIV_ENABLE_TAG_WRITER AND NOT EMSCRIPTEN)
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
