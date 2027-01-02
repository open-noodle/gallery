plugins { id("gallery.jvm") }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:db"))
  implementation(project(":core:http"))
  implementation(libs.serialization.json)
  testImplementation(project(":core:rest"))
  testImplementation(project(":testing:conformance"))
  testImplementation(project(":testing:fixtures"))
  testImplementation(testFixtures(project(":core:db")))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
}

tasks.withType<Test>().configureEach {
  // Scenarios recorded from the Flutter app, and the server's own list of types.
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  systemProperty("gallery.contracts", layout.settingsDirectory.dir("contracts").asFile.path)
  systemProperty("gallery.openapi", layout.settingsDirectory.file("../open-api/immich-openapi-specs.json").asFile.path)
  systemProperty("gallery.mobile", layout.settingsDirectory.dir("../mobile").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("fixtures/sync"))
  inputs.dir(layout.settingsDirectory.dir("fixtures/server_facts")).withPropertyName("serverFacts")
  inputs.dir(layout.settingsDirectory.dir("contracts"))
  inputs.file(layout.settingsDirectory.file("../open-api/immich-openapi-specs.json"))
}

tasks.test { filter { excludeTestsMatching("*SyncScaleTest") } }

// A heap that what is streamed would not fit into.
val scaleTest = tasks.register<Test>("scaleTest") {
  group = "verification"
  description = "Syncs of 100,000 and more photos, in little memory."
  testClassesDirs = sourceSets.test.get().output.classesDirs
  classpath = sourceSets.test.get().runtimeClasspath
  filter { includeTestsMatching("*SyncScaleTest") }
  maxHeapSize = "128m"
  testLogging.showStandardStreams = true
}
// Minutes on a shared runner: in `check` only with -Pscale, which the nightly workflow passes.
if (providers.gradleProperty("scale").isPresent) tasks.check { dependsOn(scaleTest) }
