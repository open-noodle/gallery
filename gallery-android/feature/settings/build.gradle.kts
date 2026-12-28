import de.opennoodle.gallery.buildlogic.CopyAssets

plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

// What's new shows the Flutter app's pictures. `WhatsNewTest` compares the two batches.
val featureMessage = tasks.register<CopyAssets>("featureMessage") {
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/person_picture.webp"))
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/person_search.webp"))
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/year_recaps.webp"))
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/create_collages.webp"))
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/made_for_you.webp"))
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/films_with_music.webp"))
  folder = "feature_message"
  output = layout.buildDirectory.dir("feature-message")
}

androidComponents.onVariants { variant -> variant.sources.assets?.addGeneratedSourceDirectory(featureMessage) { it.output } }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:backup"))
  implementation(project(":core:model"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(libs.activity.compose)
  implementation(libs.lifecycle.runtime.compose)
}
