package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.db.isComplete
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.json
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.line
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.lines
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class SyncEngineTest {
  @get:Rule val folder = TemporaryFolder()

  private class World(val server: SyncServerModel, val rig: Rig) {
    val model get() = server.streams as SyncServerModel.Model

    suspend fun names() = (rig.tables()["remote_asset"] as? JsonArray).orEmpty().map { it.jsonObject.getValue("name").jsonPrimitive.content.removeSuffix(".jpg") }.sorted()

    suspend fun count(table: String) = (rig.tables()[table] as? JsonArray)?.size ?: 0

    suspend fun isComplete() = rig.db.read { isComplete(rig.session) }

    fun script(vararg bodies: String) = SyncServerModel.Script(bodies.map(::lines)).also { server.streams = it }

    suspend fun fails(): Throwable = try {
      fail("${rig.sync()} instead of a failure")
      error("")
    } catch (e: Exception) {
      e
    }
  }

  private fun world(faults: Faults = Faults { }, block: suspend World.() -> Unit) = runBlocking {
    SyncServerModel().start().use { server ->
      server.syncRequestTypes = SyncRequest.entries.map { it.name }
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, faults = faults).use { rig ->
        withTimeout(LONGEST) { World(server, rig).block() }
      }
    }
  }

  // Write, then acknowledge

  @Test
  fun `what is acknowledged is in the database, and nothing after it is`() = world {
    val seen = mutableListOf<Pair<String, List<String>>>()
    server.beforeAck = { acks -> runBlocking { seen += acks.single() to names() }.let { null } }
    script(assetLine("a", 1) + assetLine("b", 2) + assetLine("p", 1, "PartnerAssetV2") + assetLine("c", 3) + complete())
    assertEquals(SyncResult.Complete(emptySet()), rig.sync())
    assertEquals(
      listOf(
        "AssetV2|2" to listOf("a", "b"), "PartnerAssetV2|1" to listOf("a", "b", "p"), "AssetV2|3" to listOf("a", "b", "c", "p"),
        "SyncCompleteV1|999" to listOf("a", "b", "c", "p"),
      ),
      seen,
    )
  }

  @Test
  fun `a run the database refuses is not acknowledged, and nothing after it is written`() = world(
    { step -> if (step == "writing PartnerAssetV2") throw IllegalStateException("disk full") },
  ) {
    val script = script(assetLine("a", 1) + assetLine("p", 1, "PartnerAssetV2") + assetLine("c", 3) + complete())
    assertEquals("disk full", fails().message)
    assertEquals(listOf("AssetV2|1"), script.asked.single().acks.toList())
    assertEquals(listOf("a"), names())
    assertFalse(isComplete())
  }

  @Test
  fun `an acknowledgement the server does not take ends the stream there`() = world {
    server.beforeAck = { acks -> if (acks.single().startsWith("PartnerAssetV2")) json(data(), 500) else null }
    val script = script(assetLine("a", 1) + assetLine("p", 1, "PartnerAssetV2") + assetLine("c", 3) + complete())
    assertEquals(AppError.Unreachable, (fails() as AppException).error)
    assertEquals(listOf("AssetV2|1"), script.asked.single().acks.toList())
    assertEquals(listOf("a", "p"), names())
  }

  @Test
  fun `the same lines again change nothing`() = world {
    val body = assetLine("a", 1) + line("AssetExifV1", exif("a"), "AssetExifV1|1") + line("AssetDeleteV1", data("assetId" to id("x")), "AssetDeleteV1|1") + complete()
    script(body, body)
    rig.sync()
    val before = rig.tables()
    rig.sync()
    assertEquals(before, rig.tables())
  }

  @Test
  fun `a sync that brings nothing wakes no screen`() = world {
    model.put("AssetV2", asset("a"))
    rig.sync()
    rig.sync()
    val version = rig.db.version.value
    rig.sync()
    val changes = rig.db.changesSince(version)
    assertEquals(emptySet<String>(), changes.tables!! - "sync_ack" - "sync_state")
  }

  // AI stars

  @Test
  fun `a star comes and goes with the asset, for every way it is shared, and a server that does not say leaves it`() = world {
    suspend fun starred() = rig.db.read { query("SELECT name FROM remote_asset WHERE is_ai_starred = 1") { it.text(0).removeSuffix(".jpg") } }.sorted()
    for (types in listOf("AssetV2" to "mine", "PartnerAssetV2" to "theirs", "SharedSpaceAssetCreateV1" to "shared")) {
      val (type, name) = types
      fun line(star: Boolean?) = line(type, if (star == null) asset(name) else asset(name, more = arrayOf("isAiStarred" to star)), "$type|1") + complete()
      script(line(true), line(null), line(false))
      rig.sync()
      assertEquals(type, listOf(name), starred())
      rig.sync()
      assertEquals("$type, an older server", listOf(name), starred())
      rig.sync()
      assertEquals("$type, cleared", emptyList<String>(), starred())
    }
  }

  // Complete or not

  @Test
  fun `a stream that just ends is no success, removes nothing and proves nothing`() = world {
    val script = script(assetLine("a", 1) + line("AssetV2", asset("theirs", "peer"), "AssetV2|2"))
    assertEquals(SyncResult.Incomplete, rig.sync())
    assertEquals(listOf("AssetV2|2"), script.asked.single().acks.toList())
    assertEquals(listOf("a", "theirs"), names())
    assertFalse(isComplete())
  }

  @Test
  fun `a complete stream removes what no path reaches`() = world {
    script(assetLine("a", 1) + line("AssetV2", asset("theirs", "peer"), "AssetV2|2") + complete())
    rig.sync()
    assertEquals(listOf("a"), names())
    assertTrue(isComplete())
  }

  /** Larger than a step of the engine. */
  @Test
  fun `pruning goes on until it is done`() = world {
    script((1..10).joinToString("") { line("AssetV2", asset("theirs $it", "peer"), "AssetV2|$it") } + complete())
    rig.sync()
    assertEquals(emptyList<String>(), names())
  }

  // What cannot be read

  @Test
  fun `a type of a later server leaves its rows on the server and takes nothing away`() = world {
    val script = script(
      line("FutureThingV9", JsonObject(emptyMap()), "FutureThingV9|1") + assetLine("a", 1) + line("AssetV2", asset("by a path we cannot read", "peer"), "AssetV2|2") + complete(),
    )
    assertEquals(SyncResult.Complete(setOf("FutureThingV9")), rig.sync())
    assertEquals(listOf("AssetV2|2"), script.asked.single().acks.toList())
    assertEquals(listOf("a", "by a path we cannot read"), names())
    assertTrue("what is here counts", isComplete())
  }

  @Test
  fun `an unreadable line is asked for again, and everything after it shows`() = world {
    model.put("AssetV2", asset("a"))
    model.put("AssetV2", JsonObject(asset("bad") - "ownerId"))
    model.put("AssetV2", asset("c"))
    assertEquals(SyncResult.Complete(setOf("AssetV2")), rig.sync())
    assertEquals(listOf("a", "c"), names())
    assertEquals(1, model.checkpoints["AssetV2"])
    assertEquals(null, model.checkpoints["SyncCompleteV1"])
    // The server of a version that sends it right.
    model.put("AssetV2", asset("bad"))
    assertEquals(SyncResult.Complete(emptySet()), rig.sync())
    assertEquals(listOf("a", "bad", "c"), names())
  }

  // Reset

  private fun World.mine(vararg names: String) = names.forEach { model.put("AssetV2", asset(it)) }

  @Test
  fun `a reset shows the old until the new is complete, then only the new`() = world {
    mine("kept", "gone")
    model.put("AssetExifV1", exif("gone"), "assetId")
    model.put("SharedSpaceMemberV1", data("spaceId" to id("s"), "userId" to server.userId, "role" to "viewer"), "spaceId", "userId")
    rig.sync()
    model.remove("AssetDeleteV1", data("assetId" to id("gone"))) { type, data -> type.startsWith("Asset") && id("gone") in "$data" }
    model.remove("X", data()) { type, _ -> type == "SharedSpaceMemberV1" }
    // A month later the server has forgotten what it deleted.
    model.forgetDeletions()
    model.pendingReset = true
    mine("new")
    val visible = mutableListOf<List<String>>()
    server.beforeAck = { runBlocking { visible += names() }.let { null } }
    assertEquals(SyncResult.Complete(emptySet()), rig.sync())
    assertEquals(listOf("gone", "kept"), visible.first())
    assertEquals(listOf("gone", "kept", "new"), visible[visible.size - 2])
    assertEquals(listOf("kept", "new"), names())
    assertEquals(0, count("remote_exif"))
    assertEquals(0, count("shared_space_member"))
    assertEquals("one for the reset, one for everything", 3, model.streamed.size)
  }

  @Test
  fun `a resync that stops half way goes on where it stopped, and only then removes`() = world {
    mine("a", "b", "gone")
    rig.sync()
    model.remove("X", data()) { _, data -> id("gone") in "$data" }
    model.forgetDeletions()
    model.pendingReset = true
    // The stream breaks before its end.
    model.transmit = { body -> lines(body.lines().filter { "SyncCompleteV1" !in it }.joinToString("\n")) }
    assertEquals(SyncResult.Incomplete, rig.sync())
    assertEquals(listOf("a", "b", "gone"), names())
    assertFalse(isComplete())
    model.transmit = ::lines
    rig.sync()
    assertEquals(listOf("a", "b"), names())
    assertTrue(isComplete())
  }

  @Test
  fun `a server that asks for a reset again and again is not asked for ever`() = world {
    val reset = line("SyncResetV1", data(), "SyncResetV1|0")
    val script = script(reset, reset, reset)
    assertTrue(((fails() as AppException).error) is AppError.Bug)
    assertEquals(2, script.asked.size)
    assertFalse(isComplete())
  }

  @Test
  fun `a full resync of our own keeps what is here`() = world {
    mine("a")
    rig.sync()
    model.remove("X", data()) { _, data -> id("a") in "$data" }
    model.forgetDeletions()
    mine("b")
    rig.engine.forget(rig.session)
    assertEquals(listOf("a"), names())
    assertFalse(isComplete())
    rig.sync()
    assertEquals(listOf("b"), names())
  }

  // Whose rows, whose checkpoints

  @Test
  fun `the first stream of a session asks the server to start over, later ones do not`() = world {
    val script = script(assetLine("a", 1) + complete(), complete(), complete())
    rig.sync()
    rig.sync()
    assertEquals(listOf(true, false), script.asked.map { it.reset })
  }

  /** The server's checkpoints are of rows this file never had: without a reset only changes would come. */
  @Test
  fun `a database that was lost starts over`() {
    runBlocking {
      SyncServerModel().start().use { server ->
        server.syncRequestTypes = SyncRequest.entries.map { it.name }
        val model = server.streams as SyncServerModel.Model
        model.put("AssetV2", asset("a"))
        val stored = Rig(folder.root, server.address, RemoteId.parse(server.userId)!!).use { it.sync(); it.stored }
        folder.delete()
        folder.create()
        Rig(folder.root, server.address, RemoteId.parse(server.userId)!!, stored).use { rig ->
          rig.sync()
          assertEquals(listOf("a"), World(server, rig).names())
        }
      }
    }
  }

  @Test
  fun `the same user signed in again keeps what is here and drops what is gone`() = world {
    mine("kept", "gone")
    rig.sync()
    rig.sessions.signIn(rig.session.account, rig.sessions.secret!!)
    model.remove("X", data()) { _, data -> id("gone") in "$data" }
    model.forgetDeletions()
    model.checkpoints.clear()
    val again = (rig.sessions.state.value as de.opennoodle.gallery.core.model.SessionState.Active).session
    assertEquals(listOf("gone", "kept"), names())
    val server = SyncServer(rig.connection, again, { _, _ -> })
    rig.engine.sync(again, server, SyncServer.facts(server.version(), server.features())!!)
    assertEquals(listOf("kept"), names())
    assertTrue(rig.db.read { isComplete(again) })
  }

  @Test
  fun `another user sees nothing of the last one's`() = world {
    mine("secret")
    rig.sync()
    val other = rig.signIn(RemoteId.parse(id("other"))!!, server.address)
    assertEquals(SessionEnd.Replaced, rig.ended.single())
    assertEquals(emptyList<String>(), names())
    assertFalse(rig.db.read { isComplete(other) })
  }

  @Test
  fun `a session that ends stops its sync before anything is wiped`() {
    val reached = CompletableDeferred<Unit>()
    world({ step ->
      if (step == "written AssetV2") {
        reached.complete(Unit)
        awaitCancellation()
      }
    }) {
      script(assetLine("a", 1) + assetLine("p", 1, "PartnerAssetV2") + complete())
      val outcome = CompletableDeferred<Outcome>()
      rig.scope.launch { outcome.complete(rig.sessions.run(rig.session, { rig.sync() }) { }) }
      reached.await()
      assertEquals(listOf("a"), names())
      rig.sessions.signOut()
      assertEquals(Outcome.Dropped, outcome.await())
      assertEquals(emptyList<String>(), names())
      assertEquals("nothing of it was acknowledged", emptyList<String>(), (server.streams as SyncServerModel.Script).asked.single().acks.toList())
    }
  }

  /** It is still writing what it had read, and older rows must not come after newer ones. */
  @Test
  fun `a cancelled sync has written its last before the next begins`() {
    val reached = CompletableDeferred<Unit>()
    val gate = CompletableDeferred<Unit>()
    world({ step -> if (step == "written AssetV2" && reached.complete(Unit)) withContext(NonCancellable) { gate.await() } }) {
      val script = script(assetLine("a", 1) + complete(), complete())
      val first = rig.scope.launch { rig.sync() }
      reached.await()
      first.cancel()
      val second = rig.scope.async { rig.sync() }
      delay(500)
      assertEquals(1, script.asked.size)
      gate.complete(Unit)
      assertEquals(SyncResult.Complete(emptySet()), second.await())
      assertEquals(2, script.asked.size)
    }
  }

  @Test
  fun `a broken connection is reported, and the next sync has the rest`() = world {
    mine("a", "b")
    model.transmit = { body -> lines(body.substringBeforeLast("{\"type\":\"AssetV2\"") + "{\"type\":\"Ass") }
    assertEquals(SyncResult.Incomplete, rig.sync())
    assertEquals(listOf("a"), names())
    model.transmit = ::lines
    rig.sync()
    assertEquals(listOf("a", "b"), names())
    assertEquals("only what was missing came again", 1, model.streamed.last().count { "AssetV2" in it && "\"id\"" in it })
  }

  @Test
  fun `a garbled stream fails, with what came before it kept`() = world {
    script(assetLine("a", 1) + "oops\n")
    assertTrue(fails() is IOException)
    assertEquals(listOf("a"), names())
  }

  // Single types: Immich 4

  @Test
  fun `one type's rows are sent again from the start`() = world {
    val ocr = data("id" to id("text"), "assetId" to id("a"), "text" to "old")
    val reset = line("SyncPendingResetV1", data("type" to "AssetOcrV1"), "SyncPendingResetV1|AssetOcrV1")
    val script = script(line("AssetOcrV1", ocr, "AssetOcrV1|1") + complete(), assetLine("a", 1) + reset + line("AssetOcrV1", JsonObject(ocr + data("id" to id("new"))), "AssetOcrV1|2") + complete())
    rig.sync()
    rig.sync()
    assertEquals(listOf(id("new")), (rig.tables().getValue("asset_ocr") as JsonArray).map { it.jsonObject.getValue("id").jsonPrimitive.content })
    assertEquals(listOf("AssetV2|1", "SyncPendingResetV1|AssetOcrV1", "AssetOcrV1|2", "SyncCompleteV1|999"), script.asked[1].acks.toList())
  }

  @Test
  fun `a reset of a type this version does not know is left for one that does`() = world {
    val script = script(line("SyncPendingResetV1", data("type" to "AssetsV9"), "SyncPendingResetV1|AssetsV9") + complete())
    assertEquals(SyncResult.Complete(setOf("SyncPendingResetV1")), rig.sync())
    assertEquals(emptyList<String>(), script.asked.single().acks.toList())
  }
}
