plugins {
  id("gallery.android-library")
  id("org.jetbrains.kotlin.plugin.serialization")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:editing"))
  implementation(project(":ui:motion"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.exifinterface)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  testImplementation(libs.coroutines.test)
}
