package de.opennoodle.gallery.feature.library

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.PhotoList
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A pin's mosaic photos as the Library's model reads them (#1425; iOS `PinWidgetTests`): one reader per pin, let go of once unpinned. */
class LibraryModelPhotosTest {
  private val italy = Route.Album(RemoteId(1, 1))
  private val italyScope = TimelineScope.Album(RemoteId(1, 1))
  private val settings = FakeSettings()
  private val timelines = FakeTimelines()
  private val views = CoroutineScope(Job() + Dispatchers.Unconfined)

  private fun model(vararg pins: Route): LibraryModel {
    settings.change { it.copy(libraryPins = Pins.write(pins.toList())) }
    return LibraryModel(CoroutineScope(Job() + Dispatchers.Unconfined), timelines, settings, flowOf(LibraryFacts()))
  }

  /** A view that shows [of]'s mosaic until the job is cancelled. */
  private fun see(model: LibraryModel, of: TimelineScope) = views.launch { model.pinPhotos(of).collect {} }

  /**
   * Given a pin's mosaic seen twice at once (the widget and its lifted copy while it is carried), then one reader of its index serves
   * both, and the photos stay while either is seen.
   */
  @Test
  fun `two views of a pin share one reader`() {
    timelines.open(italyScope, 4)
    val model = model(italy)
    val card = see(model, italyScope)
    val copy = see(model, italyScope)
    copy.cancel()
    assertEquals("the card still shows them", 4, model.pinPhotos(italyScope).value?.count)
    card.cancel()
    assertEquals("one reader for both", 1, timelines.opened.count { it.scope == italyScope })
  }

  /** Given a pin whose mosaic was seen, when it is unpinned, then its photos and its reader are let go of: pinned again, it is read anew. */
  @Test
  fun `an unpinned pin's photos are let go of`() {
    timelines.open(italyScope, 4)
    val model = model(italy, Route.Photos(PhotoList.Favorites))
    see(model, italyScope).cancel()
    assertEquals(4, model.pinPhotos(italyScope).value?.count)
    model.unpin(italy)
    assertEquals("its reader is closed", emptyList<FakeTimelines.Source>(), timelines.openNow(italyScope))
    assertNull("let go of", model.pinPhotos(italyScope).value)
    model.pin(italy)
    see(model, italyScope).cancel()
    assertEquals("opened anew", 2, timelines.opened.count { it.scope == italyScope })
  }

  /** Given Favorites drawn as a mosaic (a list read like a pin's page, pinned or not), then its photos are kept while pins change. */
  @Test
  fun `a quick list's photos stay while pins change`() {
    timelines.open(PhotoList.Favorites.scope, 3)
    val model = model(italy)
    see(model, PhotoList.Favorites.scope).cancel()
    model.unpin(italy)
    assertEquals(3, model.pinPhotos(PhotoList.Favorites.scope).value?.count)
  }
}
