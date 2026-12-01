plugins { id("gallery.jvm") }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:db"))
  implementation(project(":core:http"))
  implementation(libs.serialization.json)
  testImplementation(project(":testing:conformance"))
  testImplementation(testFixtures(project(":core:db")))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
}

// Scenarios recorded from the Flutter app, and the server's own list of types.
tasks.test {
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  systemProperty("gallery.openapi", layout.settingsDirectory.file("../open-api/immich-openapi-specs.json").asFile.path)
  systemProperty("gallery.mobile", layout.settingsDirectory.dir("../mobile").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("fixtures/sync"))
  inputs.file(layout.settingsDirectory.file("../open-api/immich-openapi-specs.json"))
}
