plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:timeline"))
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  testImplementation(libs.coroutines.test)
}
