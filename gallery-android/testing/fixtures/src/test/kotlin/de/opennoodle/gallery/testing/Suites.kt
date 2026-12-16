package de.opennoodle.gallery.testing

import java.io.File

/** Every suite the Kotlin side runs, and the ones whose runner a later slice adds. */
object Suites {
  val runners: List<SuiteRunner> = listOf(CollectionSortRunner, ScrollDrainRunner)

  /** Suite to the slice that adds its runner. An entry goes when its runner lands: Coverage fails on a stale one. */
  val pending = mapOf(
    "widgets_cleanup" to "B2 Android cleanup (feature:widget, WidgetFixtureTest)",
  )

  /** Suites that a module runs in its own tests, because they need more than pure functions. */
  val elsewhere = mapOf(
    "backup-queries" to "core:db, FlutterPlanTest",
    "sync" to "core:sync, SyncFixtureTest",
    "actions" to "core:api, ActionFixtureTest",
    "album_sort" to "core:api, AlbumSortFixtureTest",
    "viewer-eligibility" to "core:api, ViewerFixtureTest",
    "sync-canonical-schema" to "core:db, CanonicalExportTest",
    "search_layout" to "core:rest, SearchLayoutFixtureTest",
    "search_fuzzy" to "core:rest, SearchFuzzyFixtureTest",
    "search_typing" to "core:rest, SearchTypingFixtureTest",
    "search_scope" to "core:rest, SearchScopeFixtureTest",
    "widgets_identities" to "feature:widget, WidgetFixtureTest",
    "widgets_rules" to "feature:widget, WidgetFixtureTest",
    "widgets_shelf" to "feature:widget, WidgetFixtureTest",
    "widgets_plans" to "feature:widget, WidgetFixtureTest",
    "widgets_frame" to "feature:widget, WidgetFixtureTest",
    "widgets_memories" to "feature:widget, WidgetFixtureTest",
    "widgets_pulse" to "feature:widget, WidgetFixtureTest",
    "widgets_backup" to "feature:widget, WidgetFixtureTest",
    "widgets_mosaic" to "feature:widget, WidgetFixtureTest",
    "widgets_person" to "feature:widget, WidgetFixtureTest",
    "widgets_birthdays" to "feature:widget, WidgetFixtureTest",
    "widgets_quick" to "feature:widget, WidgetFixtureTest",
  )

  val fixturesDir: File = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })

  val files: List<FixtureFile> by lazy { Fixtures.load(fixturesDir) }

  /** Every case of [suite], from every file that holds it. Fails when there is none, so a typo cannot run zero tests. */
  fun cases(suite: String): List<FixtureCase> =
    files.filter { it.suite == suite }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) { "no case of suite $suite under $fixturesDir" } }

  fun runner(suite: String): SuiteRunner = runners.single { it.suite == suite }
}
