plugins { id("gallery.jvm") }

dependencies {
  api(project(":core:model"))
  api(libs.coroutines.core)
}
