plugins {
    // AGP 8.13.x is the floor for compileSdk 36 (Android 16) — AGP 8.3 refuses
    // to compile against it. Bumped together with the wrapper (Gradle 8.14.3,
    // AGP 8.13's minimum is 8.13) for the Play targetSdk-36 deadline.
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
}
