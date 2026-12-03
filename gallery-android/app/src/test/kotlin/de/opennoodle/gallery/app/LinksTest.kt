package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import de.opennoodle.gallery.core.model.Tab
import de.opennoodle.gallery.feature.shell.account.AccountLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** `app_store_links_test.dart`. */
class LinksTest {
  @Test
  fun `links lead to Gallery's own places, and an update to its releases`() {
    assertEquals(
      listOf("https://docs.opennoodle.de", "https://github.com/open-noodle/gallery", "https://github.com/open-noodle/gallery/releases/latest"),
      AccountLink.entries.map { it.url },
    )
  }

  @Test
  fun `every tab has a page, and there is no search button yet`() {
    assertEquals(Tab.entries, Registry.tabs { error("nothing is shown") }.map { it.tab })
    assertEquals(null, Registry.search())
  }

  @Test
  fun `a link leads to a page only where there is one`() {
    for (route in Route.sections + Route.Settings + Route.Licenses + Route.SharedLinks + Route.Partners + Route.AlbumActivity(RemoteId(1, 1)) + Route.Asset(RemoteId(1, 1))) assertTrue("$route", Registry.canOpen(route))
    val one = RemoteId(1, 1)
    for (route in listOf(Route.Album(one), Route.Space(one), Route.SpaceMembers(one), Route.SpaceAlbums(one, one), Route.SpaceAlbum(one, one), Route.AddPhotos(album = one))) {
      assertTrue("$route", Registry.canOpen(route))
    }
    for (route in listOf(Route.Connect, Route.LockedFolder)) assertFalse("$route", Registry.canOpen(route))
  }
}
