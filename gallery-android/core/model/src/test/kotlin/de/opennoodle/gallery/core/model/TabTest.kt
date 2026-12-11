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

  private fun tabs(both: Boolean = false, spacesInDock: Boolean = true, server: Capabilities = gallery) = Tab.shown(both, spacesInDock, server)

  @Test
  fun `a phone has one place for Spaces or Albums`() {
    assertEquals(listOf(Photos, Spaces, Library), tabs())
    assertEquals(listOf(Photos, Albums, Library), tabs(spacesInDock = false))
  }

  @Test
  fun `a tablet has both, whatever the setting says`() {
    for (setting in listOf(true, false)) assertEquals(listOf(Photos, Albums, Spaces, Library), tabs(both = true, spacesInDock = setting))
  }

  @Test
  fun `a server without spaces has Albums only`() {
    assertEquals(listOf(Photos, Albums, Library), tabs(server = stock))
    assertEquals(listOf(Photos, Albums, Library), tabs(both = true, server = stock))
  }

  @Test
  fun `nothing changes places while the server has not said yet`() {
    assertEquals(listOf(Photos, Spaces, Library), tabs(server = Capabilities.Unknown))
  }

  @Test
  fun `a tab that is shown stays, one whose place another took stands there`() {
    val phone = tabs()
    for (tab in phone) assertEquals(tab, tab.among(phone))
    assertEquals("the setting was switched, or a tablet window became narrow", Spaces, Albums.among(phone))
    assertEquals(Albums, Spaces.among(tabs(spacesInDock = false)))
    assertEquals(Albums, Spaces.among(tabs(both = true, server = stock)))
    assertEquals(Albums, Albums.among(tabs(both = true)))
    assertEquals(Spaces, Spaces.among(tabs(both = true)))
  }

  @Test
  fun `a place nobody has falls back to Photos`() = assertEquals(Photos, Library.among(listOf(Photos)))
}
