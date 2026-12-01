// The core database on a real device: `:core:db` holds no Android code, so it cannot hold an instrumented test.
plugins { id("gallery.android-library") }

android {
  // Not debuggable: a debuggable process checks every JNI call and compiles little, which is most of what is measured.
  testBuildType = "release"
  buildTypes { release { signingConfig = signingConfigs.getByName("debug") } }
}

dependencies {
  androidTestImplementation(project(":core:api"))
  androidTestImplementation(project(":core:db"))
  androidTestImplementation(testFixtures(project(":core:db")))
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.coroutines.core)
  androidTestImplementation(libs.sqlite.bundled)
  androidTestImplementation(libs.test.runner)
}
