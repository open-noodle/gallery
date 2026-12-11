// The benchmark harness: measuring, gestures, scenes, the runner. Debug and benchmark builds only, never a release
// (ModuleGraph, and `releaseContentsCheckRelease` in :app).
plugins {
  id("gallery.android-library")
}

dependencies {
  implementation(libs.activity)
  implementation(libs.coroutines.android)
  implementation(libs.metrics.performance)
  implementation(libs.serialization.json)
  testImplementation(libs.coroutines.test)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.test.runner)
}
