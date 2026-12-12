plugins {
  id("gallery.android-library")
  id("org.jetbrains.kotlin.plugin.serialization")
  id("gallery.compose")
  id("gallery.ui-test")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:timeline"))
  implementation(libs.activity.compose)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.serialization.json)
  testImplementation(project(":testing:fixtures"))
  testImplementation(libs.coroutines.test)
}

// The recorded search contracts (mobile/test/fixtures/search_contract).
tasks.withType<Test>().configureEach {
  val contracts = layout.settingsDirectory.dir("../mobile/test/fixtures").asFile
  systemProperty("gallery.contracts.dir", contracts.path)
  inputs.dir(contracts).withPropertyName("contracts")
}
