plugins {
  id("gallery.android-library")
  id("org.jetbrains.kotlin.plugin.serialization")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:music"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.media3.exoplayer)
  implementation(libs.serialization.json)
  testImplementation(libs.coroutines.test)
}
