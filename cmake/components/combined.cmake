# combined is the shared libkanariv umbrella: utils/config/dsp/media/player/
# storage/library/engine/ipc/service linked into a single shared lib when
# KANARIV_BUILD_SHARED=ON.
#
# Links component object files directly instead of WHOLE_ARCHIVE-ing static
# archives. This avoids duplicate symbols from overlapping transitive deps
# (player->media, storage->utils, engine->player+media+utils, all->utils) and
# removes the need for --allow-multiple-definition.
if(KANARIV_BUILD_SHARED)
  add_library(combined SHARED)
  add_library(kanariv::combined ALIAS combined)
  set_target_properties(combined PROPERTIES OUTPUT_NAME kanariv VERSION ${PROJECT_VERSION} SOVERSION ${PROJECT_VERSION_MAJOR} PDB_NAME kanariv_)
  if(MSVC)
    # The CLI executable is also named kanariv and uses the default kanariv.ilk.
    # Avoid an incremental-link state collision when Ninja links both targets.
    target_link_options(combined PRIVATE /INCREMENTAL:NO)
  endif()
  target_include_directories(combined PUBLIC
    $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/include>
    $<BUILD_INTERFACE:${CMAKE_CURRENT_BINARY_DIR}/include>
    $<INSTALL_INTERFACE:${CMAKE_INSTALL_INCLUDEDIR}>)
  target_compile_features(combined PUBLIC cxx_std_23)
  # combined is a DLL like the component shared variants, so its consumers take
  # the __declspec(dllimport) branch of KANARIV_API.
  target_compile_definitions(combined INTERFACE KANARIV_USING_DLL)
  # Object libraries are compiled once with PIC; linking them directly pulls
  # each object file exactly once. Vendor static libs (sqlite3, blake3) are
  # linked normally -- the linker pulls only needed objects.
  target_sources(combined PRIVATE
    $<TARGET_OBJECTS:utils_objects>
    $<TARGET_OBJECTS:config_objects>
    $<$<BOOL:${KANARIV_ENABLE_DSP}>:$<TARGET_OBJECTS:dsp_objects>>
    $<TARGET_OBJECTS:media_objects>
    $<TARGET_OBJECTS:player_objects>
    $<$<BOOL:${KANARIV_ENABLE_DATABASE}>:$<TARGET_OBJECTS:storage_objects>>
    $<$<BOOL:${KANARIV_ENABLE_DATABASE}>:$<TARGET_OBJECTS:library_objects>>
    $<TARGET_OBJECTS:engine_objects>
    $<$<BOOL:${KANARIV_ENABLE_IPC}>:$<TARGET_OBJECTS:ipc_objects>>
    $<TARGET_OBJECTS:service_objects>
  )
  target_link_libraries(combined PRIVATE
    $<$<BOOL:${KANARIV_ENABLE_DATABASE}>:$<BUILD_INTERFACE:kanariv::sqlite3>>
    $<BUILD_INTERFACE:blake3>
    $<$<BOOL:${KANARIV_ENABLE_DSP}>:$<BUILD_INTERFACE:kissfft>>
    $<$<BOOL:${KANARIV_ENABLE_DSP}>:$<BUILD_INTERFACE:cavacore>>
    FFmpeg::avcodec FFmpeg::avformat FFmpeg::avutil FFmpeg::swresample
    Threads::Threads)
  if(KANARIV_ENABLE_TAG_WRITER)
    target_link_libraries(combined PRIVATE $<BUILD_INTERFACE:kanariv::tag_ffi>)
  endif()
  if(UNIX AND NOT APPLE AND NOT ANDROID)
    target_link_libraries(combined PRIVATE rt)
  endif()
  # combined carries service_objects, so it needs the same platform libraries
  # (WinRT/COM, MediaPlayer framework, or libdbus-1) the service component
  # links. The list lives in one helper so the two cannot drift.
  kanariv_service_platform_libs(combined)
  if(KANARIV_ENABLE_SANITIZERS)
    kanariv_apply_sanitizers(combined)
  endif()
  if(NOT KANARIV_BUILD_STATIC AND TARGET contracts)
    target_link_libraries(contracts INTERFACE $<INSTALL_INTERFACE:kanariv::combined>)
  endif()
endif()
