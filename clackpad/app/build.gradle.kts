plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "xyz.mdhv.clackpad"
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
        versionCode = 49
        versionName = "1.2.0"
        // MediaPipe ships native libs for every ABI; real phones are arm only, so
        // drop the x86/x86_64 (emulator) variants to keep the APK ~28 MB smaller.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    // The word-relationship graph (graph.html + the vendored AntV G6 renderer +
    // the WordNet-derived TSVs) lives in mbaliga/Shared-Libraries-asoc and is
    // pulled in as a git submodule. Android merges these into the APK's assets,
    // so GraphActivity's AssetManager reaches them exactly as if they were still
    // under src/main/assets — which is where the only copy used to be.
    //
    // An asset source-set, NOT includeBuild + a dev.aarso coordinate like the
    // other shared modules: an Android library module would drag that repo's AGP
    // (8.9.1) into this build's graph, and Gradle refuses to run two AGP versions
    // at once. This app is pinned to 8.13.2, the floor for compileSdk 36 that
    // Play requires from 2026-08-31, so the lockstep is unsatisfiable. The
    // package deliberately ships no Gradle plugin to sidestep exactly that; see
    // shared-libraries/word-graph/README.md.
    //
    // The submodule must actually be checked out — `git submodule update --init`,
    // or `submodules: recursive` on actions/checkout. A plain clone leaves this
    // directory empty and the graph screen renders blank.
    sourceSets["main"].assets.srcDir("../../shared-libraries/word-graph/assets")

    // The multilingual dictionary + KanjiVG stroke-order data (mldict/) rides in
    // the same submodule for the same reasons as word-graph above: it is ~46 MB
    // of generated data with no code in it, an asset source-set keeps it out of
    // the AGP version lockstep entirely, and Android merges it into the APK so
    // HorizKeebService's dict.clackpad.local interceptor and DictionaryActivity's
    // AssetManager reach it exactly like the English defs/ shards they sit
    // beside. Regenerate with scripts/build_multilang_dict.sh, never by hand.
    sourceSets["main"].assets.srcDir("../../shared-libraries/multilang-dict/assets")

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
    // HEALTH-RECOVERY H3 — the shared crash-recovery screen. Zero-dependency, plain
    // android.widget (no Compose, no Material), so it adds no UI stack of its own —
    // that independence is why an app forbidden from depending on Hyle can take it.
    // Taken as a subproject rather than the `dev.aarso:crash-recovery:1.4.0`
    // composite-build coordinate; see clackpad/settings.gradle.kts for why the
    // composite is unusable here (AGP lockstep).
    implementation(project(":crash-recovery"))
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
    // Only pulled in for ML Kit GenAI's ListenableFuture-based callback API in
    // AiEngine.kt; nothing else in the app touches Guava (MediaPipe's
    // LlmInference API in LocalModelAi.kt does not need it).
    implementation("com.google.guava:guava:33.2.1-android")

    // Google Play Billing — one-time "Clackpad Pro" unlock.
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
    implementation("com.android.billingclient:billing:9.1.0")

    // Downloadable on-device LLM (MediaPipe LLM Inference). Runs a user-downloaded
    // .task model fully on-device, on a wide range of phones (no flagship AICore
    // required). Optional: only exercised once the user downloads a model.
    implementation("com.google.mediapipe:tasks-genai:0.10.24")

    // Downloadable on-device LLM, second runtime: llama.cpp for the .gguf models
    // the bundled model catalogue lists (ModelCatalogue.kt). See
    // llama-native/build.gradle.kts for the native build itself; LocalGgufAi.kt
    // is this module's Clackpad-side wrapper.
    implementation(project(":llama-native"))

    // Model-catalogue coverflow (task #18) — first JVM unit tests this project
    // has ever had (see app/src/test/kotlin/.../ModelFitVerdictTest.kt). Only
    // ModelFitVerdict.kt/ModelCatalogue.isTaskCompatible are exercised this
    // way: both are deliberately Android-free pure functions, so a plain
    // JUnit4 run needs nothing more than this one test-scoped dependency —
    // no Robolectric, no instrumentation, no emulator.
    testImplementation("junit:junit:4.13.2")

    // TEST SCOPE ONLY — never packaged into the APK. The Wordbook's
    // SharedPreferences-JSON -> SQLite migration parses the legacy blob with
    // org.json, and org.json in the unit-test `android.jar` is a stub whose
    // every method throws "not mocked". Putting the real (public-domain)
    // reference implementation on the *test* classpath lets
    // WordbookMigrationTest run the actual conversion over a realistic old
    // blob instead of a hand-mocked stand-in. At runtime the app keeps using
    // the platform's own org.json exactly as before — this adds nothing to
    // the shipped app and no new runtime capability of any kind.
    testImplementation("org.json:json:20240303")
}
