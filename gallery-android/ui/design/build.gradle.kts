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
  systemStrings = listOf("intent_upload_to_app", "intent_view_in_app", "memories", "memory_type_on_this_day_description", "widget_random_description", "widget_random_title")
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
  // HungarianArticleFixtureTest replays the shared cases.
  val fixtures = layout.settingsDirectory.dir("fixtures")
  systemProperty("gallery.fixtures.dir", fixtures.asFile.path)
  inputs.dir(fixtures.dir("hungarian_article")).withPropertyName("articleFixtures")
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
  testImplementation(project(":testing:fixtures"))
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.test.runner)
}
