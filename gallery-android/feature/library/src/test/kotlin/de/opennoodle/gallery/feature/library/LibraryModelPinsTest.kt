package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `libraryPins` as the Library's model keeps it (#1425; iOS `LibraryModelTests`): what another version of the app wrote stays as it was. */
class LibraryModelPinsTest {
  private val favorites = Route.Photos(PhotoList.Favorites)
  private val videos = Route.Photos(PhotoList.Videos)
  private val settings = FakeSettings()

  private fun model() = LibraryModel(CoroutineScope(Job() + Dispatchers.Unconfined), FakeTimelines(), settings, flowOf(LibraryFacts()))

  private fun text(route: Route) = Pins.write(listOf(route)).single()

  /**
   * Given pins another version of the app wrote that this one cannot read, when a pin is added, moved or removed, then they stay in
   * `libraryPins`, each after the pin it followed; a pin this app reads keeps the text it was stored as, so a widget of the layout that
   * names it still finds it.
   */
  @Test
  fun `pins this app cannot read are kept as they were`() {
    // The same pin as an older app wrote it: other spacing, the same page.
    val spaced = text(favorites).replace(":", ": ")
    val newer = """{"type":"de.opennoodle.gallery.core.model.Route.Hologram","id":"x"}"""
    val newest = "not json"
    settings.change { it.copy(libraryPins = listOf(newer, spaced, newest)) }
    val model = model()
    assertEquals(listOf(favorites), model.pins.value)
    assertEquals("the text it was stored as", listOf(spaced), model.layoutContext().pins)
    model.setLayout(model.layout.value.place(spaced, 1, model.layoutContext()))

    model.pin(videos)
    assertEquals(listOf(newer, spaced, newest, text(videos)), settings.state.value.libraryPins)
    assertTrue("its widget still names it", model.layout.value.drawn(model.layoutContext()).any { it.id == CollectionsWidgetId.Pin(spaced) })
    model.move(videos, -1)
    assertEquals(listOf(newer, text(videos), spaced, newest), settings.state.value.libraryPins)
    model.putBack(spaced)
    assertEquals("put back last, the others as they were", listOf(newer, text(videos), spaced, newest), settings.state.value.libraryPins)
    model.unpin(favorites)
    assertEquals("what followed it follows the pin before it", listOf(newer, text(videos), newest), settings.state.value.libraryPins)
  }
}
