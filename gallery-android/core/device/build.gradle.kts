// What is on this phone: which files to index, when to hash them. Reading the phone is core:media's, storing core:db's.
plugins {
  id("gallery.jvm")
  `java-test-fixtures`
}

dependencies {
  implementation(project(":core:api"))
  testFixturesImplementation(project(":core:api"))
  testImplementation(project(":core:db"))
  testImplementation(testFixtures(project(":core:db")))
  testImplementation(libs.coroutines.test)
}

tasks.test {
  // DeviceDeletionRuleTest reads every file that ships.
  val root = layout.settingsDirectory.asFile
  inputs.files(fileTree(root) { include("*/src/main/**/*.kt", "*/*/src/main/**/*.kt") }).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sources")
  // More of RandomTest, or one of its sequences again: -Psequences=… -Pseed=…
  for (name in listOf("sequences", "seed")) providers.gradleProperty(name).orNull?.let { systemProperty("gallery.$name", it) }
  if (providers.gradleProperty("benchmark").isPresent) {
    systemProperty("gallery.benchmark", "true")
    outputs.upToDateWhen { false }
    testLogging.showStandardStreams = true
  }
}
