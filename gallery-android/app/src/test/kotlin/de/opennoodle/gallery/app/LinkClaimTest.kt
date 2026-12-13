package de.opennoodle.gallery.app

import de.opennoodle.gallery.app.platform.LinkClaim
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkClaimTest {
  private val own = "de.opennoodle.gallery.preview"

  @Test
  fun `the links are claimed only where no other app answers them, so that no chooser comes before every tap`() {
    assertTrue(LinkClaim.claims(own, emptyList()))
    assertTrue("its own claim is no other", LinkClaim.claims(own, listOf(own, own)))
    assertFalse("the Flutter app", LinkClaim.claims(own, listOf(own, "de.opennoodle.gallery")))
    assertFalse("Immich's", LinkClaim.claims(own, listOf("app.alextran.immich")))
  }
}
