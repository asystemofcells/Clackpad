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
}
rootProject.name = "HorizKeeb"
include(":app")
// Isolated native (NDK/CMake) build for local GGUF inference — see that
// module's build.gradle.kts kdoc for why this lives in its own module rather
// than :app's own build script.
include(":llama-native")
