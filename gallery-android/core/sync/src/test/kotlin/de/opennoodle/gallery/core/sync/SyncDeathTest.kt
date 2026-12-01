package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The process dies at every step of a sync, between any two commits, inside any of them, before and after any request. What a
 * new process makes of what is left has to be what an undisturbed one has. (`mobile/integration_test/background_sync_*`.)
 */
class SyncDeathTest {
  @get:Rule val folder = TemporaryFolder()

  private class Killed : Error("killed")

  private val types = SyncRequest.entries.map { it.name }

  private fun model() = SyncServerModel.Model().apply {
    put("UserV1", data("id" to id("viewer"), "name" to "Viewer", "email" to ""))
    for (name in listOf("a", "b", "c", "d")) put("AssetV2", asset(name))
    put("AssetV2", asset("still", more = arrayOf("livePhotoVideoId" to id("motion"))))
    put("AssetV2", asset("motion", more = arrayOf("type" to "VIDEO")))
    put("PartnerV1", data("sharedById" to id("partner"), "sharedWithId" to id("viewer"), "inTimeline" to true), "sharedById")
    put("PartnerAssetV2", asset("theirs", "partner"))
    for (name in listOf("a", "theirs")) put("AssetExifV1", exif(name), "assetId")
    put("AlbumV2", data("id" to id("album"), "name" to "Album"))
    put("AlbumToAssetV1", data("albumId" to id("album"), "assetId" to id("a")), "albumId", "assetId")
    put("SharedSpaceV1", data("id" to id("space"), "createdById" to id("peer"), "name" to "Space"))
    put("SharedSpaceAssetCreateV1", asset("shared", "peer"))
    put("SharedSpaceToAssetV1", data("spaceId" to id("space"), "assetId" to id("shared")), "spaceId", "assetId")
    put("MemoryToAssetV2", data("memoryId" to id("memory"), "assetId" to id("a")), "memoryId", "assetId")
    put("AssetFavoriteV1", data("assetId" to id("shared")), "assetId")
  }

  /** What happens between two syncs. */
  private val changes: Map<String, SyncServerModel.Model.() -> Unit> = mapOf(
    "nothing yet" to { },
    "updates and deletions" to {
      put("AssetV2", asset("a", more = arrayOf("isFavorite" to true)))
      remove("AssetDeleteV1", data("assetId" to id("b"))) { _, data -> "${data["id"]}" == "\"${id("b")}\"" }
      remove("PartnerDeleteV1", data("sharedById" to id("partner"), "sharedWithId" to id("viewer"))) { type, _ -> type == "PartnerV1" || type == "PartnerAssetV2" }
      remove("SharedSpaceDeleteV1", data("spaceId" to id("space"))) { type, _ -> type.startsWith("SharedSpace") }
      remove("AssetFavoriteDeleteV1", data("assetId" to id("shared"))) { type, _ -> type == "AssetFavoriteV1" }
    },
    "a reset" to {
      remove("X", data()) { _, data -> id("b") in "$data" || id("space") in "$data" }
      forgetDeletions()
      pendingReset = true
      for (i in 1..4) put("AssetV2", asset("new $i"))
    },
  )

  @Test
  fun `a kill at any step leaves nothing behind that a restart does not set right`() {
    var deaths = 0
    for ((name, change) in changes) {
      val undisturbed = run(name, change, killAt = null).let { (tables, steps) -> tables to steps }
      assertTrue("$name: ${undisturbed.second}", undisturbed.second.size > 15)
      for (step in undisturbed.second.indices) {
        val (tables, steps) = run(name, change, killAt = step)
        assertEquals("$name, killed at step $step, ${steps[step]}", undisturbed.first, tables)
        deaths++
      }
    }
    println("$deaths deaths")
    assertTrue("$deaths deaths", deaths > 90)
  }

  /** Syncs, changes the server, and syncs again with a kill in the second sync; or in the first when nothing changes. */
  private fun run(name: String, change: SyncServerModel.Model.() -> Unit, killAt: Int?): Pair<JsonObject, List<String>> = runBlocking {
    val user = RemoteId.parse(id("viewer"))!!
    val model = model()
    var dir = folder.newFolder()
    SyncServerModel().start().use { server ->
      server.streams = model
      server.syncRequestTypes = types
      var stored = StoredSession()
      if (name != "nothing yet") {
        Rig(dir, server.address, user).use { rig ->
          assertTrue(rig.sync() is SyncResult.Complete)
          stored = rig.stored
        }
        model.change()
      }
      val steps = mutableListOf<String>()
      val rig = Rig(dir, server.address, user, stored, faults = { step ->
        if (steps.size == killAt) throw Killed().also { steps += step }
        if (steps.size < (killAt ?: Int.MAX_VALUE)) steps += step
      })
      val died = runCatching { rig.sync() }
      assertEquals("${died.exceptionOrNull()}", killAt != null, died.isFailure)
      if (killAt != null) {
        // The files as they are, without the goodbye of a close.
        val copy = folder.newFolder()
        for (file in listOf("core.sqlite", "core.sqlite-wal")) if (File(dir, file).exists()) File(dir, file).copyTo(File(copy, file))
        dir = copy
        stored = rig.stored
        rig.close()
      }
      val after = if (killAt == null) rig else Rig(dir, server.address, user, stored)
      after.use {
        if (killAt != null) assertTrue(it.sync() is SyncResult.Complete)
        it.tables() to steps
      }
    }
  }
}
