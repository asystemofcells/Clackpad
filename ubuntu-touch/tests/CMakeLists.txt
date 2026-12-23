set(CLACKPAD_TEST_DATA "CLACKPAD_TEST_DATA_DIR=\"${PROJECT_SOURCE_DIR}/data\"")

foreach(name core_lexicon_test core_engine_test core_memory_test)
    add_executable(${name} ${name}.cpp)
    target_link_libraries(${name} PRIVATE clackpad-core)
    target_compile_definitions(${name} PRIVATE ${CLACKPAD_TEST_DATA})
    add_test(NAME ${name} COMMAND ${name})
endforeach()

if(CLACKPAD_CORE_ONLY)
    return()
endif()

find_package(Qt5 REQUIRED COMPONENTS Test)

function(clackpad_qt_test name)
    add_executable(${name} ${name}.cpp ${ARGN})
    target_link_libraries(${name} PRIVATE clackpad-qt Qt5::Test)
    target_compile_definitions(${name} PRIVATE ${CLACKPAD_TEST_DATA} CLACKPAD_TEST_QML_DIR="${PROJECT_SOURCE_DIR}/qml")
    add_test(NAME ${name} COMMAND ${name})
    set_tests_properties(${name} PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen;QT_QUICK_BACKEND=software")
endfunction()

set(APP_SOURCES ../app/Notes.cpp ../app/PadHost.cpp ../app/Notes.h ../app/PadHost.h)
clackpad_qt_test(board_test ${APP_SOURCES})
target_include_directories(board_test PRIVATE ../app)
clackpad_qt_test(pad_test ${APP_SOURCES})
target_include_directories(pad_test PRIVATE ../app)
option(CLACKPAD_TEST_CONTENT_HUB "The Content Hub's QML module is installed, so sharing must open it" OFF)
if(CLACKPAD_TEST_CONTENT_HUB)
    target_compile_definitions(pad_test PRIVATE CLACKPAD_TEST_CONTENT_HUB)
endif()

# The vibration service is on the system bus; a bus of the test's own takes its place.
clackpad_qt_test(haptics_test)
find_program(DBUS_RUN_SESSION dbus-run-session)
if(DBUS_RUN_SESSION)
    add_test(NAME haptics_on_a_bus COMMAND ${DBUS_RUN_SESSION} -- sh -c "DBUS_SYSTEM_BUS_ADDRESS=\"$DBUS_SESSION_BUS_ADDRESS\" \"$<TARGET_FILE:haptics_test>\"")
    set_tests_properties(haptics_on_a_bus PROPERTIES ENVIRONMENT "QT_QPA_PLATFORM=offscreen")
endif()

# Pictures of the app, not a test: see shots.cpp.
add_executable(shots shots.cpp ${APP_SOURCES})
target_include_directories(shots PRIVATE ../app)
target_link_libraries(shots PRIVATE clackpad-qt Qt5::Test)
target_compile_definitions(shots PRIVATE ${CLACKPAD_TEST_DATA} CLACKPAD_TEST_QML_DIR="${PROJECT_SOURCE_DIR}/qml")

if(CLACKPAD_BUILD_PLUGIN)
    clackpad_qt_test(plugin_test)
    target_include_directories(plugin_test PRIVATE ${MALIIT_INCLUDE_DIRS})
    target_link_libraries(plugin_test PRIVATE ${MALIIT_LIBRARIES})
    target_compile_definitions(plugin_test PRIVATE
        CLACKPAD_PLUGIN_PATH="$<TARGET_FILE:clackpad-maliit-plugin>" CLACKPAD_TEST_SHARE_DIR="${PROJECT_SOURCE_DIR}")
    add_dependencies(plugin_test clackpad-maliit-plugin)
endif()
