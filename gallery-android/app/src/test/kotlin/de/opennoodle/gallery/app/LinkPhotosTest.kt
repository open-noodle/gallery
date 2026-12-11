package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.SelectionFiles
import de.opennoodle.gallery.core.model.LinkSource
import de.opennoodle.gallery.core.model.Navigation
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.rest.links.LinkDraft
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinkPhotosTest {
  @get:Rule val folder = TemporaryFolder()

  private val photos by lazy { LinkPhotos(SelectionFiles(folder.root.resolve("links"))) }
  private fun draft(size: Int) = LinkDraft(List(size) { RemoteId(it.toLong() - 5, Long.MIN_VALUE + it) }, null, RemoteId(9, 9), 3)

  /** As the system keeps it. */
  private fun kept(route: Route.NewLink): String = Json.encodeToString(Navigation.serializer(), Navigation().push(route))
  private fun restored(text: String) = Json.decodeFromString(Navigation.serializer(), text).pages.single().route as Route.NewLink

  @Test
  fun `what a link is made of comes back, however much it is, and little is kept of it`() = runBlocking {
    for (size in listOf(1, 200, 201, 20_000)) {
      val text = kept(photos.routeOf(draft(size)))
      assertEquals("$size", draft(size), photos.draftOf(restored(text).of))
      assertTrue("$size: ${text.length}", text.length < 10_000)
    }
    val album = LinkDraft(emptyList(), RemoteId(1, 1), RemoteId(2, 2))
    assertEquals(album, photos.draftOf(restored(kept(photos.routeOf(album))).of))
  }

  @Test
  fun `photos of pages that are gone are not kept`() = runBlocking {
    val (here, gone) = List(2) { photos.routeOf(draft(500)) }
    photos.keepOnly(Navigation().push(Route.SharedLinks).push(here))
    assertEquals(draft(500), photos.draftOf(here.of))
    assertNull(photos.draftOf(gone.of))
    assertNull(photos.draftOf(LinkSource.Photos(emptyList(), file = "never")))
  }
}
