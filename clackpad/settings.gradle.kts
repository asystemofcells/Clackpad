pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
    // Version catalog for :crash-recovery (included below). That module lives in
    // the shared-libraries submodule and its build script is written against a
    // catalog named `libs`; the catalog its OWN build supplies pins AGP 8.9.1,
    // which this app cannot use (see the :crash-recovery comment in the include
    // block). Supplying the catalog HERE is what lets the module compile with
    // THIS app's toolchain instead.
    //
    // The two plugin aliases are deliberately withoutVersion(): the root
    // build.gradle.kts already puts both plugins on the build classpath with
    // `apply false`, and Gradle rejects a versioned request for a plugin that is
    // already on the classpath ("compatibility cannot be checked"). Versions
    // therefore live in exactly one place — clackpad/build.gradle.kts.
    versionCatalogs {
        create("libs") {
            plugin("android-library", "com.android.library").version("8.13.2")
            plugin("kotlin-android", "org.jetbrains.kotlin.android").version("2.1.0")
            library("junit", "junit:junit:4.13.2")
        }
    }
}
rootProject.name = "HorizKeeb"
include(":app")
// Isolated native (NDK/CMake) build for local GGUF inference — see that
// module's build.gradle.kts kdoc for why this lives in its own module rather
// than :app's own build script.
include(":llama-native")

// HEALTH-RECOVERY H3 — the shared crash-recovery screen (com.asystemofcells:crash-recovery),
// installed by ClackpadApp and shown by SettingsActivity.onCreate. Until now this
// module existed in the repo and was in NO build at all, which is precisely why the
// owner opened Clackpad after an IME death and was offered nothing.
//
// Included as a PLAIN SUBPROJECT pointing at the submodule directory, NOT as
// `includeBuild("../shared-libraries")`. That was tried first and is unusable:
// shared-libraries is itself an Android build pinned to AGP 8.9.1 (see its
// settings.gradle.kts, "AGP LOCKSTEP (D-Q)"), Gradle refuses to run two AGP
// versions in one composite graph, and this app is pinned to 8.13.2 — the floor
// for compileSdk 36 that Play requires from 2026-08-31. The lockstep is therefore
// unsatisfiable, exactly as that file already predicted for word-graph. Taking the
// module as a subproject sidesteps it entirely: the sources build with THIS build's
// AGP, Kotlin and JDK, and shared-libraries' own build is never evaluated.
//
// This DOES mean the submodule must be checked out (`git submodule update --init`,
// or `submodules: recursive` — both release workflows already do this) or the
// configuration phase fails. The guard below turns that from a cryptic Gradle
// error into a sentence that says what to run; :app's dependency on it is
// unconditional, so a missing submodule is a hard stop either way rather than a
// silently unprotected build.
val crashRecoveryDir = file("../shared-libraries/crash-recovery")
require(crashRecoveryDir.resolve("build.gradle.kts").exists()) {
    "shared-libraries/crash-recovery is missing. Run: git submodule update --init --recursive"
}
include(":crash-recovery")
project(":crash-recovery").projectDir = crashRecoveryDir
