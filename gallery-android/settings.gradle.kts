pluginManagement {
  includeBuild("build-logic")
  repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
  }
}

dependencyResolutionManagement {
  repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "gallery-android"

// Every module is also listed in build-logic's ModuleGraph, with the modules it may see.
include(":app")
include(":core:model", ":core:api", ":core:http", ":core:rest", ":core:db", ":core:db-bench", ":core:device", ":core:sync")
include(":core:backup", ":core:media", ":core:image")
include(":ui:design", ":ui:map", ":ui:motion", ":ui:timeline")
include(
  ":feature:actions", ":feature:backup", ":feature:cleanup", ":feature:collections", ":feature:connect", ":feature:folders", ":feature:locked",
  ":feature:memories", ":feature:people", ":feature:photos", ":feature:places", ":feature:search", ":feature:settings", ":feature:sharing", ":feature:shell", ":feature:widget",
)
include(":testing:fixtures", ":testing:conformance")
include(":bench", ":bench:probe", ":bench:host", ":bench:pure")
