plugins {
  id("gallery.jvm")
  id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
  api(project(":core:model"))
  api(libs.coroutines.core)
  api(libs.serialization.json)
  testImplementation(project(":bench:pure"))
  testImplementation(project(":testing:fixtures"))
  testImplementation(libs.coroutines.test)
}

// The action matrix and the album sort, exported from the Flutter app.
tasks.test {
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("fixtures/actions"))
  inputs.dir(layout.settingsDirectory.dir("fixtures/album_sort")).withPropertyName("albumSort")
  inputs.dir(layout.settingsDirectory.dir("fixtures/people_collections")).withPropertyName("peopleCollections")
}
