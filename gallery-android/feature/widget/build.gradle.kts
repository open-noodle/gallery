plugins {
  id("gallery.android-library")
  id("org.jetbrains.kotlin.plugin.serialization")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:model"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core)
  implementation(libs.coroutines.android)
  implementation(libs.glance.appwidget)
  implementation(libs.glance.material3)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.serialization.json)
  implementation(libs.work.runtime)
  testImplementation(project(":bench:pure"))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.glance.appwidget.testing)
  testImplementation(libs.work.testing)
}
