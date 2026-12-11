plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
  id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity)
  implementation(libs.androidx.browser)
  implementation(libs.androidx.core)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.lifecycle.viewmodel.savedstate)
  implementation(libs.serialization.json)
  testImplementation(libs.coroutines.test)
}
