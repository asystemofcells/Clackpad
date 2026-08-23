plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "xyz.mdhv.clackpad"
    compileSdk = 36
    ndkVersion = "26.1.10909125"

    defaultConfig {
        applicationId = "xyz.mdhv.clackpad"
        minSdk = 28          // Android 9 — covers RedMagic 11 Pro
        // Android 16. Play requires targetSdk 36 for app updates from
        // 2026-08-31; uploads that miss it are rejected outright.
        targetSdk = 36
        versionCode = 48
        versionName = "1.1.0"
        // MediaPipe ships native libs for every ABI; real phones are arm only, so
        // drop the x86/x86_64 (emulator) variants to keep the APK ~28 MB smaller.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildFeatures {
        aidl = true          // Shizuku user-service interface
    }

    signingConfigs {
        // Sign every debug build with one committed keystore so installs update
        // in place. Without this, CI generates a fresh debug key each run and the
        // changed signature makes Android reject the update ("App not installed"),
        // forcing an uninstall/reinstall. A debug keystore is not a secret.
        getByName("debug") {
            storeFile = file("clackpad-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        // Release signing for the Play upload key. Secrets are supplied via env
        // (CLACKPAD_KEYSTORE / _PASSWORD / _ALIAS / _KEY_PASSWORD) so nothing
        // sensitive is committed. See LAUNCH.md. Falls back silently if unset.
        create("release") {
            val ksPath = System.getenv("CLACKPAD_KEYSTORE")
            if (ksPath != null && file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("CLACKPAD_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("CLACKPAD_KEY_ALIAS")
                keyPassword = System.getenv("CLACKPAD_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // App optimization (R8 shrink/obfuscate + unused-resource strip) is
            // wired up in proguard-rules.pro (which explicitly keeps every
            // @JavascriptInterface method the WebView bridge calls by reflection)
            // but left OFF here: this AGP version (8.3.2) bundles an R8 whose
            // kotlinx-metadata-jvm only parses Kotlin metadata up to 2.0.0, and
            // the genai-rewriting/genai-proofreading dependencies (and the
            // project's own Kotlin stdlib) ship 2.1.0 metadata, so
            // minifyReleaseWithR8 hard-fails with "Provided Metadata instance
            // has version 2.1.0, while maximum supported version is 2.0.0."
            // The real fix is upgrading AGP to a version with a newer bundled R8
            // — a build-system-wide change with its own regression surface, not
            // something to force through blind in the same pass as everything
            // else here with no emulator to catch a break. Flip both back on
            // once AGP is upgraded; proguard-rules.pro is ready for it.
            isMinifyEnabled = false
            isShrinkResources = false
            // Bundle native debug symbols so Play can symbolicate crashes in the
            // ML Kit / MediaPipe .so libraries (clears the "no debug symbols" warning).
            // SYMBOL_TABLE keeps function names for symbolication but omits the full
            // DWARF debug info, so the bundle is far smaller (less Actions/repo storage
            // and a smaller download) while still satisfying Play's requirement.
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Use the release upload key when its env keystore is present;
            // otherwise leave unsigned (CI debug-APK flow is unaffected).
            if (System.getenv("CLACKPAD_KEYSTORE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // Shizuku — optional system-pointer control (real trackpad on supported devices)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // Phase 5 — on-device AI. All inference runs on-device; nothing is transmitted.
    // Smart Reply (5c) is a classic on-device model that runs on essentially any
    // device. GenAI Rewriting/Proofreading (5b) are backed by Gemini Nano and only
    // activate on supported chipsets (Snapdragon 8 Elite, Dimensity 9400, Exynos
    // 2500); on everything else AiEngine reports unsupported and the UI hides.
    implementation("com.google.mlkit:smart-reply:17.0.4")
    // Handwriting → text (Draw mode). On-device; the language model downloads on
    // first use and recognition then runs locally.
    implementation("com.google.mlkit:digital-ink-recognition:18.1.0")
    implementation("com.google.mlkit:genai-rewriting:1.0.0-beta1")
    implementation("com.google.mlkit:genai-proofreading:1.0.0-beta1")
    // Inline translation (value-add): classic on-device NMT, not chipset-gated —
    // works on essentially any device. Per-language models download on first use.
    implementation("com.google.mlkit:translate:17.0.3")
    // Detects the source language automatically so translation works both ways
    // (typing in a foreign language, or translating incoming foreign text).
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.guava:guava:33.2.1-android")

    // Google Play Billing — one-time "Clackpad Pro" unlock.
    // `billing`, NOT `billing-ktx`: billing-ktx 9.1.0 is built against Kotlin
    // 2.3.0 and its metadata is unreadable to this project's Kotlin 2.1.0, which
    // hard-fails compilation. BillingManager is entirely callback-based Java API
    // and never touched the ktx surface, so the core artifact is a strict superset
    // of what was in use. Wanting the coroutine extensions means moving Kotlin first.
    implementation("com.android.billingclient:billing:9.1.0")

    // Downloadable on-device LLM (MediaPipe LLM Inference). Runs a user-downloaded
    // .task model fully on-device, on a wide range of phones (no flagship AICore
    // required). Optional: only exercised once the user downloads a model.
    implementation("com.google.mediapipe:tasks-genai:0.10.24")
}
