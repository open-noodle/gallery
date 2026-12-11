plugins { id("org.jetbrains.kotlin.plugin.compose") }

val libs = the<VersionCatalogsExtension>().named("libs")

dependencies {
  "implementation"(platform(libs.findLibrary("compose-bom").get()))
  "implementation"(libs.findLibrary("compose-ui").get())
  "implementation"(libs.findLibrary("compose-foundation").get())
}
