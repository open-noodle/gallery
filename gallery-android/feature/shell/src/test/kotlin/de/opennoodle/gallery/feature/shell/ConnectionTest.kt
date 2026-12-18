package de.opennoodle.gallery.feature.shell

import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionTest {
  private fun of(state: ServerState, offline: Boolean = false, other: Boolean = false, network: Boolean = false) =
    Connection.of(ServerLink("nas", state, offline, other, if (network) UnverifiedNetwork("wifi") else null))

  @Test
  fun `offline is the server not answering, whatever the network`() {
    for (offline in listOf(true, false)) assertEquals(Connection.Offline, of(ServerState.Unreachable, offline))
    assertEquals("a home server on a Wi-Fi without internet is online", Connection.Fine, of(ServerState.Reachable, offline = true))
  }

  @Test
  fun `what is not known yet is not said`() {
    assertEquals(Connection.Fine, Connection.of(null))
    assertEquals(Connection.Fine, of(ServerState.Unknown))
  }

  @Test
  fun `what the user has to settle is said, unless nothing answers at all`() {
    for (state in listOf(ServerState.Unknown, ServerState.Reachable)) {
      assertEquals(Connection.NeedsAttention, of(state, other = true))
      assertEquals(Connection.NeedsAttention, of(state, network = true))
    }
    assertEquals(Connection.Offline, of(ServerState.Unreachable, network = true))
  }
}
