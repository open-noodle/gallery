// The sample the harness measures until slice 13 moves it to the real grid: 200,000 generated cells, drawn the way the
// prototype draws them, and the shell over empty pages. Installs as its own app and is never shipped.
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
  lint {
    warningsAsErrors = true
    disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi", "UseKtx")
  }
}

kotlin {
  jvmToolchain(21)
  compilerOptions { allWarningsAsErrors = true }
}

dependencies {
  implementation(project(":bench:probe"))
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":core:model"))
  implementation(project(":feature:memories"))
  implementation(project(":feature:shell"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
  implementation(project(":ui:timeline"))
  implementation(libs.activity.compose)
  implementation(libs.androidx.core)
  testImplementation(libs.junit)
}
