cmake_minimum_required(VERSION 3.22.1)

project("clackpad-llama" LANGUAGES C CXX)

# 16 KB page-size support. Google Play requires every native library in an app that targets Android 15+ to be loadable
# on 16 KB-page devices (lint's Aligned16KB flagged libclackpad-llama.so). NDK r27 (pinned in build.gradle.kts) still
# links at 4 KB alignment by default; r28+ defaults to 16 KB. Set before FetchContent_MakeAvailable so llama.cpp's own
# shared targets (libllama/libggml*) get it too.
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(CMAKE_MODULE_LINKER_FLAGS "${CMAKE_MODULE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(CMAKE_EXE_LINKER_FLAGS "${CMAKE_EXE_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Clackpad's on-device AI has two local runtimes: MediaPipe's LLM Inference
# API (LocalModelAi.kt, .task bundles) and this one — llama.cpp, for the
# .gguf models the bundled model catalogue already lists (ModelCatalogue.kt).
# There is no prebuilt Maven AAR for llama.cpp, so — same structure as Nooz's
# sibling :core:inference module, itself following llama.cpp's own maintained
# Android reference (examples/llama.android in the upstream repo) — this
# fetches the actual upstream source at a pinned commit and builds it as part
# of this module's native build: add_subdirectory the real llama.cpp CMake
# project, link against its `llama` and `llama-common` targets, and drive
# them from a small JNI bridge (clackpad_llama_jni.cpp, adapted from Nooz's
# own nooz_llama_jni.cpp, itself adapted from that upstream sample's
# lib/src/main/cpp/ai_chat.cpp).
include(FetchContent)
FetchContent_Declare(
    llama_cpp
    GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
    # SAME commit Nooz's own module pins, and the one this repo's own build
    # was verified against directly (a real `cmake --build`, not just a
    # configure step — see docs/ARCHITECTURE_NOTES.md). llama.cpp doesn't cut
    # curated version tags — every commit on master gets its own
    # `master-<shortsha>` tag from their own CI, so a commit pin is that
    # project's normal, expected way to depend on it. Bump deliberately, not
    # by accident: re-verify with a real build (not just "it configures")
    # before changing this.
    GIT_TAG        360e1349f0009c5ad99d21e3c4546b707addc68a
    GIT_SHALLOW    TRUE
)

# Only what this JNI bridge actually calls: `llama` plus its `common` helper
# library (chat templates, sampler, tokenizer). Every other buildable target
# in the llama.cpp tree — its own CLI tools, server, tests, examples — is
# irrelevant to an Android library; add_subdirectory-ing a non-top-level
# build already defaults all of LLAMA_BUILD_{TESTS,TOOLS,EXAMPLES,SERVER,APP}
# to OFF (llama.cpp's own CMakeLists.txt keys this off LLAMA_STANDALONE,
# which is only ON when llama.cpp is the top-level project), so the explicit
# OFFs below are documentation of that, not new behavior.
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
# No HTTPS model-downloading from C++ — SettingsActivity's downloadModel()
# already owns every download, in Kotlin, through the existing
# NetworkAudit/NetworkIndicator-wired DownloadManager path — so OpenSSL,
# otherwise a real Android cross-compile dependency to satisfy, is dead
# weight here.
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
# GGML_NATIVE would pass -march=native, tuned for the BUILD HOST's own CPU
# rather than the phone's — a fatal correctness bug for a cross-compile, not
# just a missed optimization. GGML_LLAMAFILE (hand-written SIMD matmul
# kernels) and GGML_OPENMP are optional speed layers on top of ggml's own
# always-correct CPU backend; both add real NDK cross-compile risk for a gain
# that matters most on long chat sessions — Clackpad's calls (rewrite/
# proofread a short message) are single-shot, same reasoning Nooz's own
# comment gives. Left off in favor of the plain backend known to just work.
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

FetchContent_MakeAvailable(llama_cpp)

add_library(clackpad-llama SHARED
        clackpad_llama_jni.cpp)

target_include_directories(clackpad-llama PRIVATE
        ${llama_cpp_SOURCE_DIR}
        ${llama_cpp_SOURCE_DIR}/common
        ${llama_cpp_SOURCE_DIR}/include
        ${llama_cpp_SOURCE_DIR}/ggml/include)

target_link_libraries(clackpad-llama
        llama
        llama-common
        android
        log)
