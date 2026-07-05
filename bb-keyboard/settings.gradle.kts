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
// Narrow, deliberate addition: brings in mbaliga/Hyle-Design-System ONLY for its
// :crash-recovery module (dev.aarso:crash-recovery — no dependency on :hyle). Clackpad has
// its own design language and must never depend on Hyle (D-L) — this resolves nothing from
// :hyle. Update the pin with:
//   git -C hyle-design-system fetch && git -C hyle-design-system checkout <sha> && git add hyle-design-system
includeBuild("hyle-design-system")

rootProject.name = "HorizKeeb"
include(":app")
