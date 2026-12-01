plugins {
  id("gallery.android-library")
  id("gallery.compose")
}

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:image"))
  implementation(project(":ui:design"))
  implementation(project(":ui:motion"))
}
