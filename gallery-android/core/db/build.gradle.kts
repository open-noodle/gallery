plugins {
  id("gallery.jvm")
  `java-test-fixtures`
}

dependencies {
  implementation(project(":core:api"))
  // Only the interface: which SQLite runs is passed in. On the JVM the tests run the same version the app bundles.
  api(libs.sqlite)
  testFixturesImplementation(project(":core:api"))
  testFixturesImplementation(libs.sqlite.bundled)
  testImplementation(project(":bench:pure"))
  testImplementation(libs.sqlite.bundled)
  testImplementation(libs.coroutines.test)
  testImplementation(libs.serialization.json)
}

// Scenarios recorded from the Flutter app, shared with it.
tasks.test {
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  // Drift's description of the Flutter app's database.
  systemProperty("gallery.drift", layout.settingsDirectory.dir("../mobile/drift_schemas/main").asFile.path)
  for (name in listOf("flutter", "ours")) providers.gradleProperty(name).orNull?.let {
    systemProperty("gallery.$name", it)
    testLogging.showStandardStreams = true
  }
  if (providers.gradleProperty("benchmark").isPresent) {
    systemProperty("gallery.benchmark", "true")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
  }
}
