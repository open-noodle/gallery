package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.AppSettings
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Library's model keeps `libraryLayout` in step with the pins (#1425), as the iOS build's `LibraryModel` does: one per account, a pin
 * pinned while the Pinned row is hidden lands at the start of the page, and unpinning takes the pin's widget with it.
 */
class LibraryLayoutTest {
  private val settings = FakeSettings()
  private val owner = MutableStateFlow<String?>("alice")
  private val facts = MutableStateFlow(LibraryFacts(Capabilities(setOf(Capability.SharedSpaces), loaded = true)))
  private val model = LibraryModel(CoroutineScope(Job() + Dispatchers.Unconfined), FakeTimelines(), settings, facts, owner = owner)

  private val italy = Route.Album(RemoteId(9, 1))
  private val italyText = Pins.write(listOf(italy)).single()

  private fun stored() = CollectionsLayout.read(settings.state.value.layoutOf(owner.value), Pins.write(model.pins.value))

  private fun drawn(layout: CollectionsLayout) = layout.drawn(model.layoutContext()).map { "${it.id.wire}:${it.size.wire}" }

  /**
   * Given nothing stored and the bar as it came, which shows Albums and Spaces, then the model's layout is today's page, with no lead
   * shelf, and nothing is written.
   */
  @Test
  fun `nothing stored is today's page and writes nothing`() {
    assertEquals(
      listOf("pinned:row", "favorites:tile", "videos:tile", "recentlyAdded:tile", "people:medium", "places:medium", "memories:medium"),
      drawn(model.layout.value),
    )
    assertNull(settings.state.value.libraryLayout)
  }

  /** Given the Pinned row shown, when a page is pinned, then it joins the row and no layout is written. */
  @Test
  fun `a pin with the row shown joins the row and writes no layout`() {
    model.pin(italy)
    assertEquals(listOf(Pins.write(listOf(Route.Photos(PhotoList.Favorites))).single(), italyText), model.layout.value.rowPins(model.layoutContext()))
    assertNull(settings.state.value.libraryLayout)
  }

  /** Given the Pinned row hidden, when a page is pinned, then it is stored as a tile at the start of the page. */
  @Test
  fun `a pin with the row hidden lands as a tile at the start`() {
    model.setLayout(model.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.Pinned), model.layoutContext()))
    model.pin(italy)
    assertTrue(italy in model.pins.value)
    assertEquals("pin:$italyText:tile", drawn(stored()).first())
    assertEquals("alice", settings.state.value.libraryLayoutOf)
  }

  /** Given a pin with a widget, when it is unpinned, then it leaves the pins and its widget leaves the stored layout. */
  @Test
  fun `unpinning takes the pin's widget with it`() {
    model.pin(italy)
    model.setLayout(model.layout.value.place(italyText, 1, model.layoutContext()))
    assertTrue(settings.state.value.libraryLayout!!.contains("pin:"))
    model.unpin(italy)
    assertFalse(italy in model.pins.value)
    assertFalse(settings.state.value.libraryLayout!!.contains("pin:"))
  }

  /** Given a pin without a widget, when it is unpinned, then no layout is written. */
  @Test
  fun `unpinning a pin of the row writes no layout`() {
    model.pin(italy)
    model.unpin(italy)
    assertNull(settings.state.value.libraryLayout)
  }

  /** Given alice arranged her page, when bob signs in here, then bob has the untouched page, and his change is his own. */
  @Test
  fun `another account has the untouched page`() {
    model.setLayout(model.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.People), model.layoutContext()))
    assertEquals(listOf("people"), model.layout.value.grid.hidden)
    owner.value = "bob"
    assertEquals(emptyList<String>(), model.layout.value.grid.hidden)
    assertNull(model.layout.value.toStore)
    owner.value = "alice"
    assertEquals(listOf("people"), model.layout.value.grid.hidden)
  }

  /** Given alice's arranged page, when bob's editor saves his page unchanged, then nothing is written and alice's arrangement stays. */
  @Test
  fun `saving a layout that changes nothing writes nothing`() {
    model.setLayout(model.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.People), model.layoutContext()))
    val alices = settings.state.value
    owner.value = "bob"
    model.setLayout(model.layout.value)
    assertEquals(alices, settings.state.value)
  }

  /** Given the bar the page shows, then untouched Albums and Spaces follow its lead shelf, read on every draw. */
  @Test
  fun `the bar the page shows decides the lead shelf`() {
    model.seeBar(listOf(Tab.Photos, Tab.Albums, Tab.Library))
    assertTrue("spaces:medium" in drawn(model.layout.value))
    assertFalse("albums:medium" in drawn(model.layout.value))
    model.seeBar(listOf(Tab.Photos, Tab.Albums, Tab.Spaces, Tab.Library))
    assertFalse(drawn(model.layout.value).any { it.startsWith("albums") || it.startsWith("spaces") })
  }

  /** Given settings kept before `libraryLayoutOf`, then the layout is anyone's, as the pins are. */
  @Test
  fun `a layout kept before whose it was is anyone's`() {
    assertEquals("mine", AppSettings(libraryLayout = "mine").layoutOf("bob"))
    assertNull(AppSettings(libraryLayout = "mine", libraryLayoutOf = "alice").layoutOf("bob"))
    assertEquals("mine", AppSettings(libraryLayout = "mine", libraryLayoutOf = "alice").layoutOf("alice"))
  }

  /**
   * Given a pin with a widget of its own whose page is not here (a deleted album: the page says which pins it can show), then the
   * context the page draws against leaves its widget out, as the row leaves the pin out, and its entry keeps its place (review M4).
   */
  @Test
  fun `a pin whose page is not here is not drawn and keeps its place`() {
    model.pin(italy)
    model.setLayout(model.layout.value.place(italyText, 1, model.layoutContext()))
    assertTrue("pin:$italyText:tile" in drawn(model.layout.value))
    model.seePins(setOf(Pins.write(listOf(Route.Photos(PhotoList.Favorites))).single()))
    assertFalse("pin:$italyText:tile" in drawn(model.layout.value))
    assertTrue(model.layout.value.grid.widgets.any { it.id == "pin:$italyText" })
    model.seePins(null)
    assertTrue("pin:$italyText:tile" in drawn(model.layout.value))
  }
}
