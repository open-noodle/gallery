import de.opennoodle.gallery.buildlogic.AndroidApiCheck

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

// These modules compile against a JDK that has more than Android 11 does, and Android lint does not read them.
val androidSignatures = configurations.create("androidSignatures") { isCanBeConsumed = false }
dependencies { androidSignatures(variantOf(libs.findLibrary("android-signatures").get()) { artifactType("signature") }) }

val androidApi = tasks.register<AndroidApiCheck>("androidApiCheck") {
  group = "verification"
  description = "Fails on a Java API that Android 11 does not have."
  classes.from(sourceSets.main.map { it.output.classesDirs })
  classpath.from(configurations.runtimeClasspath)
  signatures.from(androidSignatures)
  marker = layout.buildDirectory.file("checks/android-api.txt")
}
tasks.check { dependsOn(androidApi) }
