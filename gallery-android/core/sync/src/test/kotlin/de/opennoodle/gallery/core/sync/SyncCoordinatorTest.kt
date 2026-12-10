package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.refreshDays
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.CoreUnderTest
import de.opennoodle.gallery.testing.conformance.SyncConformance
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** This core against the suite every core has to pass, and what is only its own. */
class SyncCoordinatorTest : SyncConformance() {
  private val stored = HashMap<File, StoredSession>()

  private var timings = SyncTimings()

  private inner class Core(private val folder: File, server: HttpUrl) : CoreUnderTest {
    val rig = Rig(folder, server, stored = stored[folder] ?: StoredSession())
    val zone = MutableStateFlow(ZoneId.of("UTC"))
    val serverChanges = AtomicInteger()
    val releases = CopyOnWriteArrayList<String>()
    override val session get() = rig.sessions
    override val sync = SyncCoordinator(
      rig.scope, rig.sessions, rig.connection, rig.db, rig.cache, rig.foreground, zone, { level, text, e -> rig.logged += "$level $text $e" }, timings,
      onRelease = { releases += "$it" },
    ) { serverChanges.incrementAndGet() }

    override fun front(visible: Boolean) {
      rig.foreground.value = visible
    }

    override suspend fun tables() = rig.tables()

    override fun close() {
      stored[folder] = rig.stored
      rig.close()
    }
  }

  override fun core(folder: File, server: HttpUrl): CoreUnderTest = Core(folder, server)

  override fun gather(millis: Long) {
    timings = SyncTimings(eventsQuiet = millis.milliseconds, eventsLongest = (millis * 10).milliseconds)
  }

  private val Scene.own get() = core as Core

  private val LONG_WAIT = 30_000L

  @Test
  fun `a config event and every new connection say that the server may have changed`() = scene {
    signIn()
    core.front(true)
    until("connected") { own.serverChanges.get() == 1 }
    until("connected") { server.sockets.isNotEmpty() }
    server.emit("on_config_update", data())
    until("config") { own.serverChanges.get() == 2 }
  }

  @Test
  fun `the newest release the server has heard of is passed on, and nothing else of the event`() = scene {
    signIn()
    core.front(true)
    until("connected") { server.sockets.isNotEmpty() }
    val version = data("major" to 5, "minor" to 13, "patch" to 0)
    server.emit("on_new_release", data("isAvailable" to true))
    server.emit("on_new_release", JsonPrimitive("5.13.0"))
    server.emit("on_new_release", data("serverVersion" to data("major" to 5), "releaseVersion" to version))
    until("the release") { own.releases.isNotEmpty() }
    assertEquals(listOf("$version"), own.releases)
  }

  @Test
  fun `the server's pings are answered, and a silent connection is made anew`() = scene {
    server.handshake = """{"pingInterval":200,"pingTimeout":200}"""
    signIn()
    core.front(true)
    until("connected") { server.sockets.isNotEmpty() }
    // Silent for so short a time it is made anew, and the ping was for the one before.
    until("pong") {
      server.sockets.forEach { it.send("2") }
      "3" in server.received
    }
    val connections = { server.received.count { it.startsWith("40") } }
    val before = connections()
    until("a new connection") { connections() > before }
  }

  @Test
  fun `a failed sync is tried again by itself`() {
    timings = SyncTimings(firstRetry = Duration.parse("4s"))
    scene {
      mine("a")
      broken()
      signIn()
      core.front(true)
      until("it broke off") { status().error != null }
      // What the new connection asks for breaks off as well; after that nothing asks any more.
      delay(2_500)
      model.transmit = SyncServerModel::lines
      until("again") { status().completedAt != null }
    }
  }

  @Test
  fun `a cancelled sync is no error`() = scene {
    mine("a")
    signIn()
    core.front(true)
    settled()
    assertEquals(listOf("a"), names())
    val hold = server.holdStreams()
    val running = CoroutineScope(Dispatchers.Default).async { core.sync.sync() }
    until("hanging") { server.held > 0 }
    core.session.signOut()
    assertFalse(running.await())
    assertNull(status().error)
    assertFalse(status().isRunning)
    hold.countDown()
  }

  /** Found on an emulator: a job that synced ended, as if it had been cancelled, when the app was opened. */
  @Test
  fun `whoever waits for a sync that is stopped goes on without it`() = scene {
    mine("a")
    signIn()
    core.front(true)
    until("a") { names() == listOf("a") && !status().isRunning }
    core.front(false)
    val hold = server.holdStreams()
    val waiting = CoroutineScope(Dispatchers.Default).async { core.sync.sync() }
    until("hanging") { server.held > 0 }
    server.holdStreams(null)
    core.front(true)
    assertFalse(waiting.await())
    hold.countDown()
  }

  @Test
  fun `progress counts lines`() = scene {
    mine("a", "b", "c")
    // Also when it starts before anyone has noticed the sign-in.
    repeat(30) {
      signIn()
      model.checkpoints.clear()
      core.sync.sync()
      // Three photos and the end.
      assertEquals("sign-in ${it + 1}", 4, status().received)
      core.session.signOut()
    }
  }

  @Test
  fun `days of photos without a wall clock follow the zone, now and at the start`() = scene {
    val rig = own.rig
    val session = signIn()
    val late = Instant.parse("2024-01-01T23:30:00Z").toEpochMilli()
    rig.db.write {
      startSession(session)
      refreshDays(ZoneId.of("UTC"))
      upsertAssets(
        listOf(RemoteAssetRow(RemoteId(1, 1), session.account.userId, byteArrayOf(1), "x", "image", "timeline", late, late, late, null)),
        session.account.userId, 0, ZoneId.of("UTC"),
      )
    }
    assertEquals("2024-01-01", day())
    own.zone.value = ZoneId.of("Asia/Tokyo")
    until("the day in Tokyo") { day() == "2024-01-02" }
    // The phone lands while the app is not running.
    restart()
    until("the day in UTC") { day() == "2024-01-01" }
  }

  private suspend fun Scene.day() = (rows("remote_asset").single().getValue("group_date") as JsonPrimitive).content

  /** Another session's upload must not show up here, and a read of it must not either. */
  @Test
  fun `an event of an ended session is not stored`() = scene {
    signIn()
    core.front(true)
    until("connected") { server.sockets.isNotEmpty() }
    server.emit("AssetUploadReadyV2", data("asset" to asset("late"), "exif" to data("assetId" to "x")))
    core.session.signOut()
    delay(6_000)
    assertTrue(rows("remote_asset").isEmpty())
  }

  private fun Scene.uploadReady(name: String) =
    data("asset" to asset(name), "exif" to data("assetId" to SyncServerModel.id(name)))

  private suspend fun Scene.inFront() {
    signIn()
    core.front(true)
    until("connected") { server.sockets.isNotEmpty() && status().completedAt != null && !status().isRunning }
  }

  /** The event is gathered for seconds; a sync in between brings what happened since, which the event must not undo. */
  @Test
  fun `an upload that was trashed before its event was stored stays in the trash`() = scene {
    inFront()
    server.emit("AssetUploadReadyV2", uploadReady("photo"))
    model.put("AssetV2", asset("photo", more = arrayOf("deletedAt" to NOON)))
    server.emit("on_asset_trash", JsonPrimitive("x"))
    until("the sync brought it trashed") { rows("remote_asset").any { it["deleted_at"].toString() != "null" } }
    delay(7_000)
    assertTrue("the event undid the trash", rows("remote_asset").single()["deleted_at"].toString() != "null")
  }

  @Test
  fun `an upload that was deleted before its event was stored does not come back`() = scene {
    inFront()
    server.emit("AssetUploadReadyV2", uploadReady("photo"))
    model.remove("AssetDeleteV1", data("assetId" to SyncServerModel.id("photo"))) { _, _ -> false }
    val syncs = model.streamed.size
    server.emit("on_asset_delete", JsonPrimitive("x"))
    until("the deletion was synced") { model.streamed.size > syncs && !status().isRunning }
    delay(7_000)
    assertEquals(emptyList<String>(), names())
  }

  /**
   * An edit event is written at once, but not over a sync that holds the engine: one heard while a sync runs, which brought the
   * photo trashed, is the sync's to settle. The editor still hears of its edit, once a later sync has it.
   */
  @Test
  fun `an edit heard while a sync brings the photo trashed does not undo the trash`() = scene {
    mine("photo")
    inFront()
    val holding = CountDownLatch(1)
    val release = CountDownLatch(1)
    server.beforeAck = { acks ->
      if (holding.count > 0 && acks.any { it.startsWith("AssetV2") }) {
        holding.countDown()
        release.await(LONG_WAIT, TimeUnit.MILLISECONDS)
      }
      null
    }
    model.put("AssetV2", asset("photo", more = arrayOf("deletedAt" to NOON)))
    server.emit("on_asset_trash", JsonPrimitive("x"))
    withContext(Dispatchers.IO) { check(holding.await(LONG_WAIT, TimeUnit.MILLISECONDS)) { "the sync never got there" } }
    val heard = CoroutineScope(Dispatchers.Default).async(start = CoroutineStart.UNDISPATCHED) { own.sync.edited.first() }
    server.emit("AssetEditReadyV2", data("asset" to asset("photo", more = arrayOf("isEdited" to true)), "edit" to JsonArray(emptyList())))
    delay(1_000)
    release.countDown()
    assertEquals(SyncServerModel.id("photo"), "${withTimeout(LONG_WAIT) { heard.await() }}")
    until("synced") { !status().isRunning }
    assertTrue("the edit event undid the trash", rows("remote_asset").single()["deleted_at"].toString() != "null")
  }
}
