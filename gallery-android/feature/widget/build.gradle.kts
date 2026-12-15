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
  testImplementation(project(":testing:fixtures"))
  testImplementation(libs.coroutines.test)
  testImplementation(libs.glance.appwidget.testing)
  testImplementation(libs.work.testing)
}

// The widgets' shared fixtures (fixtures/widgets), replayed by WidgetFixtureTest as iOS replays them.
tasks.withType<Test>().configureEach {
  val fixtures = layout.settingsDirectory.dir("fixtures")
  systemProperty("gallery.fixtures.dir", fixtures.asFile.path)
  inputs.dir(fixtures.dir("widgets")).withPropertyName("widgetFixtures")
}
