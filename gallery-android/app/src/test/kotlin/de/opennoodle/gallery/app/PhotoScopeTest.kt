package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a photo is seen among, by the page it was opened from: a swipe goes on to the next of these. */
class PhotoScopeTest {
  private val photo = RemoteId(1, 1)
  private val album = RemoteId(2, 2)
  private val space = RemoteId(3, 3)

  @Test
  fun `a photo of an album in a space opens among the album's photos, also where the viewer has no such album`() {
    // The page names no album: likes and comments are not the space's.
    val route = photoRoute(photo, null, Route.SpaceAlbum(space, album))
    for (inAlbum in listOf(true, false)) assertEquals("$inAlbum", TimelineScope.SpaceAlbum(space, album), scopeOf(route, inAlbum))
  }

  @Test
  fun `a photo of an album opens among the album's, and alone where it is none of them`() {
    val route = photoRoute(photo, album, null)
    assertEquals(TimelineScope.Album(album), scopeOf(route, inAlbum = true))
    assertEquals(TimelineScope.RemoteAssets(listOf(photo)), scopeOf(route, inAlbum = false))
  }

  @Test
  fun `a photo of a space's page opens among the space's, and a link to a photo alone`() {
    assertEquals(TimelineScope.Space(space), scopeOf(Route.Asset(photo, space = space), inAlbum = false))
    assertEquals(TimelineScope.RemoteAssets(listOf(photo)), scopeOf(Route.Asset(photo), inAlbum = false))
  }
}
