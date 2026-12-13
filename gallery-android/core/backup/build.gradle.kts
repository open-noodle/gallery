// The uploader: above the core's ports, beside its database. Its journal is a database of its own, so that another core leaves it alone.
plugins { id("gallery.jvm") }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:http"))
  implementation(libs.serialization.json)
  // Only the interface: which SQLite runs is passed in.
  api(libs.sqlite)
  testImplementation(project(":core:db"))
  testImplementation(project(":core:device"))
  testImplementation(project(":core:sync"))
  testImplementation(project(":testing:conformance"))
  testImplementation(testFixtures(project(":core:db")))
  testImplementation(testFixtures(project(":core:device")))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
  testImplementation(libs.sqlite.bundled)
}

tasks.test {
  // More worlds, deaths and random runs, or one of them again: -Pruns=… -Pseed=…
  for (name in listOf("runs", "seed", "first", "fault")) providers.gradleProperty(name).orNull?.let { systemProperty("gallery.$name", it) }
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("fixtures"))
  maxHeapSize = "1g"
  if (providers.gradleProperty("benchmark").isPresent) {
    systemProperty("gallery.benchmark", "true")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
  }
}
