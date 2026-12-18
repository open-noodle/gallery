package de.opennoodle.gallery.app.platform

import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.core.model.grid.WidgetSize
import de.opennoodle.gallery.feature.library.CollectionsLayout
import de.opennoodle.gallery.feature.library.CollectionsSection
import de.opennoodle.gallery.feature.library.CollectionsWidgetId
import de.opennoodle.gallery.feature.library.LibraryFacts
import de.opennoodle.gallery.feature.library.LibraryModel
import de.opennoodle.gallery.feature.library.Pins
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * `libraryLayout` end to end (#1425): kept in the app's settings file, per account as the pins are, read by the Library's model into the
 * Collections layout, changed, written back, and read again after a restart, as `AppGraph` wires them.
 */
class CollectionsLayoutStorageTest {
  @get:Rule val folder = TemporaryFolder()

  private val file get() = File(folder.root, "settings")

  /** The settings file as the app opens it at start, writing at once. */
  private fun open() = SettingsFile(file, { it.run() }, { throw it })

  private object NoTimelines : TimelinePort {
    override fun open(scope: TimelineScope): TimelineSource? = null
    override suspend fun rowOf(asset: RemoteId): RowKey? = null
  }

  /** The Library's model over [settings] for [owner], with the bar showing neither Albums nor Spaces (Albums leads). */
  private fun model(settings: SettingsFile, owner: String = "alice") =
    LibraryModel(CoroutineScope(Job() + Dispatchers.Unconfined), NoTimelines, settings, flowOf(LibraryFacts(spaces)), owner = MutableStateFlow(owner))
      .also { it.seeBar(listOf(Tab.Photos, Tab.Library)) }

  private val spaces = Capabilities(setOf(Capability.SharedSpaces), loaded = true)

  private fun drawn(model: LibraryModel) = model.layout.value.drawn(model.layoutContext()).map { "${it.id.wire}:${it.size.wire}" }

  private val today = listOf("pinned:row", "albums:medium", "favorites:tile", "videos:tile", "recentlyAdded:tile", "people:medium", "places:medium", "memories:medium")

  private fun album(n: Long) = Route.Album(RemoteId(9, n))

  /**
   * Given the page arranged (a pin placed and made medium, Places hidden, People moved first) and saved, when the app starts again from
   * its settings file, then the same layout is read: the same lists, the same drawing, Hidden and the row.
   */
  @Test
  fun `a layout survives a restart`() {
    val model = model(open())
    model.pin(album(1))
    val pin = Pins.write(listOf(album(1))).single()
    val c = model.layoutContext()
    model.setLayout(
      model.layout.value.place(pin, 1, c).resize(CollectionsWidgetId.Pin(pin), WidgetSize.Medium, c)
        .hide(CollectionsWidgetId.Section(CollectionsSection.Places), c).move(CollectionsWidgetId.Section(CollectionsSection.People), 0, c),
    )
    val before = model.layout.value

    val again = model(open())
    assertTrue(again.layout.value.isSameArrangement(before))
    assertEquals(listOf("people:medium", "pinned:row", "pin:$pin:medium"), drawn(again).take(3))
    // Spaces, untouched and kept off the page by the lead shelf, is listed after what was hidden (the owner's rule).
    assertEquals(listOf("places", "spaces"), again.layout.value.hiddenIds(again.layoutContext()).map { it.wire })
    assertEquals(Pins.write(listOf(Route.Photos(PhotoList.Favorites))), again.layout.value.rowPins(again.layoutContext()))
  }

  /**
   * Given the settings file of today's app, twelve pins and no `libraryLayout`, then the page is today's: the Pinned row holds all twelve
   * in their order, the sections follow in today's order, and reading writes nothing.
   */
  @Test
  fun `twelve pins and no layout read as today's page`() {
    val routes = listOf<Route>(Route.Photos(PhotoList.Favorites)) + (1L..11L).map(::album)
    open().change { it.copy(libraryPins = Pins.write(routes), libraryPinsOf = "alice") }
    val before = file.readText()
    val model = model(open())
    assertEquals(routes, model.pins.value)
    assertEquals(Pins.write(routes), model.layout.value.rowPins(model.layoutContext()))
    assertEquals(today, drawn(model))
    assertNull(model.layout.value.toStore)
    assertEquals("reading writes nothing", before, file.readText())
  }

  /** Given alice arranged her page and saved it, when bob signs in on this device, then he has the untouched page. */
  @Test
  fun `another account has the untouched page`() {
    val alice = model(open())
    alice.setLayout(alice.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.People), alice.layoutContext()))
    assertEquals("alice", open().state.value.libraryLayoutOf)
    val bob = model(open(), owner = "bob")
    assertEquals(today, drawn(bob))
    assertNull(bob.layout.value.toStore)
    assertEquals(today - "people:medium", drawn(model(open())))
  }

  /** Given the Pinned row hidden and saved, when a page is pinned, then after a restart it is a tile at the start of the page. */
  @Test
  fun `a pin made while the row is hidden is at the start after a restart`() {
    val model = model(open())
    model.setLayout(model.layout.value.hide(CollectionsWidgetId.Section(CollectionsSection.Pinned), model.layoutContext()))
    model.pin(album(2))
    val again = model(open())
    assertEquals("pin:${Pins.write(listOf(album(2))).single()}:tile", drawn(again).first())
    assertEquals(CollectionsLayout.read(open().state.value.libraryLayout, Pins.write(again.pins.value)), again.layout.value)
  }
}
