package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

/**
 * What the server is asked before a copy on this phone is deleted (33.4). Every answer but "this user's, these bytes, not in the
 * trash" keeps the copy: a wrong yes deletes the only one there is.
 */
class ServerCopyCheckTest : BackupTest() {
  private val bytes = "the photo".toByteArray()
  private val key = DeviceKey("external_primary", "v1", 1)
  private val copy = mapOf(key to Sha1.digest().digest(bytes))

  private suspend fun App.refusal() = engine.copyCheck.refusals(copy)[key]

  /** As the server would answer for [asset], with what a test changes. */
  private fun forged(asset: Cloud.Asset, owner: String = asset.owner, trashed: Boolean = false) = SyncServerModel.json(
    data(
      "id" to asset.id, "ownerId" to owner, "checksum" to Base64.getEncoder().encodeToString(Cloud.bytes(asset.sha1)),
      "isTrashed" to trashed, "visibility" to "timeline",
    ),
  )

  @Test
  fun `a copy the user has on the server, untrashed and with these bytes, may go`() = app {
    cloud.store(me, bytes)
    signIn(me)
    assertEquals(null, refusal())
  }

  @Test
  fun `one the server does not have stays`() = app {
    signIn(me)
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }

  @Test
  fun `one the server has only in its trash stays`() = app {
    val asset = cloud.store(me, bytes)
    cloud.change(asset) { trashed = true }
    signIn(me)
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }

  /** The check and the asset's own answer are two requests: it may be trashed in between. */
  @Test
  fun `one whose asset says it is in the trash stays`() = app {
    val asset = cloud.store(me, bytes)
    cloud.before = { if (it.url.encodedPath == "/api/assets/${asset.id}") forged(asset, trashed = true) else null }
    signIn(me)
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }

  @Test
  fun `one whose asset is another user's stays`() = app {
    val asset = cloud.store(me, bytes)
    cloud.before = { if (it.url.encodedPath == "/api/assets/${asset.id}") forged(asset, owner = SyncServerModel.id("you")) else null }
    signIn(me)
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }

  /** Gallery names the duplicate it kept for bytes the user resolved away: that one has other bytes. */
  @Test
  fun `one the server names by another asset with other bytes stays`() = app {
    val kept = cloud.store(me, "the better one".toByteArray())
    val gone = cloud.store(me, bytes)
    cloud.resolve(kept, gone)
    signIn(me)
    assertEquals(CopyRefusal.Differs, refusal())
  }

  @Test
  fun `one whose asset cannot be read stays`() = app {
    val asset = cloud.store(me, bytes)
    cloud.before = { if (it.url.encodedPath == "/api/assets/${asset.id}") Cloud.error(400, "Not found or no asset.read access") else null }
    signIn(me)
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }

  @Test
  fun `when asking fails, the copy stays`() = app {
    val asset = cloud.store(me, bytes)
    signIn(me)
    cloud.before = { if (it.url.encodedPath == "/api/assets/${asset.id}") Cloud.error(500, "busy") else null }
    assertEquals(CopyRefusal.NotOnServer, refusal())
    cloud.before = { if (it.url.encodedPath == "/api/assets/bulk-upload-check") Cloud.error(500, "busy") else null }
    assertEquals(CopyRefusal.NotOnServer, refusal())
    cloud.before = { if (it.url.encodedPath.startsWith("/api/assets/")) MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() else null }
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }

  @Test
  fun `signed out, every copy stays`() = app {
    cloud.store(me, bytes)
    assertEquals(CopyRefusal.NotOnServer, refusal())
  }
}
