package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `library_collection_order_test.dart`, changed: the one in the bar is not repeated; the bar as it came has both. */
class LibraryOrderTest {
  private val gallery = Capabilities(setOf(Capability.SharedSpaces, Capability.Trash), loaded = true)
  private val stock = Capabilities(setOf(Capability.Trash), loaded = true)

  private fun lead(shown: List<Tab>, server: Capabilities = gallery) = leadShelf(shown, server)

  private fun asItCame(server: Capabilities = gallery) = lead(Tab.shown(server), server)

  @Test
  fun `a bar as it came has both, on a phone as on a tablet, and repeats neither`() {
    assertNull(asItCame())
    assertNull(asItCame(Capabilities.Unknown))
    assertNull("Albums being in the bar, and no spaces", asItCame(stock))
  }

  @Test
  fun `a bar arranged with Spaces only, Albums leads`() = assertEquals(Tab.Albums, lead(listOf(Tab.Photos, Tab.Spaces, Tab.Library)))

  @Test
  fun `a bar arranged with Albums only, Spaces leads`() = assertEquals(Tab.Spaces, lead(listOf(Tab.Photos, Tab.Albums, Tab.Library)))

  @Test
  fun `a server without spaces has nothing to lead with, Albums being in the bar`() =
    assertNull(lead(listOf(Tab.Photos, Tab.Albums, Tab.Library), stock))

  @Test
  fun `before the server has said, a bar with Albums only has Spaces lead`() =
    assertEquals(Tab.Spaces, lead(listOf(Tab.Photos, Tab.Albums, Tab.Library), Capabilities.Unknown))

  @Test
  fun `the trash is offered only where the server keeps one, unknown is absent`() {
    assertTrue(PhotoList.Trash.isOffered(stock))
    assertFalse(PhotoList.Trash.isOffered(Capabilities(setOf(Capability.SharedSpaces), loaded = true)))
    assertFalse(PhotoList.Trash.isOffered(Capabilities.Unknown))
    for (list in PhotoList.entries - PhotoList.Trash) assertTrue(list.isOffered(Capabilities.Unknown))
  }
}
