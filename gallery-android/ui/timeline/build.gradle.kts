plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.androidx.core)
  implementation(libs.androidx.customview)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  testImplementation(libs.coroutines.test)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.test.runner)
  androidTestImplementation(libs.activity)
}
