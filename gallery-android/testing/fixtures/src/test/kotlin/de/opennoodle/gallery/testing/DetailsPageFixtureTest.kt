package de.opennoodle.gallery.testing

import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/details_page`, named by the case id. */
@RunWith(Parameterized::class)
class DetailsPageFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = Suites.runner("details_page").check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Suites.cases("details_page")
  }
}
