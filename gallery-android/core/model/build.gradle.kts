plugins {
  id("gallery.jvm")
  id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies { implementation(libs.serialization.json) }
