package de.opennoodle.gallery.core.model

import de.opennoodle.gallery.core.model.Tab.Albums
import de.opennoodle.gallery.core.model.Tab.Library
import de.opennoodle.gallery.core.model.Tab.Photos
import de.opennoodle.gallery.core.model.Tab.Spaces
import org.junit.Assert.assertEquals
import org.junit.Test

/** `gallery_tab_enum_test.dart`, `gallery_tab_shell_test.dart`. */
class TabTest {
  private val gallery = Capabilities(setOf(Capability.SharedSpaces), loaded = true)
  private val stock = Capabilities(setOf(Capability.Memories), loaded = true)

  private fun tabs(server: Capabilities = gallery) = Tab.shown(server)

  // Given a bar never arranged, when it is shown on a phone, then Albums and Spaces are both there, as on a tablet and
  // as on iOS.
  @Test
  fun `a phone has Albums and Spaces side by side, as a tablet`() {
    assertEquals(listOf(Photos, Albums, Spaces, Library), tabs())
    assertEquals(tabs(), Bar.tabs(null, wide = true, BarOffers.of(gallery, cleanup = false)))
  }

  @Test
  fun `a server without spaces has Albums only`() {
    assertEquals(listOf(Photos, Albums, Library), tabs(server = stock))
  }

  @Test
  fun `nothing changes places while the server has not said yet`() {
    assertEquals(listOf(Photos, Albums, Spaces, Library), tabs(server = Capabilities.Unknown))
  }

  // Given a bar the user arranged with one of the two, when the other was the tab shown, then the one in the bar stands for it.
  @Test
  fun `a tab that is shown stays, one whose place another took stands there`() {
    val phone = tabs()
    for (tab in phone) assertEquals(tab, tab.among(phone))
    assertEquals("a wide window's bar had Albums, a phone's has Spaces", Spaces, Albums.among(listOf(Photos, Spaces, Library)))
    assertEquals(Albums, Spaces.among(listOf(Photos, Albums, Library)))
    assertEquals(Albums, Spaces.among(tabs(server = stock)))
  }

  @Test
  fun `a place nobody has falls back to Photos`() = assertEquals(Photos, Library.among(listOf(Photos)))
}
