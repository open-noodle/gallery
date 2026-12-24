package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.connect.ServerConfig
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.feature.places.MapServer
import org.junit.Assert.assertEquals
import org.junit.Test

class PlacesTest {
  private val version = ServerVersion(5, 11, 1)
  private val config = ServerConfig(mapLightStyleUrl = "https://x/l", mapDarkStyleUrl = "https://x/d")
  private val online = ServerLink("https://x", ServerState.Reachable)

  @Test
  fun `maps are off only where the server says so`() {
    assertEquals(MapServer("https://x/l", "https://x/d", isOff = false, isOnline = true), mapServer(ServerFacts(version, ServerFeatures(map = true), config), online))
    assertEquals(MapServer("https://x/l", "https://x/d", isOff = true, isOnline = true), mapServer(ServerFacts(version, ServerFeatures(map = false), config), online))
    assertEquals("not read yet", MapServer(isOff = false, isOnline = false), mapServer(ServerFacts(), null))
    assertEquals("only its features are", false, mapServer(ServerFacts(null, ServerFeatures(map = false)), online).isOff)
    assertEquals(false, mapServer(ServerFacts(version, ServerFeatures(map = true), config), online.copy(state = ServerState.Unreachable)).isOnline)
  }

  @Test
  fun `a photo opens among those it is seen with, by its own row`() {
    val opened = ArrayList<Pair<TimelineScope, RowKey>>()
    val open = openAmong { scope, row -> opened += scope to row }
    val photo = AssetRef(RowKey(0, 7), RemoteId(1, 2))
    val seen = listOf(TimelineScope.Map(GeoBounds(50.0, 10.0, 54.0, 14.0), MapFilter(onlyFavorites = true)), TimelineScope.Place("Berlin"))
    for (scope in seen) open.open(photo, scope)
    assertEquals(seen.map { it to RowKey(0, 7) }, opened)
  }
}
