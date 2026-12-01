plugins {
  id("gallery.jvm")
  id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
  implementation(project(":core:api"))
  api(libs.okhttp)
  implementation(libs.serialization.json)
  testImplementation(project(":bench:pure"))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.mockwebserver)
  testImplementation(libs.okhttp.tls)
}
