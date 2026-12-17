# service.cmake -- kanariv::service (daemon-side command dispatch + IPC server)

set(KANARIV_SERVICE_MODULE_SOURCES
  modules/kanariv/service.cppm
  modules/kanariv/service/core.cppm
  modules/kanariv/service/host.cppm
)
set(KANARIV_SERVICE_SOURCES
  src/service/service_paths.cpp
  src/service/service_status.cpp
  src/service/service_impl.cpp
  src/service/host.cpp
  src/service/dispatch_playback.cpp
  src/service/dispatch_queue.cpp
  src/service/dispatch_config.cpp
  src/service/tag_writer.cpp
  src/service/media_session.cpp
)
if(KANARIV_ENABLE_DATABASE)
  list(APPEND KANARIV_SERVICE_SOURCES
    src/service/dispatch_library.cpp
    src/service/dispatch_tag.cpp
    src/service/dispatch_playlist.cpp
    src/service/dispatch_lyrics_bookmark.cpp
  )
else()
  list(APPEND KANARIV_SERVICE_SOURCES
    src/service/dispatch_nodb_stubs.cpp
  )
endif()
if(KANARIV_ENABLE_IPC)
  list(APPEND KANARIV_SERVICE_SOURCES src/service/ipc_server.cpp)
endif()

# OS media-session backends: one platform file compiles per target.
if(WIN32)
  list(APPEND KANARIV_SERVICE_SOURCES src/service/media_session_win.cpp)
elseif(APPLE)
  list(APPEND KANARIV_SERVICE_SOURCES src/service/media_session_mac.mm)
elseif(ANDROID)
  # Android media-session and JNI bridge live under /android/ and are built
  # separately for Android targets; they are not part of the core service
  # component.
elseif(EMSCRIPTEN)
  # Browser WASM builds integrate with navigator.mediaSession via EM_JS.
  list(APPEND KANARIV_SERVICE_SOURCES src/service/media_session_wasm.cpp)
elseif(UNIX)
  list(APPEND KANARIV_SERVICE_SOURCES src/service/media_session_linux.cpp)
endif()

set(_kanariv_service_private_deps kanariv::engine kanariv::media kanariv::player)
if(KANARIV_ENABLE_DATABASE)
  list(APPEND _kanariv_service_private_deps kanariv::storage kanariv::library)
endif()
if(KANARIV_ENABLE_DSP)
  list(APPEND _kanariv_service_private_deps kanariv::dsp)
endif()
set(_kanariv_service_includes vendor)
if(KANARIV_ENABLE_TAG_WRITER)
  list(APPEND _kanariv_service_private_deps tag)
  list(APPEND _kanariv_service_includes ${KANARIV_TAGLIB_BUILD_INCLUDES})
endif()

# INCLUDES vendor: src/service/service_status.cpp includes <blake3.h>.
# PRIVATE_DEPS kanariv::tag_ffi: the tag writer links kanariv-tag-ffi (lofty),
# so the shared flavour derives the same dependency instead of repeating it.
set(_kanariv_service_deps kanariv::config kanariv::contracts)
if(KANARIV_ENABLE_IPC)
  list(APPEND _kanariv_service_deps kanariv::ipc)
endif()
kanariv_add_component(service SOURCES ${KANARIV_SERVICE_SOURCES} MODULE_SOURCES ${KANARIV_SERVICE_MODULE_SOURCES} DEPS ${_kanariv_service_deps} PRIVATE_DEPS kanariv::types kanariv::utils ${_kanariv_service_private_deps} INCLUDES ${_kanariv_service_includes})
kanariv_component_target(service KANARIV_SERVICE_TARGET)
if(KANARIV_ENABLE_TAG_WRITER)
  target_compile_definitions(${KANARIV_SERVICE_TARGET} PRIVATE KANARIV_ENABLE_TAG_WRITER=1 TAGLIB_STATIC)
  target_compile_definitions(service_objects PRIVATE KANARIV_ENABLE_TAG_WRITER=1 TAGLIB_STATIC)
endif()
if(KANARIV_ENABLE_IPC)
  target_compile_definitions(service_objects PRIVATE KANARIV_ENABLE_IPC=1)
endif()
if(KANARIV_ENABLE_DATABASE)
  target_compile_definitions(service_objects PRIVATE KANARIV_ENABLE_DATABASE=1)
endif()
if(KANARIV_ENABLE_DSP)
  target_compile_definitions(service_objects PRIVATE KANARIV_ENABLE_DSP=1)
endif()
unset(_kanariv_service_deps)
unset(_kanariv_service_private_deps)
unset(_kanariv_service_includes)
# The media-session backend pulls in platform libraries (WinRT/COM, MediaPlayer,
# libdbus-1). combined links the same object files, so the list lives in one
# helper shared by both instead of being restated per target.
kanariv_service_platform_libs(${KANARIV_SERVICE_TARGET} OBJECTS service_objects)

if(WIN32)
  # cppwinrt headers live in the Windows SDK the toolchain actually targets.
  # Ask CMake for that version first; only fall back to scanning the SDK dir
  # (natural order, so 10.0.26100.0 sorts above 10.0.9999.0) when the
  # generator does not report one (Ninja + clang outside a vcvars shell).
  set(_KANARIV_WINSDK_ROOT "C:/Program Files (x86)/Windows Kits/10")
  if(DEFINED ENV{WindowsSdkDir} AND NOT "$ENV{WindowsSdkDir}" STREQUAL "")
    # vcvars exports the root with a trailing separator ("...\Windows Kits\10\").
    string(REGEX REPLACE "[/\\\\]+$" "" _KANARIV_WINSDK_ROOT "$ENV{WindowsSdkDir}")
  endif()
  set(_KANARIV_WINSDK_VERSION "${CMAKE_VS_WINDOWS_TARGET_PLATFORM_VERSION}")
  set(_KANARIV_WINSDK_SOURCE "CMAKE_VS_WINDOWS_TARGET_PLATFORM_VERSION")
  if(NOT _KANARIV_WINSDK_VERSION AND DEFINED ENV{WindowsSDKVersion})
    # vcvars exports e.g. "10.0.26100.0\" while IDE builds use a plain version.
    string(REGEX REPLACE "\\\\$" "" _KANARIV_WINSDK_VERSION "$ENV{WindowsSDKVersion}")
    set(_KANARIV_WINSDK_SOURCE "WindowsSDKVersion")
  endif()
  if(NOT _KANARIV_WINSDK_VERSION)
    set(_KANARIV_WINSDK_SOURCE "SDK directory scan")
    file(GLOB _KANARIV_WINSDK_CANDIDATES LIST_DIRECTORIES true
      "${_KANARIV_WINSDK_ROOT}/Include/*")
    set(_KANARIV_WINSDK_VERSIONS "")
    foreach(_sdk_dir IN LISTS _KANARIV_WINSDK_CANDIDATES)
      if(EXISTS "${_sdk_dir}/cppwinrt")
        get_filename_component(_sdk_ver "${_sdk_dir}" NAME)
        list(APPEND _KANARIV_WINSDK_VERSIONS "${_sdk_ver}")
      endif()
    endforeach()
    if(_KANARIV_WINSDK_VERSIONS)
      list(SORT _KANARIV_WINSDK_VERSIONS COMPARE NATURAL ORDER DESCENDING)
      list(GET _KANARIV_WINSDK_VERSIONS 0 _KANARIV_WINSDK_VERSION)
    endif()
    unset(_KANARIV_WINSDK_CANDIDATES)
    unset(_KANARIV_WINSDK_VERSIONS)
    unset(_sdk_dir)
    unset(_sdk_ver)
  endif()
  set(_KANARIV_CPPWINRT_INCLUDE_DIR
    "${_KANARIV_WINSDK_ROOT}/Include/${_KANARIV_WINSDK_VERSION}/cppwinrt")
  if(_KANARIV_WINSDK_VERSION AND EXISTS "${_KANARIV_CPPWINRT_INCLUDE_DIR}")
    message(STATUS "cppwinrt (${_KANARIV_WINSDK_SOURCE}): Windows SDK ${_KANARIV_WINSDK_VERSION} -> ${_KANARIV_CPPWINRT_INCLUDE_DIR}")
    target_include_directories(${KANARIV_SERVICE_TARGET} SYSTEM PRIVATE
      ${_KANARIV_CPPWINRT_INCLUDE_DIR})
    target_include_directories(service_objects SYSTEM PRIVATE
      ${_KANARIV_CPPWINRT_INCLUDE_DIR})
  else()
    message(STATUS "cppwinrt: no matching Windows SDK headers under ${_KANARIV_WINSDK_ROOT}/Include")
  endif()
  unset(_KANARIV_WINSDK_ROOT)
  unset(_KANARIV_WINSDK_VERSION)
  unset(_KANARIV_WINSDK_SOURCE)
  unset(_KANARIV_CPPWINRT_INCLUDE_DIR)
endif()

ca_set_module_warnings(service)
