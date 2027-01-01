package de.opennoodle.gallery.testing

import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/person_names`, named by the case id. */
@RunWith(Parameterized::class)
class PersonNamesFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = Suites.runner("person_names").check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Suites.cases("person_names")
  }
}
