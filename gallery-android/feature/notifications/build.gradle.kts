plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:backup"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.lifecycle.runtime.compose)
  testImplementation(libs.coroutines.test)
}
