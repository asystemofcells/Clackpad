cmake_minimum_required(VERSION 3.10)
project(clackpad-ubuntu-touch VERSION 0.3.0 LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE RelWithDebInfo)
endif()

option(CLACKPAD_CORE_ONLY "Build only the typing core, which needs no Qt" OFF)
option(CLACKPAD_BUILD_PLUGIN "Build the Maliit plugin (the system-wide keyboard)" ON)
option(CLACKPAD_BUILD_TESTS "Build the tests" OFF)

add_subdirectory(core)

if(NOT CLACKPAD_CORE_ONLY)
    set(CMAKE_AUTOMOC ON)
    find_package(Qt5 REQUIRED COMPONENTS Core DBus Gui Qml Quick)
    find_package(Threads REQUIRED)

    # What the app and the plugin share: the engine as QML sees it, the settings and the painted keys.
    add_library(clackpad-qt STATIC src/BoardArt.cpp src/Haptics.cpp src/KeyboardEngine.cpp src/UserData.cpp
        src/BoardArt.h src/Haptics.h src/KeyboardEngine.h src/UserData.h)
    target_include_directories(clackpad-qt PUBLIC src)
    target_link_libraries(clackpad-qt PUBLIC clackpad-core Qt5::Core Qt5::DBus Qt5::Gui Qt5::Qml Qt5::Quick Threads::Threads)
    target_compile_options(clackpad-qt PRIVATE -Wall -Wextra)
    set_target_properties(clackpad-qt PROPERTIES POSITION_INDEPENDENT_CODE ON)

    # The app: this is what the click installs.
    add_executable(clackpad app/main.cpp app/Notes.cpp app/PadHost.cpp app/Notes.h app/PadHost.h)
    target_link_libraries(clackpad PRIVATE clackpad-qt)
    target_compile_options(clackpad PRIVATE -Wall -Wextra)
    install(TARGETS clackpad DESTINATION ".")
    install(DIRECTORY qml DESTINATION "share/clackpad" FILES_MATCHING PATTERN "*.qml" PATTERN "*.js")
    install(DIRECTORY data DESTINATION "share/clackpad")
    # The architecture stays the literal $ENV{CLICK_ARCH} (@ONLY leaves it alone): clickable fills it in.
    configure_file(app/click/manifest.json.in "${CMAKE_CURRENT_BINARY_DIR}/manifest.json" @ONLY)
    install(FILES "${CMAKE_CURRENT_BINARY_DIR}/manifest.json" app/click/clackpad.apparmor app/click/clackpad.desktop DESTINATION ".")
    install(FILES app/click/clackpad.png DESTINATION "assets")

    # The keyboard for the whole system. Not installed by the click: maliit-server reads plugins from a system
    # folder a click cannot write to (docs/ubuntu-touch/ROUTES.md). CI packs it as a separate archive.
    if(CLACKPAD_BUILD_PLUGIN)
        find_package(PkgConfig REQUIRED)
        pkg_check_modules(MALIIT REQUIRED maliit-plugins)
        add_library(clackpad-maliit-plugin SHARED src/ClackpadPlugin.cpp src/ClackpadPlugin.h)
        target_include_directories(clackpad-maliit-plugin PRIVATE ${MALIIT_INCLUDE_DIRS})
        target_link_libraries(clackpad-maliit-plugin PRIVATE clackpad-qt ${MALIIT_LIBRARIES})
        target_compile_options(clackpad-maliit-plugin PRIVATE -Wall -Wextra ${MALIIT_CFLAGS_OTHER})
        set(CLACKPAD_PLUGIN_SHARE_DIR "/usr/share/clackpad" CACHE STRING "Where the plugin finds its QML and word lists")
        target_compile_definitions(clackpad-maliit-plugin PRIVATE CLACKPAD_PLUGIN_SHARE_DIR="${CLACKPAD_PLUGIN_SHARE_DIR}")
    endif()
endif()

if(CLACKPAD_BUILD_TESTS)
    enable_testing()
    add_subdirectory(tests)
endif()
