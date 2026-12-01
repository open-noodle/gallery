plugins {
  id("gallery.jvm")
  `java-test-fixtures`
}

dependencies {
  implementation(project(":core:api"))
  // Only the interface: which SQLite runs is passed in. On the JVM the tests run the same version the app bundles.
  api(libs.sqlite)
  testFixturesImplementation(project(":core:api"))
  // For the tests of modules that run on this database.
  testFixturesApi(libs.sqlite.bundled)
  testImplementation(libs.sqlite.bundled)
  testImplementation(libs.coroutines.test)
  testImplementation(libs.serialization.json)
}

// Scenarios recorded from the Flutter app, shared with it.
tasks.test {
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  if (providers.gradleProperty("benchmark").isPresent) {
    systemProperty("gallery.benchmark", "true")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
  }
}
