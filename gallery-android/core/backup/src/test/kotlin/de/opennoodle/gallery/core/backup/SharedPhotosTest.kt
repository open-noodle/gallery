package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Photos that others already share with the user are left out where the user chose so (#1455), through a real sync, plan and
 * uploader. Which photos those are is SharedBackupTest's.
 */
class SharedPhotosTest : BackupTest() {
  private val stream get() = me.sync
  private val at = "2024-01-01T12:00:00.000Z"

  private fun partner(inTimeline: Boolean = true) =
    stream.put("PartnerV1", data("sharedById" to id("ben"), "sharedWithId" to me.id, "inTimeline" to inTimeline), "sharedById", "sharedWithId")

  private fun member(shown: Boolean) = stream.put(
    "SharedSpaceMemberV1", data("spaceId" to id("space"), "userId" to me.id, "role" to "viewer", "joinedAt" to at, "showInTimeline" to shown), "spaceId", "userId",
  )

  /** Ben's photo with the bytes [content], as the stream [type] brings it. */
  private fun bens(content: String, type: String = "PartnerAssetV2", trashed: Boolean = false) = stream.put(
    type,
    data(
      "id" to id("ben's $content"), "checksum" to Base64.getEncoder().encodeToString(Cloud.bytes(Cloud.hex(content.encodeToByteArray()))),
      "originalFileName" to "$content.jpg", "type" to "IMAGE", "visibility" to "timeline", "ownerId" to id("ben"), "isFavorite" to false, "isEdited" to false,
      "createdAt" to at, "deletedAt" to if (trashed) at else null, "fileCreatedAt" to at, "fileModifiedAt" to at, "localDateTime" to at,
      "duration" to null, "height" to 3, "width" to 4, "libraryId" to null, "livePhotoVideoId" to null, "stackId" to null, "thumbhash" to null,
    ),
  )

  private fun inSpace(content: String) {
    stream.put(
      "SharedSpaceV1",
      data(
        "id" to id("space"), "name" to "space", "description" to null, "color" to null, "createdById" to id("ben"), "thumbnailAssetId" to null,
        "thumbnailCropY" to null, "faceRecognitionEnabled" to true, "petsEnabled" to true, "lastActivityAt" to null, "createdAt" to at, "updatedAt" to at,
      ),
    )
    member(shown = true)
    bens(content, "SharedSpaceAssetCreateV1")
    stream.put("SharedSpaceToAssetV1", data("spaceId" to id("space"), "assetId" to id("ben's $content")), "spaceId", "assetId")
  }

  private suspend fun App.skip(on: Boolean = true) = engine.skipShared(account, on)

  private suspend fun App.standing() = totals().run { listOf(total, backedUp, confirming, waiting, shared) }

  @Test
  fun `off, which it is until the user says so, a shared photo is backed up`() = app {
    phone.add("a.jpg", content = "a")
    partner()
    bens("a")
    setUp(me)
    assertEquals(false, engine.skipsShared(account).first())
    assertDone(1, backUp())
    assertEquals(listOf("a.jpg"), names())
  }

  @Test
  fun `what a partner or a space shares is not sent, is listed, and is no part of what is backed up`() = app {
    for (name in listOf("partner's", "space's", "mine")) phone.add("$name.jpg", content = name)
    partner()
    bens("partner's")
    inSpace("space's")
    setUp(me)
    skip()
    assertDone(1, backUp())
    assertEquals(listOf("mine.jpg"), names())
    syncs()
    assertEquals(listOf(1, 1, 0, 0, 2), standing())
    assertEquals(setOf("partner's.jpg", "space's.jpg"), lists().getValue(BackupGroup.Shared).toSet())
    assertEquals(1, uploads().size)
  }

  /** Nobody has to do anything: the next run after the sync that says so has it. */
  @Test
  fun `the phone sends its own once it is shared no more`() {
    val ends = mapOf<String, () -> Unit>(
      "partner's" to { partner(inTimeline = false) }, "trashed" to { bens("trashed", trashed = true) }, "space's" to { member(shown = false) },
      "taken out" to {
        stream.remove("SharedSpaceToAssetDeleteV1", data("spaceId" to id("space"), "assetId" to id("ben's taken out"))) { type, row ->
          type == "SharedSpaceToAssetV1" && row.getValue("assetId").jsonPrimitive.content == id("ben's taken out")
        }
      },
    )
    app {
      for (name in ends.keys) phone.add("$name.jpg", content = name)
      partner()
      for (name in listOf("partner's", "trashed")) bens(name)
      for (name in listOf("space's", "taken out")) inSpace(name)
      setUp(me)
      skip()
      assertDone(0, backUp())
      assertEquals(4, totals().shared)
      // Ben's timeline first: for as long as the user sees that, what he takes out of the space still shows.
      for (name in listOf("trashed", "partner's", "taken out", "space's")) {
        ends.getValue(name)()
        syncs()
        assertEquals("$name is no longer shared", 1, totals().waiting)
        assertDone(1, run())
        assertEquals("$name.jpg", names().last())
      }
      syncs()
      assertEquals(listOf(4, 4, 0, 0, 0), standing())
    }
  }

  @Test
  fun `turned off again everything goes`() = app {
    phone.add("a.jpg", content = "a")
    partner()
    bens("a")
    setUp(me)
    skip()
    assertDone(0, backUp())
    skip(false)
    assertDone(1, run())
  }

  @Test
  fun `turned on it stops what is on its way, and what waits behind it`() = app {
    for (name in listOf("a", "b")) phone.add("$name.jpg", content = name)
    partner()
    for (name in listOf("a", "b")) bens(name)
    setUp(me)
    val ended = CountDownLatch(1)
    val waitedInVain = AtomicBoolean()
    onUploads {
      runBlocking { skip() }
      // The answer comes once the app hung up, which ends the run.
      if (!ended.awaitLong()) waitedInVain.set(true)
      MockResponse(500)
    }
    val result = backUp()
    ended.countDown()
    assertFalse(waitedInVain.get())
    assertEquals(0, result.uploaded)
    assertEquals(emptyList<String>(), names())
    assertEquals(listOf(0, 0, 0, 0, 2), standing())
    assertEquals(setOf(BackupGroup.Shared), lists().keys)
  }

  /** What was asked for by hand becomes the user's own copy, and is counted once: as theirs, also before a sync brings it. */
  @Test
  fun `an upload the user asks for goes all the same`() = app {
    val files = listOf("a", "b").map { phone.add("$it.jpg", content = it) }
    partner()
    for (name in listOf("a", "b")) bens(name)
    setUp(me)
    skip()
    assertDone(0, backUp())
    engine.request(listOf(key(files[0])))
    cloud.before = { if (it.url.encodedPath == "/api/sync/stream") Cloud.error(500, "x") else null }
    assertDone(1, run())
    assertEquals(listOf("a.jpg"), names())
    assertEquals(listOf(1, 0, 1, 0, 1), standing())
    assertEquals(mapOf(BackupGroup.Confirming to listOf("a.jpg"), BackupGroup.Shared to listOf("b.jpg")), lists())
    cloud.before = { null }
    syncs()
    assertEquals(listOf(1, 1, 0, 0, 1), standing())
  }

  /** The page says of it that it goes, for as long as it will: also when it was left meanwhile, and not once it was refused. */
  @Test
  fun `the list says which were asked for`() = app {
    val files = listOf("a", "b").map { phone.add("$it.jpg", content = it) }
    partner()
    for (name in listOf("a", "b")) bens(name)
    setUp(me)
    skip()
    assertDone(0, backUp())
    suspend fun reasons() = engine.photos(BackupGroup.Shared, null, 10).photos.associate { it.item.name to it.reason }
    assertEquals(mapOf("a.jpg" to null, "b.jpg" to null), reasons())
    engine.request(listOf(key(files[0])))
    assertEquals(mapOf("a.jpg" to PhotoReason.Next, "b.jpg" to null), reasons())
    onUploads { MockResponse(413) }
    run()
    assertEquals(mapOf("a.jpg" to null, "b.jpg" to null), reasons())
  }

  @Test
  fun `checking every photo does not call it missing`() = app {
    phone.add("a.jpg", content = "a")
    phone.add("mine.jpg", content = "mine")
    partner()
    bens("a")
    setUp(me)
    skip()
    assertDone(1, backUp())
    val result = (engine.verify() as VerifyOutcome.Checked).result
    assertEquals(mapOf(VerifyGroup.BackedUp to 1, VerifyGroup.Shared to 1), result.counts)
    assertEquals(false, result.resynced)
  }

  /** Deleted on the server and shared by somebody else at once: it neither waits nor is held, and no count goes below zero. */
  @Test
  fun `the user's own copy was deleted for good and another one is shared`() = app {
    phone.add("a.jpg", content = "a")
    setUp(me)
    assertDone(1, backUp())
    syncs()
    cloud.delete(cloud.of(me).single())
    syncs()
    assertEquals(1, totals().heldForAnswer)
    partner()
    bens("a")
    syncs()
    skip()
    val totals = totals()
    assertEquals(listOf(0, 0, 0, 0, 1), standing())
    assertEquals(0 to 1, totals.heldForAnswer to totals.deletedOnServer)
    assertEquals(setOf(BackupGroup.Shared), lists().keys)
    assertDone(0, run())
  }

  @Test
  fun `what the user left out or what failed is not counted twice`() = app {
    val files = listOf("left", "failed", "kept").associateWith { phone.add("$it.jpg", content = it) }
    setUp(me)
    onUploads { MockResponse(413) }
    backUp()
    engine.leaveOut(engine.items(listOf(key(files.getValue("left")))))
    engine.keepOnDevice(listOf(key(files.getValue("kept"))))
    assertEquals(setOf(BackupGroup.LeftOut, BackupGroup.KeptOff, BackupGroup.Failed), lists().keys)
    partner()
    for (name in files.keys) bens(name)
    syncs()
    skip()
    assertEquals(listOf(0, 0, 0, 0, 3), standing())
    assertEquals(setOf(BackupGroup.Shared), lists().keys)
    skip(false)
    assertEquals(setOf(BackupGroup.LeftOut, BackupGroup.KeptOff, BackupGroup.Failed), lists().keys)
  }
}
