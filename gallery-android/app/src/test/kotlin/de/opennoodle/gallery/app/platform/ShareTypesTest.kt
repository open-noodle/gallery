package de.opennoodle.gallery.app.platform

import org.junit.Assert.assertEquals
import org.junit.Test

class ShareTypesTest {
  @Test
  fun `the type of what is shared is the narrowest that holds for all of it`() {
    assertEquals("image/jpeg", commonType(listOf("image/jpeg", "image/jpeg")))
    assertEquals("image/*", commonType(listOf("image/jpeg", "image/heic")))
    assertEquals("*/*", commonType(listOf("image/jpeg", "video/mp4")))
    assertEquals("*/*", commonType(emptyList()))
  }
}
