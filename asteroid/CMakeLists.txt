cmake_minimum_required(VERSION 3.20)

project(
	asteroid-nfc-tools
	VERSION 0.2.0
	DESCRIPTION "Wrist NFC Tools for AsteroidOS: watch-as-tag profiles, encrypted secrets, tag toolbox via nfcd"
)

find_package(ECM REQUIRED NO_MODULE)
find_package(AsteroidApp6 REQUIRED)

set(CMAKE_MODULE_PATH ${ECM_MODULE_PATH} ${ASTEROID_MODULE_PATH})

include(FeatureSummary)
include(GNUInstallDirs)
include(ECMFindQmlModule)
include(Asteroid6CMakeSettings)
include(Asteroid6Translations)

add_subdirectory(src)

configure_file(
	${CMAKE_CURRENT_SOURCE_DIR}/runscript.in
	${CMAKE_BINARY_DIR}/${CMAKE_PROJECT_NAME}
	@ONLY
)

install(
	PROGRAMS ${CMAKE_BINARY_DIR}/${CMAKE_PROJECT_NAME}
	DESTINATION ${CMAKE_INSTALL_BINDIR}
)

generate_desktop(${CMAKE_SOURCE_DIR} ${CMAKE_PROJECT_NAME})

feature_summary(WHAT ALL FATAL_ON_MISSING_REQUIRED_PACKAGES)

set(CMAKE_INSTALL_SO_NO_EXE 0 CACHE INTERNAL "Install .so files with execute permission.")
set(CPACK_GENERATOR "DEB")
string(TOLOWER "${CMAKE_PROJECT_NAME}" lcproject_name)
set(CPACK_DEBIAN_FILE_NAME "${lcproject_name}-${CMAKE_PROJECT_VERSION}.ipk")
set(CPACK_STRIP_FILES TRUE)
if ($ENV{OECORE_TARGET_ARCH} MATCHES "i686")
    set(CPACK_DEBIAN_PACKAGE_ARCHITECTURE "qemux86")
else()
    set(CPACK_DEBIAN_PACKAGE_ARCHITECTURE "armv7vehf-neon")
endif()
set(CPACK_PACKAGE_CONTACT "triksik")
# nfcd is not in the default AsteroidOS image and nfcd.service is
# disabled by default; the app asks systemd to start it and reports
# the truth on its diagnostics page (see ../SPEC.md).
# asteroid-virtualkeyboard: profile form fields need the watch keyboard,
# which is not in the default image (proven in the emulator, 2026-12-17).
# libcrypto3: OpenSSL EVP for secret profiles/PIN/TOTP
# (verified in the nightly feed Packages index, 2026-12-18:
# Package: libcrypto3, Provides: libcrypto).
set(CPACK_DEBIAN_PACKAGE_DEPENDS "libasteroidapp6-2, nfcd, nfcd-binder-plugin, asteroid-virtualkeyboard, libcrypto3")
include(CPack)
