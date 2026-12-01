plugins {
  id("com.android.application")
  id("org.jetbrains.kotlin.android")
  id("org.jetbrains.kotlin.plugin.compose")
}

android {
  namespace = "de.opennoodle.gallery.proto"
  compileSdk = 36
  defaultConfig {
    applicationId = "de.opennoodle.gallery.proto"
    minSdk = 31
    targetSdk = 36
    versionCode = 1
    versionName = "0.1"
  }
  buildTypes {
    release {
      isMinifyEnabled = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
      signingConfig = signingConfigs.getByName("debug")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures { compose = true }
  lint { checkReleaseBuilds = false }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
  implementation(platform("androidx.compose:compose-bom:2026.03.01"))
  implementation("androidx.compose.ui:ui")
  implementation("androidx.compose.foundation:foundation")
  implementation("androidx.compose.material3:material3")
  implementation("androidx.compose.material:material-icons-core:1.7.8")
  implementation("androidx.activity:activity-compose:1.12.0")
  implementation("androidx.dynamicanimation:dynamicanimation:1.1.0")
  implementation("androidx.media3:media3-exoplayer:1.8.0")
  implementation("com.squareup.okhttp3:okhttp:5.3.2")
}
