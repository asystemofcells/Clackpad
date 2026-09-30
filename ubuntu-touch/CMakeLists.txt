cmake_minimum_required(VERSION 3.10)
project(clackpad-maliit-plugin CXX)

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt5 REQUIRED COMPONENTS Core Gui Qml Quick)
# maliit-framework ships a pkg-config file (maliit-plugins-2.pc or similar,
# name has varied across releases) — this is the standard way UBports'
# own keyboard plugin locates it. Verify the exact module name against
# `pkg-config --list-all | grep -i maliit` on the target build machine;
# this environment has no Maliit packages installed to confirm against
# (see ubuntu-touch/README.md).
find_package(PkgConfig REQUIRED)
pkg_check_modules(MALIIT REQUIRED maliit-plugins-2)

set(CLACKPAD_QML_DIR "${CMAKE_INSTALL_PREFIX}/share/clackpad/qml" CACHE STRING "Installed QML directory")
set(CLACKPAD_DATA_DIR "${CMAKE_INSTALL_PREFIX}/share/clackpad/data" CACHE STRING "Installed data directory")

add_library(clackpad-maliit-plugin SHARED
    src/ClackpadPlugin.cpp
    src/ClackpadPlugin.h
    src/InputContextBridge.cpp
    src/InputContextBridge.h
)

target_include_directories(clackpad-maliit-plugin PRIVATE ${MALIIT_INCLUDE_DIRS})
target_link_libraries(clackpad-maliit-plugin PRIVATE
    Qt5::Core
    Qt5::Gui
    Qt5::Qml
    Qt5::Quick
    ${MALIIT_LIBRARIES}
)
target_compile_definitions(clackpad-maliit-plugin PRIVATE
    CLACKPAD_QML_DIR="${CLACKPAD_QML_DIR}"
    CLACKPAD_DATA_DIR="${CLACKPAD_DATA_DIR}"
)
target_compile_options(clackpad-maliit-plugin PRIVATE ${MALIIT_CFLAGS_OTHER})

# Maliit discovers plugins as Qt plugins under a fixed directory
# (${MALIIT_PLUGINS_DIR}, typically lib/<arch-triplet>/maliit/plugins) —
# `pkg-config --variable=plugindir maliit-plugins-2` is the documented way
# to ask for the exact path; falls back to a reasonable guess if the
# .pc file doesn't export it (older Maliit releases didn't).
pkg_get_variable(MALIIT_PLUGIN_DIR maliit-plugins-2 plugindir)
if(NOT MALIIT_PLUGIN_DIR)
    set(MALIIT_PLUGIN_DIR "lib/${CMAKE_LIBRARY_ARCHITECTURE}/maliit/plugins")
endif()

install(TARGETS clackpad-maliit-plugin DESTINATION "${MALIIT_PLUGIN_DIR}")
install(DIRECTORY qml/ DESTINATION "share/clackpad/qml" FILES_MATCHING PATTERN "*.qml" PATTERN "*.js")
install(DIRECTORY data/ DESTINATION "share/clackpad/data")
