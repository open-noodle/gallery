package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.grid.GridWidget
import de.opennoodle.gallery.core.model.grid.WidgetSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Collections page's layout (#1425) where Android has more to say than the shared cases (`CollectionsLayoutFixtureTest`): real pin
 * texts, which are this app's own encoding of a page; the lead shelf built from the bar and the server; the editor's way in
 * ([CollectionsLayout.withGrid]); and the names the page shows.
 */
class CollectionsLayoutTest {
  private val albumsLead = Capabilities(setOf(Capability.SharedSpaces), loaded = true)

  private fun context(pins: List<String> = listOf("P1"), bar: List<Tab> = emptyList(), capabilities: Capabilities = albumsLead, pinShown: (String) -> Boolean = { true }) =
    CollectionsContext(pins, CollectionsContext.hasSpaces(capabilities), CollectionsContext.leadShelfOnly(bar, capabilities), pinShown)

  private fun drawn(layout: CollectionsLayout, c: CollectionsContext) = layout.drawn(c).map { "${it.id.wire}:${it.size.wire}" }

  private val albums = CollectionsWidgetId.Section(CollectionsSection.Albums)

  /** Given every widget of the catalogue and a pin, then its name is a string the app has, and it has an icon. */
  @Test
  fun `every widget has a name the strings know and an icon`() {
    for (id in CollectionsCatalogue.widgets.map { it.first } + CollectionsWidgetId.Pin("P1")) {
      assertNotNull(id.wire, COLLECTIONS_KEYS[id.grid.name])
      assertTrue(id.wire, id.grid.icon.isNotEmpty())
    }
  }

  /** Given a pin as this app writes it (a page as JSON, colons and slashes included), then `pin:` and its text read back as itself. */
  @Test
  fun `a real pin text reads back exactly`() {
    for (route in listOf(Route.Photos(PhotoList.Favorites), Route.Album(RemoteId(9, 1)), Route.Person(RemoteId(9, 2), RemoteId(9, 3)))) {
      val text = Pins.write(listOf(route)).single()
      val id = CollectionsWidgetId.Pin(text)
      assertEquals(id, CollectionsWidgetId.of(id.wire))
      assertEquals("pin:$text", id.wire)
    }
    for (section in CollectionsSection.entries) assertEquals(CollectionsWidgetId.Section(section), CollectionsWidgetId.of(section.wire))
  }

  /**
   * Given the bar as Android has it and what the server said, then the lead shelf alone is drawn of an untouched Albums and Spaces, as
   * today's page: Albums while the bar lacks it; else Spaces while the bar lacks it and the server has them, or has not said yet;
   * neither where the bar shows both.
   */
  @Test
  fun `untouched Albums and Spaces follow the lead shelf of the bar and the server`() {
    val read = CollectionsLayout.read(null, listOf("P1"))
    fun shelves(bar: List<Tab>, capabilities: Capabilities) =
      drawn(read, context(bar = bar, capabilities = capabilities)).filter { it.startsWith("albums") || it.startsWith("spaces") }
    assertEquals(listOf("albums:medium"), shelves(emptyList(), albumsLead))
    assertEquals(listOf("spaces:medium"), shelves(listOf(Tab.Albums), albumsLead))
    assertEquals("until the server has said, Spaces is there", listOf("spaces:medium"), shelves(listOf(Tab.Albums), Capabilities.Unknown))
    assertEquals("a server without spaces", emptyList<String>(), shelves(listOf(Tab.Albums), Capabilities(emptySet(), loaded = true)))
    assertEquals(emptyList<String>(), shelves(listOf(Tab.Albums, Tab.Spaces), albumsLead))
  }

  /**
   * The owner's rule on Android's lead shelf (#1425): with nothing in the bar, untouched Spaces is kept off the page because Albums leads;
   * edit mode lists it in Hidden all the same, and adding it draws it where its entry stands, after Albums, and touches it. Before the
   * server has said, Spaces is offered too; on a server without them it is neither drawn nor listed.
   */
  @Test
  fun `a section the lead shelf keeps off the page is listed in Hidden, and added where it stands`() {
    val spaces = CollectionsWidgetId.Section(CollectionsSection.Spaces)
    val c = context()
    val read = CollectionsLayout.read(null, listOf("P1"))
    assertEquals(listOf(spaces), read.hiddenIds(c))
    val added = read.restore(spaces, c)
    assertEquals(listOf("spaces"), added.touched)
    assertEquals(listOf("pinned:row", "albums:medium", "spaces:medium", "favorites:tile"), drawn(added, c).take(4))
    assertEquals(emptyList<CollectionsWidgetId>(), added.hiddenIds(c))
    assertTrue("written", added.isEdited)
    assertEquals(listOf(spaces), read.hiddenIds(context(capabilities = Capabilities.Unknown)))
    assertEquals(emptyList<CollectionsWidgetId>(), read.hiddenIds(context(capabilities = Capabilities(emptySet(), loaded = true))))
  }

  /** Given the editor's way in, a grid edited elsewhere, when it hides untouched Albums, then Albums is touched, as an edit here does. */
  @Test
  fun `a grid the editor changed touches what it hid`() {
    val c = context()
    val read = CollectionsLayout.read(null, listOf("P1"))
    val next = read.withGrid(read.grid.hide(albums, 4, read.isShown(c)))
    assertEquals(listOf("albums"), next.touched)
    assertTrue(next.isEdited)
    assertFalse(next.isSameArrangement(read))
    assertTrue("its own grid back is itself", read.withGrid(read.grid) === read)
  }

  /** Given only `touched` differs from the untouched page, then the layout is not the same arrangement, and Reset still writes. */
  @Test
  fun `touched alone is an arrangement and Reset writes it away`() {
    val text = CollectionsLayout.defaults.text.replace("\"touched\":[]", "\"touched\":[\"albums\"]")
    val stored = CollectionsLayout.read(text, listOf("P1"))
    assertEquals(listOf("albums"), stored.touched)
    assertEquals(CollectionsLayout.defaults.grid.widgets, stored.grid.widgets)
    assertFalse(stored.isSameArrangement(CollectionsLayout.read(null, listOf("P1"))))
    val reset = stored.reset()
    assertEquals(emptyList<String>(), reset.touched)
    assertTrue("written, so that the bar decides again", reset.isEdited)
    assertEquals(emptyList<String>(), CollectionsLayout.read(reset.toStore, listOf("P1")).touched)
  }

  /**
   * Given a section introduced hidden, then it stays off the default page: a new user finds it in Hidden (not marked new), and Reset puts
   * it back there, as the spec's "Reset restores the default layout" and "the default layout is today's page" say.
   */
  @Test
  fun `a section introduced hidden stays off the default page`() {
    val catalogue = CollectionsCatalogue.widgets.map { (id, w) ->
      id to if (id == CollectionsWidgetId.Section(CollectionsSection.Memories)) w.copy(introduced = GridWidget.Introduced.Hidden) else w
    }
    val memories = CollectionsWidgetId.Section(CollectionsSection.Memories)
    val c = context()
    val fresh = CollectionsLayout.read(null, listOf("P1"), catalogue)
    assertFalse("a new user's page", "memories:medium" in drawn(fresh, c))
    assertTrue(memories in fresh.hiddenIds(c))
    assertTrue("nothing is new to a new user", fresh.isNew.isEmpty())
    val shown = fresh.restore(memories, c)
    assertTrue("memories:medium" in drawn(shown, c))
    val reset = shown.reset(catalogue)
    assertFalse("Reset: the default page", "memories:medium" in drawn(reset, c))
    assertTrue(memories in reset.hiddenIds(c))
  }

  /** Given a pin widget whose page is not here (a deleted album), then it is not drawn, and its entry keeps its place. */
  @Test
  fun `a pin whose page is not here is not drawn and keeps its place`() {
    val text = """{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"pin:P2","size":"small"},{"id":"albums","size":"medium"}]}"""
    val layout = CollectionsLayout.read(text, listOf("P1", "P2"))
    val c = context(listOf("P1", "P2"), pinShown = { it != "P2" })
    assertFalse(drawn(layout, c).any { it.startsWith("pin:") })
    assertFalse("not listed in Hidden either", layout.hiddenIds(c).any { it is CollectionsWidgetId.Pin })
    assertEquals(listOf("P1"), layout.rowPins(c))
    val moved = layout.move(CollectionsWidgetId.Section(CollectionsSection.People), 0, c)
    assertEquals(listOf("people", "pinned", "pin:P2", "albums"), moved.grid.widgets.map { it.id }.take(4))
  }

  /** Given a layout written by this app with a real pin, then the text keeps `/` unescaped and reads back as the same layout. */
  @Test
  fun `a layout with a real pin is written as iOS writes it and read back`() {
    val pin = Pins.write(listOf(Route.Album(RemoteId(9, 1)))).single()
    val c = context(listOf("P1", pin))
    val layout = CollectionsLayout.read(null, c.pins).place(pin, 1, c).resize(CollectionsWidgetId.Pin(pin), WidgetSize.Small, c)
    val text = layout.toStore
    assertNotNull(text)
    assertTrue(text!!.startsWith("""{"hidden":[],"touched":[],"v":1,"widgets":[{"id":"pinned","size":"row"},{"id":"pin:"""))
    assertFalse(text.contains("\\/"))
    val again = CollectionsLayout.read(text, c.pins)
    assertTrue(again.isSameArrangement(layout))
    assertEquals(drawn(layout, c), drawn(again, c))
    assertNull("nothing stored is nothing to store", CollectionsLayout.read(null, c.pins).toStore)
  }

  /** The pin limit stays twelve: an older build keeps only the first twelve and writes them back. */
  @Test
  fun `the pin limit stays twelve`() {
    assertEquals(12, Pins.MOST)
  }

  /**
   * The owner's rule for a section the bar keeps off the page (#1425): with Albums and Spaces both in the bar, untouched, neither is
   * drawn, but edit mode offers both under Hidden; adding one draws it and touches it; hiding it again keeps it touched and listed;
   * Reset brings back the bar's rule. Spaces on a server without them is neither drawn nor listed.
   */
  @Test
  fun `a section the bar keeps off the page is offered under Hidden, and adding it touches it`() {
    val spaces = CollectionsWidgetId.Section(CollectionsSection.Spaces)
    val c = context(bar = listOf(Tab.Albums, Tab.Spaces))
    val read = CollectionsLayout.read(null, listOf("P1"))
    assertFalse(drawn(read, c).any { it.startsWith("albums:") || it.startsWith("spaces:") })
    assertEquals(listOf(albums, spaces), read.hiddenIds(c))

    val added = read.restore(albums, c)
    assertTrue(drawn(added, c).any { it.startsWith("albums:") })
    assertEquals(listOf("albums"), added.touched)
    assertEquals(listOf(spaces), added.hiddenIds(c))

    val hiddenAgain = added.hide(albums, c)
    assertFalse(drawn(hiddenAgain, c).any { it.startsWith("albums:") })
    assertEquals(listOf("albums"), hiddenAgain.touched)
    assertTrue(albums in hiddenAgain.hiddenIds(c))

    val reset = hiddenAgain.reset()
    assertEquals(emptyList<String>(), reset.touched)
    assertFalse(drawn(reset, c).any { it.startsWith("albums:") })
    assertEquals(listOf(albums, spaces), reset.hiddenIds(c))

    // No Spaces on this server: neither drawn nor offered.
    val none = context(bar = listOf(Tab.Albums, Tab.Spaces), capabilities = Capabilities(emptySet(), loaded = true))
    assertEquals(listOf(albums), read.hiddenIds(none))
  }
}
