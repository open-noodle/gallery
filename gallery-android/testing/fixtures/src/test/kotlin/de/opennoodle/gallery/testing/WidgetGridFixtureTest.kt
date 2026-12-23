package de.opennoodle.gallery.testing

import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/widget_grid`, the cases of the iOS build's widget grid tests, named by their id. */
@RunWith(Parameterized::class)
class WidgetGridFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = WidgetGridRunner.checkClose(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = Suites.cases("widget_grid")
  }
}
