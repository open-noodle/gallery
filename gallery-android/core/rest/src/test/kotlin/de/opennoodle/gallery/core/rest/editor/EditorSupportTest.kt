package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Who gets which tool on which server (`edit_action_test.dart`, and Gallery's colours and trims). What a server does not have is
 * never asked of it: an older Gallery stored trims as an action of `asset_edit`, which installed apps fail to decode.
 */
class EditorSupportTest {
  private val me = RemoteId(1, 1)
  private val someone = RemoteId(1, 2)

  private fun photo(
    kind: AssetKind = AssetKind.Image,
    owner: RemoteId? = me,
    name: String = "IMG_1.jpg",
    remote: Boolean = true,
    durationMs: Long? = null,
    motion: Boolean = false,
    animated: Boolean = false,
    trashed: Boolean = false,
    visibility: AssetVisibility = AssetVisibility.Timeline,
  ) = AssetDetails(
    AssetRef(RowKey(0, 1), RemoteId(9, 9).takeIf { remote }, DeviceKey("external_primary", "1", 1).takeIf { !remote }), owner, kind, name, 0, null,
    100, 100, durationMs, false, false, RemoteId(9, 8).takeIf { motion }, motion, animated, visibility, 1L.takeIf { trashed }, null, null, null,
    null, null, 0,
  )

  private fun server(version: String, declared: Set<String>? = null, gallery: Boolean = true) = ServerFacts(
    ServerVersion.parse(version), ServerFeatures(syncRequestTypes = declared, peopleStatistics = if (gallery) false else null),
  )

  private val stock = server("3.4.2", gallery = false)
  private val oldStock = server("2.5.9", gallery = false)
  private val oldGallery = server("5.2.0")
  private val gallery = server("5.11.1", declared = setOf("AssetsV1", "AssetEditsV1", "SharedSpacesV1"))

  @Test
  fun `each server has the tools it has, and an unknown one has none`() {
    assertEquals(EditorServer(transforms = true), EditorServer.of(stock))
    assertEquals(EditorServer.None, EditorServer.of(oldStock))
    assertEquals(EditorServer(transforms = true), EditorServer.of(oldGallery))
    assertEquals(EditorServer(transforms = true, adjust = true, trim = true), EditorServer.of(gallery))
    assertEquals(EditorServer.None, EditorServer.of(ServerFacts()))
    assertEquals(EditorServer.None, EditorServer.of(ServerFacts(ServerVersion(5, 11, 1))))
    // The release candidates of 5.11.1 come before it, and may still have trims in asset_edit.
    assertEquals(EditorServer(transforms = true), EditorServer.of(server("5.11.1-rc.2")))
    // A declaration decides over the version.
    assertEquals(EditorServer(trim = true), EditorServer.of(server("5.12.0", declared = setOf("AssetsV1"))))
    // A stock Immich numbered like a Gallery is still stock: Gallery's endpoints are not there.
    assertEquals(EditorServer(transforms = true), EditorServer.of(ServerFacts(ServerVersion(6, 0, 0), ServerFeatures(realtimeTranscoding = true))))
  }

  @Test
  fun `a copy is offered where the server says it makes them, of a still photo alone`() {
    val features = gallery.features!!.copy(editCopy = true)
    val server = EditorServer.of(gallery.copy(features = features))
    assertEquals(EditorServer(transforms = true, adjust = true, trim = true, copies = true), server)
    assertEquals(EditTools(transforms = true, adjust = true, copies = true), EditTools.of(photo(), me, server))
    assertEquals(EditTools(trim = true), EditTools.of(photo(AssetKind.Video, durationMs = 4_000), me, server))
    assertEquals("one that says it does not", false, EditorServer.of(gallery.copy(features = features.copy(editCopy = false))).copies)
  }

  @Test
  fun `a single owned still is edited`() {
    assertEquals(EditTools(transforms = true), EditTools.of(photo(), me, EditorServer.of(stock)))
    assertEquals(EditTools(transforms = true, adjust = true), EditTools.of(photo(), me, EditorServer.of(gallery)))
  }

  @Test
  fun `nothing where the server predates edits, or the photo is someone else's, or not on the server`() {
    assertNull(EditTools.of(photo(), me, EditorServer.of(oldStock)))
    assertNull(EditTools.of(photo(owner = someone), me, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(), null, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(remote = false, owner = null), me, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(trashed = true), me, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(visibility = AssetVisibility.Locked), me, EditorServer.of(gallery)))
  }

  @Test
  fun `what the server refuses to edit is not offered`() {
    for (refused in listOf(photo(motion = true), photo(animated = true), photo(name = "a.GIF"), photo(name = "b.svg"), photo(name = "c.insp"))) {
      assertNull(EditTools.of(refused, me, EditorServer.of(gallery)))
    }
    assertEquals(EditTools(transforms = true, adjust = true), EditTools.of(photo(name = "archive.tar.jpg"), me, EditorServer.of(gallery)))
  }

  @Test
  fun `a video is trimmed on a Gallery that keeps trims apart, from two seconds on`() {
    assertNull(EditTools.of(photo(AssetKind.Video, durationMs = 4_000), me, EditorServer.of(stock)))
    assertNull(EditTools.of(photo(AssetKind.Video, durationMs = 4_000), me, EditorServer.of(oldGallery)))
    assertEquals(EditTools(trim = true), EditTools.of(photo(AssetKind.Video, durationMs = 4_000), me, EditorServer.of(gallery)))
    assertEquals(EditTools(trim = true), EditTools.of(photo(AssetKind.Video, durationMs = 2_000), me, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(AssetKind.Video, durationMs = 1_999), me, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(AssetKind.Video, durationMs = null), me, EditorServer.of(gallery)))
    assertNull(EditTools.of(photo(AssetKind.Video, durationMs = 4_000, owner = someone), me, EditorServer.of(gallery)))
  }
}
