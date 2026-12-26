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
  // What the real server answered Library Cleanup, recorded for the Flutter app and replayed here.
  val recorded = layout.settingsDirectory.dir("../mobile/test/fixtures/cleanup_contract")
  systemProperty("gallery.contracts.dir", recorded.asFile.parentFile.path)
  inputs.dir(recorded)
  // And the search contracts.
  inputs.dir(recorded.dir("../search_contract")).withPropertyName("searchContracts")
  // The shared fixtures search's pure logic replays (fixtures/search_layout, search_fuzzy, search_typing, search_scope) and the editor's (editor, portrait, markup, stickers).
  val fixtures = layout.settingsDirectory.dir("fixtures")
  systemProperty("gallery.fixtures.dir", fixtures.asFile.path)
  inputs.dir(fixtures.dir("search_layout")).withPropertyName("searchFixtures")
  inputs.dir(fixtures.dir("search_fuzzy")).withPropertyName("searchFuzzyFixtures")
  inputs.dir(fixtures.dir("search_typing")).withPropertyName("searchTypingFixtures")
  inputs.dir(fixtures.dir("search_scope")).withPropertyName("searchScopeFixtures")
  inputs.dir(fixtures.dir("editor")).withPropertyName("editorFixtures")
  inputs.dir(fixtures.dir("portrait")).withPropertyName("portraitFixtures")
  inputs.dir(fixtures.dir("markup")).withPropertyName("markupFixtures")
  inputs.dir(fixtures.dir("stickers")).withPropertyName("stickerFixtures")
}
