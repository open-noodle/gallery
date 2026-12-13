plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:backup"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core)
  implementation(libs.lifecycle.runtime.compose)
  testImplementation(libs.coroutines.test)
}

// The app's pinned release for device tests (-Pgallery.control) carries its debug pages, and so this module's gallery of them.
android {
  if (providers.gradleProperty("gallery.control").isPresent) {
    sourceSets.getByName("release") { kotlin.directories += "src/debug/kotlin" }
  }
}
