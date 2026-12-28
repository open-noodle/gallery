plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core.ktx)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  testImplementation(libs.coroutines.test)
}
