import de.opennoodle.gallery.buildlogic.BrandTranslations
import de.opennoodle.gallery.buildlogic.CompileTranslations

plugins {
  id("gallery.android-library")
  id("gallery.compose")
  id("gallery.ui-test")
}

val repo = layout.settingsDirectory.dir("..")

val brandTranslations = tasks.register<BrandTranslations>("brandTranslations") {
  script = layout.settingsDirectory.file("tools/brand-i18n.sh")
  sources.from(repo.dir("i18n").asFileTree.matching { exclude("gallery/merged/**", "**/node_modules/**") })
  sources.from(repo.dir("branding/i18n"), repo.file("branding/config.json"), repo.file("branding/scripts/apply-branding.sh"))
  output = layout.buildDirectory.dir("i18n/branded")
}

val compileTranslations = tasks.register<CompileTranslations>("compileTranslations") {
  branded = brandTranslations.flatMap { it.output }
  localesDart = repo.file("mobile/lib/constants/locales.dart")
  packageName = "de.opennoodle.gallery.ui.design.strings"
  // Names and descriptions of the widgets, in the launcher; what the system lists the app as for files of other apps.
  systemStrings = listOf("intent_upload_to_app", "intent_view_in_app", "memory_type_on_this_day_description", "widget_on_this_day", "widget_backup_description", "widget_backup_tile", "widget_backup_title", "widget_photo_frame_description", "widget_photo_frame_title", "widget_pulse_description", "widget_pulse_title", "widget_mosaic_description", "widget_mosaic_title", "person", "widget_person_description", "widget_birthdays_title", "widget_birthdays_description", "widget_quick_title", "widget_quick_description", "cleanup", "widget_cleanup_description")
  assets = layout.buildDirectory.dir("i18n/assets")
  resources = layout.buildDirectory.dir("i18n/res")
  kotlin = layout.buildDirectory.dir("i18n/kotlin")
}

androidComponents.onVariants { variant ->
  variant.sources.assets?.addGeneratedSourceDirectory(compileTranslations) { it.assets }
  variant.sources.res?.addGeneratedSourceDirectory(compileTranslations) { it.resources }
  variant.sources.kotlin?.addGeneratedSourceDirectory(compileTranslations) { it.kotlin }
}

tasks.withType<Test>().configureEach {
  val branded = brandTranslations.flatMap { it.output }
  inputs.files(compileTranslations, branded)
  val strings = layout.buildDirectory.dir("i18n/assets/strings").get().asFile.path
  val brandedPath = layout.buildDirectory.dir("i18n/branded").get().asFile.path
  val overlay = repo.dir("i18n/gallery").asFile.path
  systemProperty("gallery.strings", strings)
  systemProperty("gallery.branded", brandedPath)
  systemProperty("gallery.overlay", overlay)
  // DesignGuardTest reads every screen's source.
  val root = layout.settingsDirectory.asFile
  inputs.files(fileTree(root) { include("feature/*/src/main/**/*.kt", "ui/*/src/main/**/*.kt") }).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("screens")
  systemProperty("gallery.android", root.path)
}

dependencies {
  implementation(project(":core:model"))
  implementation(project(":ui:motion"))
  api(libs.compose.material3)
  implementation(libs.androidx.core)
  testImplementation(libs.coroutines.test)
  testImplementation(libs.icu4j)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.test.runner)
}
