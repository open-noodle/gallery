package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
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
}
