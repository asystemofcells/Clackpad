plugins {
    // Pinned to match mbaliga/Hyle-Design-System's AGP exactly — Gradle composite builds
    // (includeBuild, used to resolve dev.aarso:crash-recovery) require every participating
    // build to use the SAME AGP version, or the build fails with "Using multiple versions
    // of the Android Gradle plugin ... in the same build is not allowed." (Also requires
    // the Gradle wrapper bump below — AGP 8.9.1's minimum is Gradle 8.11.1.)
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
}
