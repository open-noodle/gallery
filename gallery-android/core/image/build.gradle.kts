plugins { id("gallery.android-library") }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:http"))
  implementation(libs.coroutines.android)
  testImplementation(project(":bench:pure"))
  testImplementation(libs.coroutines.test)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.test.runner)
}
