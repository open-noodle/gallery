plugins { id("gallery.android-library") }

dependencies {
  implementation(project(":core:api"))
  androidTestImplementation(project(":core:db"))
  androidTestImplementation(project(":core:device"))
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.coroutines.core)
  androidTestImplementation(libs.sqlite.bundled)
  androidTestImplementation(libs.test.runner)
  androidTestImplementation(libs.uiautomator)
}
