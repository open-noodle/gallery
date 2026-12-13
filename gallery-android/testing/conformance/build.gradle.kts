// Test support, never shipped: a server to sync with, and what any core has to make of it. A core's own
// tests extend the suites; they know nothing of that core but the ports.
plugins { id("gallery.jvm") }

dependencies {
  api(project(":core:model"))
  implementation(project(":core:api"))
  api(libs.serialization.json)
  api(libs.mockwebserver)
  api(libs.okhttp)
  api(libs.junit)
}
