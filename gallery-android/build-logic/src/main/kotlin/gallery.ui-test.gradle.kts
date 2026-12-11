import com.android.build.api.dsl.LibraryExtension
import com.android.build.api.variant.LibraryAndroidComponentsExtension

// Compose on the JVM: semantics, motion with a paused clock, and pictures (Roborazzi), as tests of this module. Pictures are
// compared in `check`; `./gradlew … -Pgallery.recordPictures` draws them anew.
plugins { id("com.android.library") }

extensions.configure<LibraryExtension> { testOptions { unitTests.isIncludeAndroidResources = true } }

// The test activity is in the debug manifest.
extensions.configure<LibraryAndroidComponentsExtension> {
  beforeVariants(selector().withBuildType("release")) { (it as com.android.build.api.variant.HasUnitTestBuilder).enableUnitTest = false }
}

val libs = the<VersionCatalogsExtension>().named("libs")
val record = providers.gradleProperty("gallery.recordPictures").isPresent

tasks.withType<Test>().configureEach {
  systemProperty("robolectric.graphicsMode", "NATIVE")
  systemProperty("roborazzi.test.record", record)
  systemProperty("roborazzi.test.verify", !record)
  inputs.files(fileTree("src/test/pictures")).withPathSensitivity(PathSensitivity.RELATIVE)
  maxHeapSize = "2g"
}

dependencies {
  "debugImplementation"(platform(libs.findLibrary("compose-bom").get()))
  "debugImplementation"(libs.findLibrary("compose-ui-test-manifest").get())
  "testImplementation"(platform(libs.findLibrary("compose-bom").get()))
  "testImplementation"(libs.findLibrary("compose-ui-test-junit4").get())
  "testImplementation"(libs.findLibrary("androidx-junit").get())
  "testImplementation"(libs.findLibrary("robolectric").get())
  "testImplementation"(libs.findLibrary("roborazzi").get())
  "testImplementation"(libs.findLibrary("roborazzi-compose").get())
}
