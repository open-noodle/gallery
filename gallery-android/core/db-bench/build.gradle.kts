// The core database on a real device: `:core:db` holds no Android code, so it cannot hold an instrumented test.
plugins { id("gallery.android-library") }

dependencies {
  androidTestImplementation(project(":core:api"))
  androidTestImplementation(project(":core:db"))
  androidTestImplementation(testFixtures(project(":core:db")))
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.coroutines.core)
  androidTestImplementation(libs.sqlite.bundled)
  androidTestImplementation(libs.test.runner)
}
