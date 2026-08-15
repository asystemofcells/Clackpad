// Android logcat glue for clackpad_llama_jni.cpp, including a callback
// llama.cpp can install via llama_log_set() so its own internal log lines
// (model load diagnostics, backend init, decode errors) land in logcat under
// one tag instead of going to stdout/stderr, where an Android app can't see
// them. Ported verbatim (macro names/logic unchanged, tag renamed) from
// Nooz's own core/inference/src/main/cpp/logging.h, itself adapted from
// llama.cpp's own examples/llama.android reference
// (lib/src/main/cpp/logging.h).
#pragma once

#include <android/log.h>
#include "ggml.h"

#ifndef LOG_TAG
#define LOG_TAG "clackpad-llama"
#endif

#ifndef LOG_MIN_LEVEL
#if defined(NDEBUG)
#define LOG_MIN_LEVEL ANDROID_LOG_INFO
#else
#define LOG_MIN_LEVEL ANDROID_LOG_VERBOSE
#endif
#endif

// __android_log_is_loggable() is API 30+ (Nooz's own module, the source this
// was ported from, sets minSdk = 31 and never hits this). :llama-native must
// stay at minSdk 28 — a library module's minSdk cannot exceed the consuming
// :app module's (28, chosen to cover the RedMagic 11 Pro — see :app's own
// build.gradle.kts comment), and raising the WHOLE APP's floor just to keep
// this micro-optimization would exclude every pre-Android-12 device from
// installing Clackpad at all, an entirely disproportionate cost for a
// logging fast-path. Below API 30, always attempt the log: logcat's own
// buffer-priority filtering still governs what's actually visible either
// way, so the only real cost of dropping this pre-check is formatting a
// string that then gets filtered — negligible for these call sites (model
// load, decode errors; never the per-token generation hot path, which never
// calls LOGv/LOGd).
#if __ANDROID_API__ >= 30
static inline int clackpad_llama_should_log(int prio) {
    return __android_log_is_loggable(prio, LOG_TAG, LOG_MIN_LEVEL);
}
#else
static inline int clackpad_llama_should_log(int /*prio*/) {
    return 1;
}
#endif

#if LOG_MIN_LEVEL <= ANDROID_LOG_VERBOSE
#define LOGv(...) do { if (clackpad_llama_should_log(ANDROID_LOG_VERBOSE)) __android_log_print(ANDROID_LOG_VERBOSE, LOG_TAG, __VA_ARGS__); } while (0)
#else
#define LOGv(...) ((void)0)
#endif

#if LOG_MIN_LEVEL <= ANDROID_LOG_DEBUG
#define LOGd(...) do { if (clackpad_llama_should_log(ANDROID_LOG_DEBUG)) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__); } while (0)
#else
#define LOGd(...) ((void)0)
#endif

#define LOGi(...) do { if (clackpad_llama_should_log(ANDROID_LOG_INFO )) __android_log_print(ANDROID_LOG_INFO , LOG_TAG, __VA_ARGS__); } while (0)
#define LOGw(...) do { if (clackpad_llama_should_log(ANDROID_LOG_WARN )) __android_log_print(ANDROID_LOG_WARN , LOG_TAG, __VA_ARGS__); } while (0)
#define LOGe(...) do { if (clackpad_llama_should_log(ANDROID_LOG_ERROR)) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__); } while (0)

static inline int clackpad_llama_android_prio_from_ggml(enum ggml_log_level level) {
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: return ANDROID_LOG_ERROR;
        case GGML_LOG_LEVEL_WARN:  return ANDROID_LOG_WARN;
        case GGML_LOG_LEVEL_INFO:  return ANDROID_LOG_INFO;
        case GGML_LOG_LEVEL_DEBUG: return ANDROID_LOG_DEBUG;
        default:                   return ANDROID_LOG_DEFAULT;
    }
}

static inline void clackpad_llama_android_log_callback(enum ggml_log_level level,
                                                         const char *text,
                                                         void * /*user*/) {
    const int prio = clackpad_llama_android_prio_from_ggml(level);
    if (!clackpad_llama_should_log(prio)) return;
    __android_log_write(prio, LOG_TAG, text);
}
