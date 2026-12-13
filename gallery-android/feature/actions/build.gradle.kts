plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity.compose)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.compose.material3)
  testImplementation(libs.coroutines.test)
  testImplementation(libs.serialization.json)
}

// Appendix B, exported from the Flutter app: the bar offers what it says.
tasks.withType<Test>().configureEach {
  systemProperty("gallery.fixtures", layout.settingsDirectory.dir("fixtures").asFile.path)
  inputs.dir(layout.settingsDirectory.dir("fixtures/actions"))
}
