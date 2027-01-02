package de.opennoodle.gallery.testing

import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/country_names`, named by the case id. */
@RunWith(Parameterized::class)
class CountryNamesFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = Suites.runner("country_names").check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Suites.cases("country_names")
  }
}
