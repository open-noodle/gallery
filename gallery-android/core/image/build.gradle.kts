plugins { id("gallery.android-library") }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:http"))
  implementation(libs.androidx.exifinterface)
  implementation(libs.jxl.coder) {
    // Only androidx.annotation is needed for JxlCoder; the rest is AppCompat/material baggage.
    exclude(group = "androidx.core", module = "core-ktx")
    exclude(group = "androidx.appcompat", module = "appcompat")
    exclude(group = "com.google.android.material", module = "material")
  }
  implementation(libs.coroutines.android)
  testImplementation(project(":bench:pure"))
  testImplementation(libs.coroutines.test)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.test.runner)
}

// A phone removes fewer objects from compiled code than a JVM does: what allocates is to be seen by the tests that count it.
tasks.withType<Test>().configureEach { jvmArgs("-XX:-DoEscapeAnalysis") }
