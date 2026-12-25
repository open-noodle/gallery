// What the harness measures: the app as it is signed in, its shell, tabs and what opens over them, over a made-up index of 200,000
// photos whose pictures come the app's own way. Installs as its own app and is never shipped.
plugins {
  id("com.android.application")
  id("gallery.checks")
  id("gallery.compose")
}

android {
  namespace = "de.opennoodle.gallery.bench.host"
  compileSdk = 36
  defaultConfig {
    applicationId = "de.opennoodle.gallery.bench.host"
    minSdk = 30
    targetSdk = 36
    versionCode = 1
    versionName = "1"
  }
  buildTypes {
    // Not minified: stall stacks keep their names, and the AOT compile bench.py does is what matters here.
    release {
      isMinifyEnabled = false
      signingConfig = signingConfigs.getByName("debug")
    }
  }
  testOptions { unitTests.isIncludeAndroidResources = true }
  lint {
    warningsAsErrors = true
    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi", "UseKtx")
  }
}

kotlin {
  jvmToolchain(21)
  compilerOptions { allWarningsAsErrors = true }
}

tasks.withType<Test>().configureEach { systemProperty("robolectric.graphicsMode", "NATIVE") }

dependencies {
  implementation(project(":bench:probe"))
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:model"))
  implementation(project(":core:rest"))
  implementation(project(":feature:actions"))
  implementation(project(":feature:cleanup"))
  implementation(project(":feature:collections"))
  implementation(project(":feature:editor"))
  implementation(project(":feature:folders"))
  implementation(project(":feature:library"))
  implementation(project(":feature:locked"))
  implementation(project(":feature:memories"))
  implementation(project(":feature:people"))
  implementation(project(":feature:photos"))
  implementation(project(":feature:search"))
  implementation(project(":feature:sharing"))
  implementation(project(":feature:shell"))
  implementation(project(":feature:viewer"))
  implementation(project(":ui:design"))
  implementation(project(":ui:editing"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:timeline"))
  implementation(libs.activity.compose)
  implementation(libs.lifecycle.runtime.compose)
  implementation(libs.androidx.core)
  implementation(libs.coroutines.android)
  testImplementation(libs.junit)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.robolectric)
}

// `-Pgallery.composeTracing`: composition in system traces, function by function, for looking at a scene with Perfetto. Such a
// build is for looking only, never for results.
if (providers.gradleProperty("gallery.composeTracing").isPresent) {
  dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.runtime.tracing)
  }
}
