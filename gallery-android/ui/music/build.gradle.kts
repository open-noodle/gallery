import de.opennoodle.gallery.buildlogic.CopyAssets

plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

// The loops and their list. The web's own files.
val music = tasks.register<CopyAssets>("recapMusic") {
  files.from(layout.settingsDirectory.dir("../web/src/lib/gallery/recap/music").asFileTree)
  folder = "recap-music"
  output = layout.buildDirectory.dir("recap-music")
}

androidComponents.onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(music) { it.output } }

dependencies {
  implementation(project(":core:model"))
  implementation(project(":ui:design"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core)
  implementation(libs.androidx.core.ktx)
  implementation(libs.compose.material3)
  implementation(libs.coroutines.android)
  implementation(libs.media3.exoplayer)
  testImplementation(libs.coroutines.test)
}
