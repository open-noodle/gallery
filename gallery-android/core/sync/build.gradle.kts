plugins { id("gallery.jvm") }

dependencies {
  implementation(project(":core:api"))
  implementation(project(":core:db"))
  implementation(project(":core:http"))
}
