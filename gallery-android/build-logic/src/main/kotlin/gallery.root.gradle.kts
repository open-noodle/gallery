plugins { base }

// tools/bench.py and tools/compare.py decide whether a slice passes; they need Python 3.11 and nothing else.
val benchTools = tasks.register<Exec>("benchToolsTest") {
  group = "verification"
  description = "Tests of tools/bench.py and tools/compare.py."
  inputs.files(fileTree("tools") { include("**/*.py") }).withPathSensitivity(PathSensitivity.RELATIVE)
  val marker = layout.buildDirectory.file("checks/bench-tools.txt")
  outputs.file(marker)
  commandLine("python3", "-B", "-m", "unittest", "discover", "-s", "tools/tests")
  doLast { marker.get().asFile.writeText("ok\n") }
}

tasks.named("check") { dependsOn(gradle.includedBuild("build-logic").task(":test"), benchTools) }
