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
        versionCode = 173
        versionName = "4.2.0"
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

    // The default sticker library (Bao, Fauna, Flora) rides in the same submodule
    // for the same reasons: pure data, no code, kept out of the AGP lockstep. The
    // packs' source of truth is shared-libraries/stickers/<pack>/; android-assets/
    // is the pngquant-optimised copy laid out as assets/default_stickers/<pack>/
    // <category>/<file>.png plus a manifest, which DefaultStickers.kt seeds into
    // the app-private sticker folder on first run (and re-seeds on version bumps).
    // Regenerate with stickers/tools/build_android_assets.py, never by hand.
    sourceSets["main"].assets.srcDir("../../shared-libraries/stickers/android-assets")

    // The Analytics chart kit (ASOC.viz, Apache-2.0: viz.js and viz-charts.js from
    // mbaliga/Shared-Libraries-asoc web/viz-kit) is NOT vendored here. The `copyVizKit` task below copies the two
    // files out of the submodule into build/generated/viz-kit/assets/viz-kit/ at build time, and that folder is an asset
    // root, so AnalyticsVizHost serves them as assets/viz-kit/*.js. If the pinned submodule does not contain web/viz-kit
    // (an older pin), the task warns and copies nothing: the APK has no kit, AnalyticsVizHost.available() is false and
    // the Analytics screen draws its native tiles. Attribution: NOTICE.md, `asoc-viz`.
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/viz-kit/assets"))

    // The 16 default GIFs (src/main/assets/default_gifs/: the .gif files + manifest.json)
    // need no source-set line — src/main/assets is already an asset root — and nothing in
    // this file (no noCompress/androidResources block, no packaging excludes, no lint
    // options; shrinkResources never touches assets/) changes how they are packaged. AGP's
    // default no-compress list includes .gif, so they are stored as-is and the APK grows by
    // about the files' size (~9 MB). DefaultGifs.kt seeds them into filesDir/gifs; see
    // docs/DEFAULT_GIFS.md (including the licensing note for these third-party clips).

    // The Toolz sticker pack was withdrawn (DefaultStickers.REMOVED_PACKS) but its 28 PNGs still sit in the shared-libraries
    // submodule this build pins. aapt2 matches ignore patterns against file and folder NAMES, so "!toolz" drops the
    // default_stickers/toolz/ folder from the APK. The value is AGP's default pattern plus that entry (setting it replaces
    // the default). No other asset folder is named "toolz".
    androidResources {
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~:!toolz"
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
            // R8 code shrinking/obfuscation is wired up in proguard-rules.pro
            // (which keeps every @JavascriptInterface method the WebView bridge
            // reaches by name) but is deliberately left OFF.
            //
            // The comment that used to sit here justified that with "this AGP
            // version (8.3.2)" and an R8 whose kotlinx-metadata-jvm could not
            // parse Kotlin metadata past 2.0.0. That justification EXPIRED — the
            // project is on AGP 8.13.2 (clackpad/build.gradle.kts) and that
            // failure no longer reproduces. What follows was measured on this
            // tree in DEBLOAT D6, not inferred:
            //
            //  * `isMinifyEnabled = true` + `:app:bundleRelease` fails, but for a
            //    different and much smaller reason: R8 reports five missing
            //    com.google.protobuf.* classes referenced by
            //    com.google.mediapipe.tasks.genai. The five -dontwarn lines AGP
            //    writes to build/outputs/mapping/release/missing_rules.txt are
            //    now already in proguard-rules.pro (inert while this flag is
            //    false), so the flip is a one-line change, not a research task.
            //  * With those rules present the bundle BUILDS, and the measured
            //    saving is 98,388,646 B -> 96,800,562 B: -1,588,084 B, -1.6%.
            //    Small, because this AAB is dominated by assets (~39.7 MB of
            //    multilang-dict) and native libraries, not by dex.
            //
            // Left off on purpose all the same: R8 rewrites every stack trace and
            // every reflective lookup, and this is the release where the owner
            // needs the keyboard-health traces to be trustworthy. Flip it in its
            // own release, after a manual pass over every Settings screen.
            //
            // ROUND 30: the shipped default is unchanged (OFF), but the flip is now
            // a switch instead of an edit, so the R8 build can be produced and
            // checked on demand: `./gradlew :app:assembleRelease -Pclackpad.minify=true`
            // then `scripts/check_r8_release.sh` (mapping + keep-rule proof) and the
            // checklist in docs/RELEASE_CHECKLIST.md. The rules in proguard-rules.pro
            // are what that run exercises; ProguardRulesTest pins them.
            isMinifyEnabled = providers.gradleProperty("clackpad.minify").orNull == "true"
            // Keep this OFF even after minify is flipped on. SettingsActivity,
            // DictionaryActivity and ReviewActivity resolve nearly every drawable
            // reflectively through resources.getIdentifier(...) — including the
            // alias drawables added in DEBLOAT D4 — and strict resource shrinking
            // deletes exactly those. Enabling it needs shrinkMode="safe" plus
            // explicit tools:keep for keycap_*, tile_*, empty_bowl and ic_*, and a
            // manual pass over every settings screen to confirm nothing vanished.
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

    // Interface language (AppLocale, Settings > About > Language): below Android 13 the app applies the chosen locale
    // itself, so the Play-delivered install must carry ALL of values-hi/-es/-de, not just the device's language. With the
    // default per-language splits a Spanish-phone user who picks Hindi would get English (lint: AppBundleLocaleChanges).
    // Four small string tables; the bundle grows by well under 100 KB.
    bundle {
        language { enableSplit = false }
    }

    // lint.xml documents every issue id that is turned down and why; everything else stays on, and errors fail the build.
    lint {
        lintConfig = file("lint.xml")
        abortOnError = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // Skin-parity harness (Wave E1 follow-up): SkinParityRenderTest.kt rasterises
    // the native painters under Robolectric so they can be diffed against
    // keyboard.html's own rendering. isIncludeAndroidResources lets Robolectric's
    // ResourceTable resolve this module's real drawables (R.drawable.ic_key_bksp
    // etc — KeycapPainter.bkspDrawable()/enterDrawable() load them through
    // ContextCompat.getDrawable(context, ...), which needs a real resource
    // table, not the empty one unit tests get by default).
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            // The harness is opt-in (see SkinParityRenderTest's own
            // Assume.assumeTrue gate) so the normal `test` task is unaffected
            // by its cost; forward -Dskinparity=<val> into the test JVM only
            // when it's actually set — forwarding an empty string here would
            // make System.getProperty("skinparity") non-null on every run and
            // defeat the gate.
            all {
                System.getProperty("skinparity")?.let { p -> it.systemProperty("skinparity", p) }
                // Prediction benchmark (PredictionBenchmarkTest): gated the same way, so an
                // ordinary `test` run never sees these. A benchmark run must always execute
                // (never be satisfied from Gradle's up-to-date cache: the data it reads is outside
                // the task's declared inputs).
                for (k in listOf("bench", "bench.data", "bench.split", "bench.out", "bench.scale", "bench.dump", "bench.commit")) {
                    System.getProperty(k)?.let { v -> it.systemProperty(k, v) }
                }
                if (System.getProperty("bench") != null) it.outputs.upToDateWhen { false }
                // Gradle/AGP's default unit-test worker heap (512m) is too
                // small for this suite's scale (1300+ tests, many rasterising
                // real bitmaps through Robolectric's native graphics mode —
                // see the skin-parity harness above). Past ~512m of pressure
                // a worker throws OutOfMemoryError on a bitmap allocation
                // (DataBufferInt) and then, rather than failing just that one
                // test, the JVM wedges: CPU time stops advancing while the
                // process stays alive, hanging the whole run (confirmed via
                // ps across three separate full-suite attempts, each dying at
                // the same OOM site before stalling). Raising the ceiling
                // removes the memory pressure that triggers it.
                //
                // Round 19 grew the suite to ~2100 tests (more Robolectric
                // sandboxes: landscape, several densities, per-field service
                // rigs) and a single worker again died with OutOfMemoryError
                // ~1400 tests in, so the rest never ran. A bigger ceiling plus
                // a fresh worker every 150 test classes keeps retained
                // sandboxes from accumulating for the whole run.
                it.maxHeapSize = "2560m"
                it.setForkEvery(150L)
                // CI runs the 5,000+ tests in several workers at once (-PtestForks=3); one at a time is the default.
                it.maxParallelForks = (project.findProperty("testForks") as String?)?.toIntOrNull() ?: 1
                // Robolectric's FileDescriptor interceptor reflects into java.io.FileDescriptor.fd when a
                // ParcelFileDescriptor is closed (ContentResolver.openInputStream on our FileProvider, as in
                // DefaultGifsFirstRunTest's GIF insert). On JDK 17 that throws InaccessibleObjectException
                // unless java.io is opened to the test classpath, and the read silently comes back empty.
                it.jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED")
            }
        }
    }
}


// See the `sourceSets` comment on the viz-kit asset root: copy (never vendor) the kit's two files at build time.
// -PvizKitDir=<dir holding viz.js and viz-charts.js> points the copy at another checkout of the kit (a build, or a test, made
// before the submodule pin contains web/viz-kit); the default is the submodule.
val vizKitSrc = providers.gradleProperty("vizKitDir").map { layout.projectDirectory.dir(it) }
    .orElse(layout.projectDirectory.dir("../../shared-libraries/web/viz-kit"))
val copyVizKit = tasks.register<Copy>("copyVizKit") {
    from(vizKitSrc) { include("viz.js", "viz-charts.js") }
    into(layout.buildDirectory.dir("generated/viz-kit/assets/viz-kit"))
    doFirst {
        val dir = vizKitSrc.get().asFile
        if (!dir.resolve("viz.js").isFile) {
            logger.warn("copyVizKit: $dir has no viz.js (the shared-libraries pin predates web/viz-kit). " +
                "The Analytics charts will use the native tiles in this build.")
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(copyVizKit) }

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    // Installs the bundled baseline profile (src/main/baseline-prof.txt) at first run so hot startup and
    // typing paths are AOT-compiled; this is what raises the Play "code optimization" percentage.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    // Inline autofill suggestions (native keyboard path only, API 30+ — see
    // HorizKeebService.onCreateInlineSuggestionsRequest/onInlineSuggestionsResponse
    // and InlineSuggestionStrip.kt). Without accepting inline suggestions, Android
    // falls back to its own floating autofill dropdown drawn OVER the IME (the
    // reported "stuck rounded rectangle" showing a contact name) because this IME
    // never told the platform it can render them itself. InlinePresentationSpec/
    // InlineSuggestionsRequest/UiVersions/InlineSuggestionUi all live in this
    // artifact, not in core-ktx or the platform SDK jar alone.
    implementation("androidx.autofill:autofill:1.1.0")
    // HEALTH-RECOVERY H3 — the shared crash-recovery screen. Zero-dependency, plain
    // android.widget (no Compose, no Material), so it adds no UI stack of its own —
    // that independence is why an app forbidden from depending on Hyle can take it.
    // Taken as a subproject rather than the `com.asystemofcells:crash-recovery:1.4.0`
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
    // 19.0.0 (was 18.1.0): the only change that matters here is that its libdigitalink.so is 16 KB page-aligned
    // (18.1.0's was not; lint Aligned16KB), which Google Play requires for apps targeting Android 15+.
    implementation("com.google.mlkit:digital-ink-recognition:19.0.0")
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

    // Skin-parity harness (Wave E1 follow-up) — SkinParityRenderTest.kt rasterises
    // CasePainter/KeycapPainter on the JVM via Robolectric's native (Skia-backed)
    // graphics mode so they can be diffed pixel-for-pixel against keyboard.html.
    // TEST SCOPE ONLY, same as junit/org.json above — never packaged into the APK.
    testImplementation("org.robolectric:robolectric:4.14.1")
}
