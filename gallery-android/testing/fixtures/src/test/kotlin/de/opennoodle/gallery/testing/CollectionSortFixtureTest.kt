package de.opennoodle.gallery.testing

import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/collection_sort`, named by the case id (the parity ledger key of the Dart test). */
@RunWith(Parameterized::class)
class CollectionSortFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = Suites.runner("collection_sort").check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Suites.cases("collection_sort")
  }
}
