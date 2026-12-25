package de.opennoodle.gallery.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppSettingsTest {
  @Test
  fun `a signature is only for whoever drew it`() {
    val kept = AppSettings(signature = "drawn", signatureOf = "anna")
    assertEquals("drawn", kept.signatureFor("anna"))
    assertNull(kept.signatureFor("ben"))
    assertNull(AppSettings().signatureFor("anna"))
  }
}
