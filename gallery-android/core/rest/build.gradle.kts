import de.opennoodle.gallery.buildlogic.GenerateApiClient

plugins {
  id("gallery.jvm")
  id("org.jetbrains.kotlin.plugin.serialization")
}

val generateApiClient = tasks.register<GenerateApiClient>("generateApiClient") {
  spec = layout.settingsDirectory.file("../open-api/immich-openapi-specs.json")
  packageName = "de.opennoodle.gallery.core.rest"
  output = layout.buildDirectory.dir("generated/api")
}

kotlin.sourceSets.main { kotlin.srcDir(generateApiClient) }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:http"))
  api(libs.serialization.json)
  testImplementation(project(":testing:fixtures"))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
}

// What real servers answered (tools/record_*.py).
tasks.test {
  systemProperty("gallery.contracts", layout.settingsDirectory.dir("contracts").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("contracts"))
  // The search contracts the Flutter app was recorded against.
  val shared = layout.settingsDirectory.dir("../mobile/test/fixtures").asFile
  systemProperty("gallery.contracts.dir", shared.path)
  inputs.dir(shared).withPropertyName("sharedContracts")
}
