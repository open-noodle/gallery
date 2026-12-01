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
include(":core:model", ":core:api", ":core:http", ":core:rest", ":core:db", ":core:sync")
include(":core:backup", ":core:media", ":core:image")
include(":ui:design", ":ui:motion", ":ui:timeline")
include(":feature:connect")
include(":bench", ":bench:probe", ":bench:host", ":bench:pure")
