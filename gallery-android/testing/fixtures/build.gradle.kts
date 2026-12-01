// Test support, never shipped: loads the shared fixtures (fixtures/README.md) and the recorded HTTP contracts, and runs
// the Kotlin side of both. No module may depend on it except through `testImplementation` (ModuleGraph).
plugins { id("gallery.jvm") }

val fixturesDir = rootProject.layout.projectDirectory.dir("fixtures")
val contractsDir = rootProject.layout.projectDirectory.dir("../mobile/test/fixtures")

dependencies {
  api(libs.serialization.json)
  api(libs.mockwebserver)
  api(libs.okhttp)
  api(libs.junit)
  testImplementation(project(":core:model"))
  testImplementation(libs.coroutines.test)
}

tasks.test {
  inputs.dir(fixturesDir).withPropertyName("fixtures")
  inputs.dir(contractsDir).withPropertyName("contracts")
  systemProperty("gallery.fixtures.dir", fixturesDir.asFile.absolutePath)
  systemProperty("gallery.contracts.dir", contractsDir.asFile.absolutePath)
}
