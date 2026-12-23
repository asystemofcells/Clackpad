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

clackpad_qt_test(board_test)
clackpad_qt_test(pad_test ../app/PadHost.cpp ../app/PadHost.h)
target_include_directories(pad_test PRIVATE ../app)

if(CLACKPAD_BUILD_PLUGIN)
    clackpad_qt_test(plugin_test)
    target_include_directories(plugin_test PRIVATE ${MALIIT_INCLUDE_DIRS})
    target_link_libraries(plugin_test PRIVATE ${MALIIT_LIBRARIES})
    target_compile_definitions(plugin_test PRIVATE
        CLACKPAD_PLUGIN_PATH="$<TARGET_FILE:clackpad-maliit-plugin>" CLACKPAD_TEST_SHARE_DIR="${PROJECT_SOURCE_DIR}")
    add_dependencies(plugin_test clackpad-maliit-plugin)
endif()
