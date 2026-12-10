cmake_minimum_required(VERSION 3.10)
project(clackpad-maliit-plugin CXX)

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt5 REQUIRED COMPONENTS Core Gui Qml Quick)
# maliit-framework ships a pkg-config file (maliit-plugins.pc). BUILT-HERE: the name
# resolved against maliit-framework-dev 2.3.0 on Ubuntu 24.04; the 20.04 Clickable
# container (older Maliit) is unproven.
find_package(PkgConfig REQUIRED)
pkg_check_modules(MALIIT REQUIRED maliit-plugins)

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
# `pkg-config --variable=plugindir maliit-plugins` is the documented way
# to ask for the exact path; falls back to a reasonable guess if the
# .pc file doesn't export it (older Maliit releases didn't).
pkg_get_variable(MALIIT_PLUGIN_DIR maliit-plugins plugindir)
if(NOT MALIIT_PLUGIN_DIR)
    set(MALIIT_PLUGIN_DIR "lib/${CMAKE_LIBRARY_ARCHITECTURE}/maliit/plugins")
endif()

install(TARGETS clackpad-maliit-plugin DESTINATION "${MALIIT_PLUGIN_DIR}")
install(DIRECTORY qml/ DESTINATION "share/clackpad/qml" FILES_MATCHING PATTERN "*.qml" PATTERN "*.js")
install(DIRECTORY data/ DESTINATION "share/clackpad/data")

# Click package metadata. Clickable looks for manifest.json in the install root, and the manifest's
# "maliit" hook points at clackpad-maliit-plugin.json next to it. Clickable exports CLICK_ARCH.
if(NOT CLICK_ARCH)
    if(DEFINED ENV{CLICK_ARCH})
        set(CLICK_ARCH "$ENV{CLICK_ARCH}")
    else()
        set(CLICK_ARCH "all")
    endif()
endif()
configure_file(manifest.json.in "${CMAKE_CURRENT_BINARY_DIR}/manifest.json" @ONLY)
install(FILES "${CMAKE_CURRENT_BINARY_DIR}/manifest.json" DESTINATION ".")
install(FILES src/clackpad-maliit-plugin.json DESTINATION ".")

# Offscreen QML smoke test (not part of the shipped click): loads the real
# KeyboardView.qml against a fake input context. `-DCLACKPAD_BUILD_TESTS=ON`.
option(CLACKPAD_BUILD_TESTS "Build the offscreen QML smoke test" OFF)
if(CLACKPAD_BUILD_TESTS)
    enable_testing()
    find_package(Qt5 REQUIRED COMPONENTS Test)
    add_executable(clackpad-qml-smoke tests/qml_smoke.cpp)
    target_link_libraries(clackpad-qml-smoke PRIVATE Qt5::Core Qt5::Gui Qt5::Qml Qt5::Quick Qt5::Test)
    target_compile_definitions(clackpad-qml-smoke PRIVATE
        CLACKPAD_TEST_QML_DIR="${CMAKE_CURRENT_SOURCE_DIR}/qml"
        CLACKPAD_TEST_DATA_DIR="${CMAKE_CURRENT_SOURCE_DIR}/data")
    set_target_properties(clackpad-qml-smoke PROPERTIES AUTOMOC ON)
    add_executable(clackpad-plugin-load tests/plugin_load.cpp)
    target_include_directories(clackpad-plugin-load PRIVATE ${MALIIT_INCLUDE_DIRS})
    target_link_libraries(clackpad-plugin-load PRIVATE Qt5::Core Qt5::Test)
    target_compile_definitions(clackpad-plugin-load PRIVATE
        CLACKPAD_PLUGIN_PATH="$<TARGET_FILE:clackpad-maliit-plugin>")
    set_target_properties(clackpad-plugin-load PROPERTIES AUTOMOC ON)
    add_dependencies(clackpad-plugin-load clackpad-maliit-plugin)
    add_test(NAME plugin-load COMMAND clackpad-plugin-load)
    set_tests_properties(plugin-load PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
    add_test(NAME qml-smoke COMMAND clackpad-qml-smoke)
    set_tests_properties(qml-smoke PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
endif()
