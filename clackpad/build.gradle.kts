plugins {
    // AGP 8.13.x is the floor for compileSdk 36 (Android 16) — AGP 8.3 refuses
    // to compile against it. Bumped together with the wrapper (Gradle 8.14.3,
    // AGP 8.13's minimum is 8.13) for the Play targetSdk-36 deadline.
    id("com.android.application") version "8.13.2" apply false
    // HEALTH-RECOVERY H3 — :crash-recovery (the shared-libraries submodule, taken
    // as a subproject; see settings.gradle.kts) is an Android LIBRARY. Declared
    // here so the plugin is on the build classpath at the same version as the
    // application plugin; the module itself requests it without a version.
    id("com.android.library") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
}
