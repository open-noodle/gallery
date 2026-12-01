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
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
}
