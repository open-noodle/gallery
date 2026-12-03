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

/** `library_collection_order_test.dart`, with spec 5.3: the one in the dock is not repeated, a tablet repeats neither. */
class LibraryOrderTest {
  private val gallery = Capabilities(setOf(Capability.SharedSpaces, Capability.Trash), loaded = true)
  private val stock = Capabilities(setOf(Capability.Trash), loaded = true)

  private fun lead(both: Boolean = false, spacesInDock: Boolean = true, server: Capabilities = gallery) =
    leadShelf(Tab.shown(both, spacesInDock, server), server)

  @Test
  fun `Spaces in the dock, Albums leads`() = assertEquals(Tab.Albums, lead())

  @Test
  fun `Albums in the dock, Spaces leads`() = assertEquals(Tab.Spaces, lead(spacesInDock = false))

  @Test
  fun `a server without spaces has nothing to lead with, Albums being in the dock`() {
    assertNull(lead(server = stock))
    assertNull(lead(spacesInDock = false, server = stock))
  }

  @Test
  fun `a tablet has both in its bar and repeats neither`() {
    for (setting in listOf(true, false)) assertNull(lead(both = true, spacesInDock = setting))
    assertNull(lead(both = true, server = stock))
  }

  @Test
  fun `before the server has said, the dock has Spaces and Albums leads`() = assertEquals(Tab.Albums, lead(server = Capabilities.Unknown))

  @Test
  fun `the trash is offered only where the server keeps one, unknown is absent`() {
    assertTrue(PhotoList.Trash.isOffered(stock))
    assertFalse(PhotoList.Trash.isOffered(Capabilities(setOf(Capability.SharedSpaces), loaded = true)))
    assertFalse(PhotoList.Trash.isOffered(Capabilities.Unknown))
    for (list in PhotoList.entries - PhotoList.Trash) assertTrue(list.isOffered(Capabilities.Unknown))
  }
}
