plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Isolated exactly the way Nooz's own :core:inference module is (a sibling
// app in this owner's constellation that ships the same engine) — a real
// C/C++ native build (llama.cpp, fetched from upstream source at a pinned
// commit and compiled here) has no business living inside :app's own build
// script, and giving it its own abiFilters lets it be arm64-v8a-only WITHOUT
// touching :app's existing [arm64-v8a, armeabi-v7a] filter, which every
// other native lib (MediaPipe) still needs. See docs/ARCHITECTURE_NOTES.md's
// "Local GGUF inference (llama.cpp port)" section for the full writeup —
// this module was verified to actually build in this repo's CI environment
// before being wired into :app (real compile, real measured .so size).
android {
    namespace = "xyz.mdhv.clackpad.llama"
    compileSdk = 36

    // Pinned rather than "whatever's on the machine" — this is the first
    // native (NDK/CMake) build in this project, and Nooz's own comment on the
    // identical setup applies verbatim: an explicit, known-good version keeps
    // it reproducible across local machines and CI. AGP/sdkmanager
    // auto-downloads it on demand.
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 28
        // arm64-v8a ONLY, deliberately narrower than :app's [arm64-v8a,
        // armeabi-v7a]: Nooz has never built this for armeabi-v7a either (see
        // its own build.gradle.kts comment), so an armeabi-v7a attempt here
        // would be genuinely untested territory, not a known-good port. A
        // 32-bit device simply has no libclackpad-llama.so in the APK and
        // LlamaCppEngine.isAvailable() reports false — see that class's kdoc.
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += "-DCMAKE_BUILD_TYPE=Release"
            }
        }
    }
    // A clean build of this module compiles real C/C++ source from scratch
    // (see src/main/cpp/CMakeLists.txt) and takes on the order of a couple of
    // minutes — measured directly in this repo's build environment, not an
    // estimate.
    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
