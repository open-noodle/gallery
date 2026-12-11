package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.PhotoText
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.lines
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The text the server read in photos, from the stream to what the viewer's overlay reads (`CollectionsPort.photoText`). */
class PhotoTextTest {
  @get:Rule val folder = TemporaryFolder()

  private fun ocr(row: String, asset: String, text: String, visible: Boolean = true, number: Int) = line(
    "AssetOcrV1",
    data(
      "id" to id(row), "assetId" to id(asset), "x1" to .1, "y1" to .2, "x2" to .5, "y2" to .25, "x3" to .48, "y3" to .35, "x4" to .08,
      "y4" to .3, "boxScore" to .9, "textScore" to .8, "text" to text, "isVisible" to visible,
    ),
    "AssetOcrV1|$number",
  )

  @Test
  fun `the lines a sync stores are what the viewer is given, the hidden ones and a locked photo's left out`() = runBlocking {
    SyncServerModel().start().use { server ->
      server.syncRequestTypes = SyncRequest.entries.map { it.name }
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!).use { rig ->
        withTimeout(LONGEST) {
          val locked = line("AssetV2", asset("secret", "viewer", "visibility" to "locked"), "AssetV2|2")
          server.streams = SyncServerModel.Script(
            listOf(
              lines(
                assetLine("menu", 1) + locked + ocr("dish", "menu", "Pizza", number = 1) + ocr("smudge", "menu", "~", visible = false, number = 2) +
                  ocr("pin", "secret", "1234", number = 3) + complete(),
              ),
            ),
          )
          assertEquals(SyncResult.Complete(emptySet()), rig.sync())
          val collections = CollectionRig(rig).collections
          assertEquals(listOf(PhotoText("Pizza", .1f, .2f, .5f, .25f, .48f, .35f, .08f, .3f)), collections.photoText(RemoteId.parse(id("menu"))!!).first())
          assertEquals(emptyList<PhotoText>(), collections.photoText(RemoteId.parse(id("secret"))!!).first())
        }
      }
    }
  }
}
