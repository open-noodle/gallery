package de.opennoodle.gallery.testing

import java.io.File

/** Every suite the Kotlin side runs, and the ones whose runner a later slice adds. */
object Suites {
  val runners: List<SuiteRunner> = listOf(CollectionSortRunner)

  /** Suite to the slice that adds its runner (spec 10). An entry goes when its runner lands: Coverage fails on a stale one. */
  val pending = mapOf(
    "actions" to "slice 16, appendix B as a fixture",
    "viewer-eligibility" to "slice 15, the viewer menu",
    "sync" to "slice 6, sync scenarios",
    "sync-canonical-schema" to "slice 6, the canonical export",
    "scroll_drain" to "to be removed",
  )

  val fixturesDir: File = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })

  val files: List<FixtureFile> by lazy { Fixtures.load(fixturesDir) }

  /** Every case of [suite], from every file that holds it. Fails when there is none, so a typo cannot run zero tests. */
  fun cases(suite: String): List<FixtureCase> =
    files.filter { it.suite == suite }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) { "no case of suite $suite under $fixturesDir" } }

  fun runner(suite: String): SuiteRunner = runners.single { it.suite == suite }
}
