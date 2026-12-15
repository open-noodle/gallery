package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.heldTypes
import de.opennoodle.gallery.core.db.isComplete
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.lines
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Each entity type in turn cannot be read, with and without a reset: what it could have brought is not known to be gone. */
class SyncHeldTest {
  @get:Rule val folder = TemporaryFolder()
  @get:Rule val seedFolder = TemporaryFolder()

  private val control = setOf(SyncEntity.SyncAckV1, SyncEntity.SyncResetV1, SyncEntity.SyncCompleteV1)
  private val names = Names()

  /**
   * The people of spaces, which the recordings of fixtures/sync do not have: the Flutter app that records them leaves these types
   * alone (specs/2026-12-04-space-people-sync-design.md).
   */
  private val spacePeople = listOf(
    "SharedSpacePersonV1" to """{"id":"space-person-1","spaceId":"space-1","name":"Zoë","birthDate":"1990-07-21","isHidden":false,"type":"person","identityId":"identity-1","representativeFaceId":"face-s1","faceCount":2,"assetCount":2,"createdAt":"2026-07-01T17:11:03.809Z","updatedAt":"2026-07-04T00:24:20.922Z"}""",
    "SharedSpacePersonBackfillV1" to """{"id":"space-person-2","spaceId":"space-1","name":"","birthDate":null,"isHidden":true,"type":"pet","identityId":null,"representativeFaceId":null,"faceCount":1,"assetCount":1,"createdAt":"2026-07-01T17:11:03.809Z","updatedAt":"2026-07-04T00:24:20.922Z"}""",
    "SharedSpaceAssetFaceCreateV1" to face("face-s1"),
    "SharedSpaceAssetFaceUpdateV1" to face("face-s2"),
    "SharedSpaceAssetFaceBackfillV1" to face("face-s3"),
    "SharedSpacePersonFaceV1" to """{"spaceId":"space-1","personId":"space-person-1","assetFaceId":"face-s1"}""",
    "SharedSpacePersonFaceBackfillV1" to """{"spaceId":"space-1","personId":"space-person-2","assetFaceId":"face-s3"}""",
    "SharedSpacePersonAliasV1" to """{"personId":"space-person-1","userId":"user-1","alias":"Mum"}""",
    "FaceIdentityFavoriteV1" to """{"identityId":"identity-1"}""",
    "PersonIdentityV1" to """{"personId":"person-1","identityId":"identity-1"}""",
  ).withIndex().joinToString("") { (i, line) -> """{"type":"${line.first}","data":${line.second},"ack":"${line.first}|${800 + i}"}""" + "\n" }

  private fun face(id: String) = """{"id":"$id","assetId":"asset-1","personId":null,"imageWidth":4032,"imageHeight":3024,"boundingBoxX1":1,"boundingBoxY1":2,"boundingBoxX2":3,"boundingBoxY2":4,"sourceType":"machine-learning","deletedAt":null,"isVisible":true}"""

  /** One line of every type there is, which leaves a row in every table (fixtures/sync). */
  private val everything = names.translate(
    File(System.getProperty("gallery.fixtures"), "sync/fresh_sync_basics/sync-1-stream-1.ndjson").readText() +
      File(System.getProperty("gallery.fixtures"), "sync/every_entity_type/sync-1-stream-1.ndjson").readText() + spacePeople,
  ).lines().filter { it.isNotEmpty() && "\"SyncCompleteV1\"" !in it && "DeleteV1\"" !in it }.joinToString("\n", postfix = "\n")


  private fun unreadable(type: String) = line(type, data(), "$type|900")

  private class Scene(val server: SyncServerModel, val rig: Rig) {
    lateinit var script: SyncServerModel.Script

    suspend fun sync(vararg bodies: String): SyncResult {
      script = SyncServerModel.Script(bodies.map(::lines))
      server.streams = script
      return rig.sync()
    }

    suspend fun counts(): Map<RemoteTable, Long> = rig.db.read { RemoteTable.entries.associateWith { long("SELECT count(*) FROM ${it.table}") } }

    suspend fun stale(): Map<RemoteTable, Long> = rig.db.read { RemoteTable.entries.associateWith { long("SELECT count(*) FROM ${it.table} WHERE mark < (SELECT mark FROM sync_state)") } }

    suspend fun isResetting() = rig.db.read { long("SELECT resetting FROM sync_state") } == 1L

    suspend fun planned() = rig.db.read { isComplete(rig.session) }

    val acks get() = script.asked.flatMap { it.acks }
  }

  private fun scene(block: suspend Scene.() -> Unit) = runBlocking {
    folder.delete()
    folder.create()
    SyncServerModel(names.id("user-1")).start().use { server ->
      server.syncRequestTypes = SyncRequest.entries.map { it.name }
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, steps = 5).use { Scene(server, it).block() }
    }
  }

  /**
   * [block] for each of [types], each on a database that has synced [everything] once. That database is made once and copied, and
   * one server answers all of them: a sync of everything and a migrated database for each of about 130 types took most of the time.
   */
  private fun <T> afterEverything(types: Collection<T>, block: suspend Scene.(T) -> Unit) = runBlocking {
    SyncServerModel(names.id("user-1")).start().use { server ->
      server.syncRequestTypes = SyncRequest.entries.map { it.name }
      val user = RemoteId.parse(server.userId)!!
      val seed = seedFolder.newFolder("seed")
      val stored = Rig(seed, server.address, user, steps = 5).use { rig ->
        Scene(server, rig).sync(everything + complete())
        rig.stored
      }
      for (type in types) {
        folder.delete()
        folder.create()
        seed.listFiles { file -> file.name.startsWith("core.sqlite") }!!.forEach { it.copyTo(File(folder.root, it.name)) }
        Rig(folder.root, server.address, user, stored = stored, steps = 5).use { Scene(server, it).block(type) }
      }
    }
  }

  private val reset = line("SyncResetV1", data(), "SyncResetV1|0")

  /** Which of my photos the server has, with which bytes, in the trash or not. Nothing else stops the backup. */
  private val stopBackup = setOf("AssetV1", "AssetV2", "AssetDeleteV1", "SyncPendingResetV1")

  /** What each type can bring, and what hangs on that. Written here, not taken from the code. */
  private val asset = setOf(
    RemoteTable.RemoteAsset, RemoteTable.RemoteExif, RemoteTable.RemoteAssetCloudId, RemoteTable.AssetEdit, RemoteTable.AssetOcr,
    RemoteTable.AssetFace, RemoteTable.Stack, RemoteTable.RemoteAlbumAsset, RemoteTable.MemoryAsset, RemoteTable.SharedSpaceAsset,
    RemoteTable.SharedSpaceAlbumAsset,
  )

  private fun expectedToStay(type: SyncEntity): Set<RemoteTable> {
    val name = type.name
    return when {
      "Delete" in name || name in setOf("AssetFavoriteV1", "SyncPendingResetV1") -> emptySet()
      "Exif" in name -> setOf(RemoteTable.RemoteExif)
      name.startsWith("AuthUser") -> setOf(RemoteTable.AuthUser)
      name == "UserV1" -> setOf(RemoteTable.User)
      name == "PartnerV1" -> setOf(RemoteTable.Partner)
      "Stack" in name -> setOf(RemoteTable.Stack)
      name == "AssetEditV1" -> setOf(RemoteTable.AssetEdit)
      name == "AssetMetadataV1" -> setOf(RemoteTable.RemoteAssetCloudId)
      name == "AssetOcrV1" -> setOf(RemoteTable.AssetOcr)
      name.startsWith("AssetFace") || name.startsWith("SharedSpaceAssetFace") -> setOf(RemoteTable.AssetFace)
      name in setOf("SharedSpacePersonV1", "SharedSpacePersonBackfillV1") ->
        setOf(RemoteTable.SharedSpacePerson, RemoteTable.SharedSpacePersonFace, RemoteTable.SharedSpacePersonAlias)
      name.startsWith("SharedSpacePersonFace") -> setOf(RemoteTable.SharedSpacePersonFace)
      name.startsWith("SharedSpacePersonAlias") -> setOf(RemoteTable.SharedSpacePersonAlias)
      name == "FaceIdentityFavoriteV1" -> setOf(RemoteTable.FaceIdentityFavorite)
      name == "PersonIdentityV1" -> setOf(RemoteTable.PersonIdentity)
      name.startsWith("SharedSpaceAlbumToAsset") -> setOf(RemoteTable.SharedSpaceAlbumAsset)
      name.startsWith("SharedSpaceToAsset") -> setOf(RemoteTable.SharedSpaceAsset)
      name.startsWith("AlbumToAsset") -> setOf(RemoteTable.RemoteAlbumAsset)
      name.startsWith("MemoryToAsset") -> setOf(RemoteTable.MemoryAsset)
      name.startsWith("SharedSpaceAlbumAsset") || name.startsWith("SharedSpaceAsset") || name.startsWith("LibraryAsset") ||
        name.startsWith("AlbumAsset") || name.startsWith("PartnerAsset") || name in setOf("AssetV1", "AssetV2") -> asset
      name.startsWith("AlbumUser") -> setOf(RemoteTable.RemoteAlbumUser)
      name in setOf("AlbumV1", "AlbumV2", "AlbumV3") -> setOf(RemoteTable.RemoteAlbum, RemoteTable.RemoteAlbumAsset, RemoteTable.RemoteAlbumUser)
      name in setOf("MemoryV1", "MemoryV2") -> setOf(RemoteTable.Memory, RemoteTable.MemoryAsset)
      name == "PersonV1" -> setOf(RemoteTable.Person)
      name == "UserMetadataV1" -> setOf(RemoteTable.UserMetadata)
      name == "LibraryV1" -> setOf(RemoteTable.Library, RemoteTable.SharedSpaceLibrary)
      name.startsWith("SharedSpaceLibrary") -> setOf(RemoteTable.SharedSpaceLibrary)
      name.startsWith("SharedSpaceMember") -> setOf(RemoteTable.SharedSpaceMember)
      name.startsWith("SharedSpaceAlbumLink") -> setOf(RemoteTable.SharedSpaceAlbumLink)
      name.startsWith("SharedSpaceAlbumFolder") -> setOf(RemoteTable.SharedSpaceAlbumFolder)
      name.startsWith("SharedSpaceAlbumHidden") -> setOf(RemoteTable.SharedSpaceAlbumHidden)
      name in setOf("SharedSpaceAlbumV1", "SharedSpaceAlbumBackfillV1") ->
        setOf(RemoteTable.SharedSpaceAlbum, RemoteTable.SharedSpaceAlbumAsset, RemoteTable.SharedSpaceAlbumLink, RemoteTable.SharedSpaceAlbumHidden)
      name == "SharedSpaceV1" -> setOf(
        RemoteTable.SharedSpace, RemoteTable.SharedSpaceMember, RemoteTable.SharedSpaceAsset, RemoteTable.SharedSpaceLibrary,
        RemoteTable.SharedSpaceAlbumLink, RemoteTable.SharedSpaceAlbumFolder, RemoteTable.SharedSpaceAlbumHidden,
        RemoteTable.SharedSpacePerson, RemoteTable.SharedSpacePersonFace,
      )
      else -> error("what may $name bring?")
    }
  }

  @Test
  fun `what the recording leaves is a row in every table`() = scene {
    sync(everything + complete())
    assertEquals(emptyMap<RemoteTable, Long>(), counts().filterValues { it == 0L })
  }

  @Test
  fun `in a resync, what a held type could have brought stays, stale, and everything else that is gone goes`() {
    afterEverything(SyncEntity.entries - control) { type ->
      run {
        val before = counts()
        // Nothing comes back, but one line that cannot be read.
        assertEquals("$type", SyncResult.Complete(setOf(type.name)), sync(reset, unreadable(type.name) + complete()))
        val stay = expectedToStay(type)
        assertEquals("$type held", before.filterKeys { it in stay }, counts().filterValues { it > 0 })
        assertEquals("$type held: stale", counts(), stale())
        assertEquals("$type held: not finished", stay.isNotEmpty(), isResetting())
        assertEquals("$type held: backup", type.name !in stopBackup, planned())
        assertEquals("$type held: known", mapOf(type.name to (type.name in stopBackup)), rig.db.read { heldTypes() })
        assertEquals("$type held: acknowledged", listOf("SyncResetV1|0"), acks)
        // A version, or a server, that can: what is still not there is gone.
        assertEquals(SyncResult.Complete(emptySet()), sync(complete()))
        assertEquals("$type read: gone", emptyMap<RemoteTable, Long>(), counts().filterValues { it > 0 })
        assertFalse(isResetting())
        assertTrue(planned())
        assertEquals(emptyMap<String, Boolean>(), rig.db.read { heldTypes() })
      }
    }
  }

  @Test
  fun `without a resync nothing goes, whatever is held`() {
    afterEverything(SyncEntity.entries - control) { type ->
      run {
        val before = counts()
        sync(unreadable(type.name) + complete())
        assertEquals("$type", before, counts())
        assertFalse("$type", isResetting())
        assertEquals("$type held: backup", type.name !in stopBackup, planned())
        assertEquals("$type held: acknowledged", emptyList<String>(), acks)
        sync(complete())
        assertTrue("$type read", planned())
      }
    }
  }

  @Test
  fun `a type of a later server may have brought anything`() {
    afterEverything(mapOf("FutureThingV9" to false, "AssetV3" to true, "AssetDeleteV2" to true, "AssetExifV2" to false, "SyncShiftV1" to true, "MemoryV3" to false).entries) { (type, stops) ->
      run {
        val before = counts()
        sync(reset, unreadable(type) + complete())
        assertEquals(type, before, counts())
        assertTrue(type, isResetting())
        assertEquals("$type: backup", !stops, planned())
      }
    }
  }

  @Test
  fun `two held types keep what either could have brought`() = scene {
    sync(everything + complete())
    sync(reset, unreadable("MemoryV2") + unreadable("UserV1") + complete())
    assertEquals(setOf(RemoteTable.Memory, RemoteTable.MemoryAsset, RemoteTable.User), counts().filterValues { it > 0 }.keys)
  }

  /** The list in the code is what the readers really do. */
  @Test
  fun `a type brings exactly the tables it puts rows into`() {
    val lines = everything.lines().filter { it.isNotEmpty() }.map { Json.parseToJsonElement(it).jsonObject }
    for (type in SyncEntity.entries) {
      val line = lines.firstOrNull { "${it["type"]}" == "\"$type\"" }
      val written: Set<RemoteTable> = if (line == null) emptySet() else {
        var tables = emptySet<RemoteTable>()
        scene {
          val change = type.read(Payload(line.getValue("data") as JsonObject))
          rig.db.write { write(listOf(change), Viewer(rig.session.account.userId, 0, ZoneId.of("UTC"))) }
          tables = counts().filterValues { it > 0 }.keys
        }
        tables
      }
      assertEquals("$type", written, type.brings)
      assertTrue("$type has a line", line != null || "Delete" in type.name || type in control || type == SyncEntity.SyncPendingResetV1)
    }
  }

  @Test
  fun `a stream that breaks off changes nothing about what is held`() = scene {
    sync(everything + complete())
    sync(unreadable("AssetV2") + complete())
    assertFalse(planned())
    sync(line("UserV1", data("id" to names.id("user-9")), "UserV1|5"))
    assertFalse(planned())
    assertEquals(setOf("AssetV2"), rig.db.read { heldTypes() }.keys)
  }

  // A month without an acknowledged end

  private val month = TimeUnit.DAYS.toMillis(30)

  @Test
  fun `while something is held a month away starts over once, as the server would have asked for`() = scene {
    sync(everything + complete())
    // The server's own reset, after which it has no end of a sync of ours to count from.
    sync(reset, everything + unreadable("MemoryV2") + complete())
    val marks = mutableListOf(mark())
    for (days in listOf(0, 1, 29, 31, 0, 0, 32, 0)) {
      rig.now += TimeUnit.DAYS.toMillis(days.toLong())
      sync(everything + unreadable("MemoryV2") + complete())
      marks += mark()
    }
    assertEquals(listOf(0, 0, 0, 0, 1, 0, 0, 1, 0), listOf(0) + marks.zipWithNext { a, b -> (b - a).toInt() })
  }

  @Test
  fun `a month away starts over once even when the resync breaks off again and again`() = scene {
    sync(everything + unreadable("MemoryV2") + complete())
    rig.now += month + 1
    val before = mark()
    repeat(3) { sync(everything) }
    assertEquals(before + 1, mark())
    sync(everything + unreadable("MemoryV2") + complete())
    sync(everything + unreadable("MemoryV2") + complete())
    assertEquals(before + 1, mark())
  }

  @Test
  fun `with an acknowledged end the server decides`() = scene {
    sync(everything + complete())
    rig.now += 2 * month
    val before = mark()
    sync(complete())
    assertEquals(before, mark())
  }

  private suspend fun Scene.mark() = rig.db.read { long("SELECT mark FROM sync_state") }
}
