plugins {
  id("gallery.android-library")
  id("org.jetbrains.kotlin.plugin.serialization")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:timeline"))
  implementation(libs.androidx.core)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.serialization.json)
  testImplementation(project(":testing:fixtures"))
  testImplementation(libs.coroutines.test)
}

// The shared fixtures the Collections page's layout replays (fixtures/collections_layout).
tasks.withType<Test>().configureEach {
  val fixtures = layout.settingsDirectory.dir("fixtures")
  systemProperty("gallery.fixtures.dir", fixtures.asFile.path)
  inputs.dir(fixtures.dir("collections_layout")).withPropertyName("collectionsFixtures")
}
