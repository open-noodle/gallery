plugins {
  id("com.android.test")
  id("androidx.baselineprofile")
  id("gallery.checks")
}

android {
  namespace = "de.opennoodle.gallery.bench"
  compileSdk = 36
  defaultConfig {
    minSdk = 30
    targetSdk = 36
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }
  targetProjectPath = ":app"
  // The tests run in their own process: the app can be killed under them, and they see the build that ships.
  experimentalProperties["android.experimental.self-instrumenting"] = true
  // The oldest supported version, the middle, the newest. `pixel30BenchmarkReleaseAndroidTest` and so on.
  testOptions.managedDevices {
    localDevices {
      for ((api, image) in listOf(30 to "aosp-atd", 34 to "aosp-atd", 36 to "google_apis")) {
        create("pixel$api") {
          device = "Pixel 6"
          apiLevel = api
          systemImageSource = image
        }
      }
    }
    groups {
      create("all") { targetDevices.addAll(localDevices) }
    }
  }
}

kotlin { jvmToolchain(21) }

baselineProfile { useConnectedDevices = true }

dependencies {
  implementation(libs.androidx.junit)
  implementation(libs.benchmark.macro)
  implementation(libs.test.runner)
  implementation(libs.uiautomator)
}
