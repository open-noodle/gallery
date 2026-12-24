import de.opennoodle.gallery.buildlogic.CopyAssets

plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

// The coasts of a recap's map: Natural Earth, 1:110m, which is in the public domain. The web's own file.
val coasts = tasks.register<CopyAssets>("recapCoasts") {
  files.from(layout.settingsDirectory.file("../web/src/lib/gallery/recap/land.json"))
  folder = "recap"
  output = layout.buildDirectory.dir("recap-coasts")
}

androidComponents.onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(coasts) { it.output } }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:rest"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.media3.exoplayer)
  testImplementation(libs.coroutines.test)
}
