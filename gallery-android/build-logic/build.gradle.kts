plugins { `kotlin-dsl` }

kotlin { jvmToolchain(21) }

dependencies {
  implementation(libs.agp)
  implementation(libs.kotlin.gradle)
  implementation(libs.kotlin.compose.gradle)
  implementation(libs.kotlin.serialization.gradle)
  implementation(libs.baselineprofile.gradle)
  implementation(libs.animal.sniffer)
  testImplementation(libs.junit)
}
