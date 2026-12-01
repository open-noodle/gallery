plugins {
  id("org.jetbrains.kotlin.jvm")
  id("gallery.checks")
}

kotlin {
  jvmToolchain(21)
  compilerOptions { allWarningsAsErrors = true }
}

val libs = the<VersionCatalogsExtension>().named("libs")

dependencies { testImplementation(libs.findLibrary("junit").get()) }
