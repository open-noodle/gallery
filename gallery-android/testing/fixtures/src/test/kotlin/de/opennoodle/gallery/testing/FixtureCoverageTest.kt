package de.opennoodle.gallery.testing

import org.junit.Assert.assertEquals
import org.junit.Test

class FixtureCoverageTest {
  /** The check the CI relies on: a re-recorded fixture with a case, function or tag no runner handles fails here. */
  @Test
  fun `every committed fixture is consumed by a runner or listed as pending`() {
    assertEquals(emptyList<String>(), Coverage.problems(Suites.files, Suites.runners, Suites.pending + Suites.elsewhere))
  }
}
