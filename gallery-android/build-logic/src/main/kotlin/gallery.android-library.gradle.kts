plugins {
  id("com.android.library")
  id("gallery.checks")
}

android {
  namespace = "de.opennoodle.gallery" + path.replace(':', '.').replace('-', '.')
  compileSdk = 36
  defaultConfig {
    minSdk = 30
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }
  lint { targetSdk = 36 }
  testOptions { targetSdk = 36 }
}

kotlin {
  jvmToolchain(21)
  compilerOptions { allWarningsAsErrors = true }
}

val libs = the<VersionCatalogsExtension>().named("libs")

dependencies { testImplementation(libs.findLibrary("junit").get()) }
