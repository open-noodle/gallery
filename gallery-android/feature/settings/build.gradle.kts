import de.opennoodle.gallery.buildlogic.CopyAssets

plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

// What's new shows the Flutter app's pictures. `WhatsNewTest` compares the two batches.
val featureMessage = tasks.register<CopyAssets>("featureMessage") {
  files.from(
    listOf("person_picture.webp", "person_search.webp", "place_search.webp", "backup_pictures.webp", "large_duplicates.webp", "android_fixes.webp").map { layout.settingsDirectory.file("../mobile/assets/feature_message/$it") },
  )
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/create_collages.webp"))
  files.from(layout.settingsDirectory.file("../mobile/assets/feature_message/made_for_you.webp"))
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
