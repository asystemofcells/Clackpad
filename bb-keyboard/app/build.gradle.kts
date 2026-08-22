plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.clackpad.ime"
    compileSdk = 36
    // Pinned so :app's own native-lib packaging step (stripping debug symbols
    // from every merged .so, including :llama-native's) uses the SAME NDK
    // that :llama-native's build.gradle.kts pins for its actual compile —
    // see that file's comment. Left unset before, :app silently picked
    // whichever NDK AGP resolves by default, which is exactly the kind of
    // mismatch worth pinning against once a module in this project actually
    // ships native libraries that need stripping.
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "xyz.mdhv.clackpad"
        minSdk = 28          // Android 9 — covers RedMagic 11 Pro
        // Android 16. Google Play requires targetSdk 36 for all new app
        // updates from 2026-08-31 (extension window to 2026-11-01). The three
        // targeting behavior changes this pulls in — mandatory edge-to-edge,
        // predictive back on by default, and large-screen orientation
        // overrides — are each handled explicitly; see the P3.2 notes in
        // docs/REMAINING.md and the inset/back wiring in SettingsActivity.
        targetSdk = 36
        // Live Play listing's last accepted upload was vc42 (clackpad-1.0.0);
        // this repo's versionCode/versionName had drifted out of sync with it.
        versionCode = 43
        versionName = "1.0.1"
        // MediaPipe ships native libs for every ABI; real phones are arm only, so
        // drop the x86/x86_64 (emulator) variants to keep the APK ~28 MB smaller.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // Store flavors — see docs/ARCHITECTURE_NOTES.md "Flavor design" for the
    // full recon/verdict writeup this split is based on.
    //
    // `play`  — today's behavior, unchanged: Play Billing + ML Kit GenAI/Smart
    //           Reply/Digital Ink, all Play-services-tied deps present.
    // `foss`  — for F-Droid / non-Play stores. Drops every dependency that is
    //           either nonfree or requires Play services at compile time
    //           (billing-ktx, all `com.google.mlkit:*`, and guava — which is
    //           only pulled in for ML Kit GenAI's Future callback API). Kept
    //           in BOTH: core-ktx, Shizuku, MediaPipe (`tasks-genai` — pure
    //           on-device native inference, no Play/Google tie at all).
    //           `BillingManager`/`AiEngine`/`InkRecognizer` get a same-surface
    //           stub in `app/src/foss/kotlin/...` so shared `src/main` code
    //           (SettingsActivity, HorizKeebService) compiles unmodified.
    //
    // Orthogonal to the `debug`/`release` build-type axis — variants become
    // `playDebug`, `playRelease`, `fossDebug`, `fossRelease`. `applicationId`
    // stays `com.clackpad.ime` for BOTH (no suffix): F-Droid convention is to
    // ship under the same id as the "real" app, and update-in-place over an
    // existing `play` install is explicitly not a requirement here.
    flavorDimensions += "store"
    productFlavors {
        create("play") { dimension = "store" }
        create("foss") { dimension = "store" }
    }

    buildFeatures {
        aidl = true          // Shizuku user-service interface
        buildConfig = true   // CLACKPAD_DEBUG_METRICS flag (P0.2)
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
            // Gates ClackMetric span instrumentation (P0.3) and the debug
            // perf overlay. On by default in debug, off in release.
            buildConfigField("boolean", "CLACKPAD_DEBUG_METRICS", "true")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Use the release upload key when its env keystore is present;
            // otherwise leave unsigned (CI debug-APK flow is unaffected).
            if (System.getenv("CLACKPAD_KEYSTORE") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            buildConfigField("boolean", "CLACKPAD_DEBUG_METRICS", "false")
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
    //
    // `play`-flavor only from here down: every dep in this block is either
    // Google-proprietary or requires Play services at compile/runtime, so
    // F-Droid's inclusion policy forbids shipping them in `foss`. The `foss`
    // flavor's AiEngine/InkRecognizer/BillingManager stubs
    // (app/src/foss/kotlin/...) need none of these — see docs/ARCHITECTURE_NOTES.md
    // "Flavor design" for the per-dependency verdict table.
    "playImplementation"("com.google.mlkit:smart-reply:17.0.4")
    // Handwriting → text (Draw mode). On-device; the language model downloads on
    // first use and recognition then runs locally.
    "playImplementation"("com.google.mlkit:digital-ink-recognition:18.1.0")
    "playImplementation"("com.google.mlkit:genai-rewriting:1.0.0-beta1")
    "playImplementation"("com.google.mlkit:genai-proofreading:1.0.0-beta1")
    // Only pulled in for ML Kit GenAI's ListenableFuture-based callback API in
    // AiEngine.kt; nothing else in the app touches Guava (MediaPipe's
    // LlmInference API in LocalModelAi.kt does not need it).
    "playImplementation"("com.google.guava:guava:33.2.1-android")

    // Google Play Billing — one-time "Clackpad Pro" unlock. `play` only: the
    // `foss` flavor's BillingManager stub has no billing flow to launch.
    // v9 rather than the minimum-compliant v8: Play retires each major after two
    // years, so v8 would put us straight back here on 2026-08-31's successor
    // deadline (2027-08-31) while v9 runs to 2028-08-31. The only call-site cost
    // over v8 is nil — both share the v8 `QueryProductDetailsResult` callback
    // shape that replaced v7's raw `List<ProductDetails>` (see BillingManager).
    //
    // `billing`, NOT `billing-ktx`, and that is load-bearing: billing-ktx 9.1.0
    // is built against Kotlin 2.3.0 and its metadata is unreadable to this
    // project's Kotlin 2.1.0, which hard-fails compilation. BillingManager never
    // touched the ktx surface in the first place — it is entirely callback-based
    // Java API — so the core artifact is a strict subset of what was in use, and
    // dropping -ktx costs nothing while avoiding a whole-project Kotlin bump.
    // If the coroutine extensions are ever genuinely wanted, the Kotlin version
    // has to move first.
    "playImplementation"("com.android.billingclient:billing:9.1.0")

    // Downloadable on-device LLM (MediaPipe LLM Inference). Runs a user-downloaded
    // .task model fully on-device, on a wide range of phones (no flagship AICore
    // required). Optional: only exercised once the user downloads a model.
    implementation("com.google.mediapipe:tasks-genai:0.10.24")

    // Downloadable on-device LLM, second runtime: llama.cpp for the .gguf models
    // the bundled model catalogue lists (ModelCatalogue.kt). Shared across BOTH
    // store flavors, deliberately — unlike ML Kit, llama.cpp has zero Play-services
    // dependency, so restricting it to `play` would defeat the point of `foss`
    // having local AI too. See llama-native/build.gradle.kts for the native build
    // itself; LocalGgufAi.kt is this module's Clackpad-side wrapper.
    implementation(project(":llama-native"))

    // Model-catalogue coverflow (task #18) — first JVM unit tests this project
    // has ever had (see app/src/test/kotlin/.../ModelFitVerdictTest.kt). Only
    // ModelFitVerdict.kt/ModelCatalogue.isTaskCompatible are exercised this
    // way: both are deliberately Android-free pure functions, so a plain
    // JUnit4 run needs nothing more than this one test-scoped dependency —
    // no Robolectric, no instrumentation, no emulator.
    testImplementation("junit:junit:4.13.2")
}
