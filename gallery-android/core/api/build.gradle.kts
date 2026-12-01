plugins {
  id("gallery.jvm")
  id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
  api(project(":core:model"))
  api(libs.coroutines.core)
  implementation(libs.serialization.json)
  testImplementation(project(":bench:pure"))
  testImplementation(libs.coroutines.test)
}

// The action matrix, exported from the Flutter app.
tasks.test {
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("fixtures/actions"))
}
