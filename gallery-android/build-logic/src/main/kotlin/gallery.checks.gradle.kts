import de.opennoodle.gallery.buildlogic.ModuleGraph
import de.opennoodle.gallery.buildlogic.ModuleGraphCheck
import de.opennoodle.gallery.buildlogic.MotionCheck

val kotlinSources = fileTree("src") { include("**/*.kt", "**/*.java") }

val moduleGraph = tasks.register<ModuleGraphCheck>("moduleGraphCheck") {
  group = "verification"
  description = "Fails on a module edge, or an Android reference in a plain module, that the module graph does not allow."
  module = path.substringBeforeLast(":")
  edges = provider {
    configurations.flatMap { c ->
      c.dependencies.filterIsInstance<ProjectDependency>().map { ModuleGraph.Edge(it.path, c.name) }
    }.distinct()
  }
  external = provider {
    configurations.flatMap { c ->
      c.dependencies.filterIsInstance<ExternalModuleDependency>().map { "${it.group}:${it.name}" }
    }.distinct()
  }
  androidPlugins = provider {
    listOf("com.android.base").filter { pluginManager.hasPlugin(it) }
  }
  sources.from(kotlinSources)
  marker = layout.buildDirectory.file("checks/module-graph.txt")
}

val motion = tasks.register<MotionCheck>("motionCheck") {
  group = "verification"
  description = "Fails on raw springs, tweens and haptics outside ui:motion."
  if (project.path != ":ui:motion") sources.from(kotlinSources)
  marker = layout.buildDirectory.file("checks/motion.txt")
}

tasks.withType<Test>().configureEach {
  // A test's server listens on 127.0.0.1. Something else on this machine, such as an emulator, may have the same port of ::1, which
  // is the other address of "localhost" and tried first: it takes the connection and never answers.
  systemProperty("java.net.preferIPv4Stack", "true")
  // Of a whole runTest, in real time, when the machine has more to do than it can.
  systemProperty("kotlinx.coroutines.test.default_timeout", "10m")
  // Wall-clock bounds (PureBenchmark) are checked only in the slower tier: -Pscale, nightly.
  if (providers.gradleProperty("scale").isPresent) systemProperty("gallery.scale", "true")
  // On a CI runner, each test's start and end are in the log, so a test that hangs is named; and a task that runs far longer than
  // it does on a laptop stops with what it has instead of taking the whole job with it.
  if (providers.environmentVariable("CI").isPresent) {
    testLogging {
      events("started", "failed", "skipped")
      exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // The nightly's random tests take longer than that: on a runner 500 worlds of the backup (-Pruns) about half an hour, and 20,000
    // sequences of the device index (-Psequences) 15 to more than 25 minutes.
    val isNightly = listOf("runs", "sequences").any { providers.gradleProperty(it).isPresent }
    timeout = java.time.Duration.ofMinutes(if (isNightly) 60 else 25)
  }
}

tasks.matching { it.name == "check" }.configureEach { dependsOn(moduleGraph, motion) }
