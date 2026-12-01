plugins {
  id("gallery.jvm")
  id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
  api(project(":core:model"))
  api(libs.coroutines.core)
  implementation(libs.serialization.json)
  testImplementation(project(":bench:pure"))
}
