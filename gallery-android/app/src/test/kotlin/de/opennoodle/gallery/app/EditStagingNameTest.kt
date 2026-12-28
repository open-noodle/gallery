package de.opennoodle.gallery.app

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test

class EditStagingNameTest {
  @Test
  fun `staging name keeps the original stem and appends a compact UTC timestamp`() {
    assertEquals(
      "holiday-20261228051155.jpg",
      editStagingName("holiday.jpg", "jpg", Instant.parse("2026-12-28T05:11:55Z")),
    )
  }

  @Test
  fun `staging name handles a name without an extension`() {
    assertEquals(
      "holiday-20261228051155.jpg",
      editStagingName("holiday", "jpg", Instant.parse("2026-12-28T05:11:55Z")),
    )
  }
}
