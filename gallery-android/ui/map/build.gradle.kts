plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  // Seen by this module alone: what draws the map can be another one.
  implementation(libs.maplibre)
  implementation(libs.okhttp)
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
  testImplementation(project(":bench:pure"))
  androidTestImplementation(libs.activity.compose)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.mockwebserver)
  androidTestImplementation(libs.test.runner)
}
