// What is on this phone: which files to index, when to hash them. Reading the phone is core:media's, storing core:db's.
plugins { id("gallery.jvm") }

dependencies {
  implementation(project(":core:api"))
  testImplementation(project(":core:db"))
  testImplementation(libs.sqlite.bundled)
  testImplementation(libs.coroutines.test)
}

tasks.test {
  if (providers.gradleProperty("benchmark").isPresent) {
    systemProperty("gallery.benchmark", "true")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
  }
}
