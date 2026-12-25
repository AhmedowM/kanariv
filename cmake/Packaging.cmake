# Packaging (CPack) -- TGZ/ZIP everywhere, plus DEB/RPM on Linux and NSIS on Windows.
# Always invoke packaging through the `package` target
# (`cmake --build <build-dir> --target package`): it runs CPack with CWD in
# the build tree. A bare `cpack --config` from the source root stages
# packages under that root instead.
# Components (runtime vs dev, set on each install() above) produce one
# archive per component; the release workflow publishes one format per OS.
set(CPACK_GENERATOR "TGZ;ZIP")
if(CMAKE_SYSTEM_NAME STREQUAL "Linux")
  set(_kanariv_linux_gens "TGZ")
  find_program(KANARIV_DPKG_DEB_EXECUTABLE dpkg-deb)
  if(KANARIV_DPKG_DEB_EXECUTABLE)
    list(APPEND _kanariv_linux_gens "DEB")
  endif()
  find_program(KANARIV_RPMBUILD_EXECUTABLE rpmbuild)
  if(KANARIV_RPMBUILD_EXECUTABLE)
    list(APPEND _kanariv_linux_gens "RPM")
  endif()
  set(CPACK_GENERATOR "${_kanariv_linux_gens}")
elseif(WIN32)
  find_program(KANARIV_MAKENSIS_EXECUTABLE makensis
    HINTS
      "C:/Program Files (x86)/NSIS"
      "C:/Program Files/NSIS"
  )
  if(KANARIV_MAKENSIS_EXECUTABLE)
    set(CPACK_GENERATOR "ZIP;NSIS")
  else()
    set(CPACK_GENERATOR "ZIP")
  endif()
endif()
set(CPACK_ARCHIVE_COMPONENT_INSTALL ON)
set(CPACK_DEB_COMPONENT_INSTALL ON)
set(CPACK_RPM_COMPONENT_INSTALL ON)
# Only our components ship: third-party FetchContent install rules carry no
# COMPONENT and would otherwise land in "Unspecified" archives (TagLib
# headers, .pc/config scripts). Our own tag.lib still ships via the dev
# component (KANARIV_INSTALL_LIBS); only their loose files are excluded.
set(CPACK_COMPONENTS_ALL runtime dev)
set(CPACK_PACKAGE_NAME "kanariv")
set(CPACK_PACKAGE_VERSION ${PROJECT_VERSION})
set(CPACK_PACKAGE_VENDOR "kanariv")
set(CPACK_PACKAGE_DESCRIPTION_SUMMARY "C++23 music player library -- types, utils, contracts, config, dsp, media, player, storage, library, engine, ipc, service, sdk")
set(CPACK_PACKAGE_CONTACT "kanariv-devel@github.com")
set(CPACK_PACKAGE_HOMEPAGE_URL "https://ahmedowm.github.io/kanariv")
string(TOLOWER "${CMAKE_SYSTEM_NAME}" CPACK_SYSTEM_NAME)
# Architecture tag for filenames (normalize generator spellings).
if(CMAKE_SYSTEM_PROCESSOR MATCHES "^(AMD64|x86_64)$")
  set(KANARIV_ARCH_TAG "x86_64")
elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(ARM64|aarch64)$")
  set(KANARIV_ARCH_TAG "arm64")
else()
  string(TOLOWER "${CMAKE_SYSTEM_PROCESSOR}" KANARIV_ARCH_TAG)
endif()
set(CPACK_PACKAGE_FILE_NAME "${CPACK_PACKAGE_NAME}-${CPACK_PACKAGE_VERSION}${KANARIV_VERSION_SUFFIX}-${CPACK_SYSTEM_NAME}-${KANARIV_ARCH_TAG}")
set(CPACK_SOURCE_GENERATOR "TGZ;ZIP")
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/LICENSE")
  set(CPACK_RESOURCE_FILE_LICENSE "${CMAKE_CURRENT_SOURCE_DIR}/LICENSE")
endif()

# Preserve pre-release suffixes (e.g. -rc3 -> ~rc3) so dpkg and rpm sort
# pre-releases strictly before the final X.Y.Z release.
set(_kanariv_pkg_version "${PROJECT_VERSION}")
if(KANARIV_VERSION_SUFFIX)
  string(REGEX REPLACE "^-" "~" _kanariv_tilde_suffix "${KANARIV_VERSION_SUFFIX}")
  set(_kanariv_pkg_version "${PROJECT_VERSION}${_kanariv_tilde_suffix}")
  unset(_kanariv_tilde_suffix)
endif()

# Debian / Ubuntu (.deb)
set(CPACK_DEBIAN_PACKAGE_VERSION "${_kanariv_pkg_version}")
set(CPACK_DEBIAN_PACKAGE_MAINTAINER "AhmedowM <kanariv-devel@github.com>")
set(CPACK_DEBIAN_PACKAGE_SECTION "sound")
set(CPACK_DEBIAN_PACKAGE_PRIORITY "optional")
# Off because kanariv bundles trimmed FFmpeg shared libraries alongside
# libkanariv.so; dpkg-shlibdeps cannot resolve them against apt's database.
set(CPACK_DEBIAN_PACKAGE_SHLIBDEPS OFF)
set(CPACK_DEBIAN_FILE_NAME DEB-DEFAULT)

# Fedora / RHEL / openSUSE (.rpm)
set(CPACK_RPM_PACKAGE_VERSION "${_kanariv_pkg_version}")
set(CPACK_RPM_PACKAGE_LICENSE "MIT")
set(CPACK_RPM_PACKAGE_GROUP "Applications/Multimedia")
# Off for the same reason as SHLIBDEPS above (bundled trimmed FFmpeg .so files).
set(CPACK_RPM_PACKAGE_AUTOREQ OFF)
set(CPACK_RPM_FILE_NAME RPM-DEFAULT)
unset(_kanariv_pkg_version)

# Windows installer (NSIS)
set(CPACK_NSIS_DISPLAY_NAME "kanariv ${PROJECT_VERSION}${KANARIV_VERSION_SUFFIX}")
set(CPACK_NSIS_PACKAGE_NAME "kanariv")
set(CPACK_NSIS_MODIFY_PATH ON)
set(CPACK_NSIS_ENABLE_UNINSTALL_BEFORE_INSTALL ON)
set(CPACK_NSIS_URL_INFO_ABOUT "https://ahmedowm.github.io/kanariv")

include(CPack)
