package de.opennoodle.gallery.testing.conformance

import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.SyncedCounts
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.lines
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** Behaviour only Gallery has: the list of what another core would need (4.10, rule 6). */
interface Fork

/** One core over one folder, as an app would hold it. */
interface CoreUnderTest : AutoCloseable {
  val session: SessionPort
  val sync: SyncStatusPort

  /** The app comes to the front, or leaves it. */
  fun front(visible: Boolean)

  /** The canonical export (fixtures/sync/README.md): what is known of the server, whatever the storage. */
  suspend fun tables(): JsonObject
}

/** What any core makes of a server, and what it says about it. Only ports in, requests and tables out. */
abstract class SyncConformance {
  @get:Rule val folder = TemporaryFolder()

  /** A second one over the same folder is the same app started again. */
  protected abstract fun core(folder: File, server: HttpUrl): CoreUnderTest

  /** Of the next scene: what asks for a sync is gathered until nothing has for this long, whatever the app's own pace is. */
  protected abstract fun gather(millis: Long)

  /**
   * How long this core gathers events and uploads before it syncs, in milliseconds: a test that holds that nothing more comes
   * waits a few of these, not seconds of its own. A core against a fake server may make them short.
   */
  protected open val eventsQuiet: Long = 1_000
  protected open val uploadsQuiet: Long = 5_000

  /** Long enough for what was gathered to have been synced, had it been. */
  private suspend fun quietly() = delay(eventsQuiet * 2 + 200)

  protected class Scene(val server: SyncServerModel, private val start: () -> CoreUnderTest) {
    var core = start()
    val model get() = server.streams as SyncServerModel.Model

    suspend fun signIn(user: String = "viewer") = core.session.signIn(
      AccountKey(RemoteId.parse(id(user))!!, "here"),
      SessionSecret("${server.address}", "token-of-$user", SignedInUser(user, "$user@test.local")),
    )

    fun restart() {
      core.close()
      core = start()
    }

    suspend fun rows(table: String): List<JsonObject> = (core.tables()[table] as? JsonArray).orEmpty().map { it.jsonObject }

    suspend fun names() = rows("remote_asset").map { it.getValue("name").jsonPrimitive.content }.sorted()

    suspend fun status() = core.sync.status.value

    suspend fun until(what: String, condition: suspend () -> Boolean) = try {
      withTimeout(LONG) { while (!condition()) delay(20) }
    } catch (e: TimeoutCancellationException) {
      throw AssertionError("never: $what", e)
    }

    /** After coming to the front: two syncs, the second because of the connection. One, where the first only began after that. */
    suspend fun settled() {
      val since = System.nanoTime()
      until("synced, also for the new connection") {
        server.sockets.isNotEmpty() && status().completedAt != null && !status().isRunning &&
          (model.streamed.size >= 2 || System.nanoTime() - since > 30_000_000_000)
      }
    }

    fun asset(name: String, owner: String = "viewer", vararg more: Pair<String, Any?>) = JsonObject(
      data(
        "id" to id(name), "checksum" to Base64.getEncoder().encodeToString(name.toByteArray()), "originalFileName" to name,
        "type" to "IMAGE", "visibility" to "timeline", "ownerId" to id(owner), "isFavorite" to false, "isEdited" to false,
        "createdAt" to NOON, "fileCreatedAt" to NOON, "fileModifiedAt" to NOON, "localDateTime" to NOON, "height" to 3, "width" to 4,
      ) + data(*more),
    )

    fun mine(vararg names: String) = names.forEach { model.put("AssetV2", asset(it)) }

    fun goneForGood(name: String) {
      model.remove("gone", data()) { _, data -> id(name) in "$data" }
      model.forgetDeletions()
    }

    fun broken() {
      model.transmit = { body -> lines(body.lines().filter { "SyncCompleteV1" !in it }.joinToString("\n")) }
    }
  }

  protected fun scene(block: suspend Scene.() -> Unit) = runBlocking {
    SyncServerModel(id("viewer")).start().use { server ->
      val scene = Scene(server) { core(folder.root, server.address) }
      try {
        withTimeout(LONGEST) { scene.block() }
      } finally {
        server.release()
        scene.core.close()
      }
    }
  }

  // What is here

  @Test
  fun `after a sync everything the server has is here, and the status says when`() = scene {
    mine("a", "b")
    model.put("UserV1", data("id" to id("viewer"), "name" to "Viewer", "email" to "viewer@test.local"))
    signIn()
    assertNull(status().completedAt)
    assertTrue(core.sync.sync())
    assertEquals(listOf("a", "b"), names())
    until("idle") { !status().isRunning }
    assertNull(status().error)
    until("completed") { status().completedAt != null }
  }

  @Test
  fun `how much is here`() = scene {
    assertNull(core.sync.counts.first())
    mine("a", "b")
    model.put("AlbumV2", data("id" to id("album"), "name" to "Album", "description" to "", "createdAt" to NOON, "updatedAt" to NOON, "isActivityEnabled" to true, "order" to "desc"))
    signIn()
    assertEquals(SyncedCounts(0, 0, 0), core.sync.counts.first())
    assertTrue(core.sync.sync())
    assertEquals(SyncedCounts(2, 1, 0), core.sync.counts.first())
    mine("c")
    val following = core.sync.counts
    assertTrue(core.sync.sync())
    assertEquals(3, following.first { it?.photos == 3 }?.photos)
  }

  @Test
  fun `nobody signed in, nothing to sync`() = scene {
    assertFalse(core.sync.sync())
    assertEquals(0, server.requests.size)
  }

  @Test
  fun `a stream that breaks off is reported and proves nothing`() = scene {
    mine("a")
    broken()
    signIn()
    assertFalse(core.sync.sync())
    assertEquals(listOf("a"), names())
    assertEquals(AppError.Unreachable, status().error)
    assertNull(status().completedAt)
  }

  @Test
  fun `a server that refuses says why`() = scene {
    server.features = { SyncServerModel.json(data(), 500) }
    server.streams = SyncServerModel.Script(listOf(SyncServerModel.json(data("message" to "no"), 400)))
    signIn()
    assertFalse(core.sync.sync())
    assertEquals(AppError.Validation("no"), status().error)
  }

  @Test
  fun `while a reset is under way the old stays, and the status knows nothing is complete`() = scene {
    mine("old", "kept")
    signIn()
    core.sync.sync()
    goneForGood("old")
    mine("new")
    model.pendingReset = true
    broken()
    assertFalse(core.sync.sync())
    assertEquals(listOf("kept", "new", "old"), names())
    until("not complete") { status().completedAt == null }
    model.transmit = ::lines
    assertTrue(core.sync.sync())
    assertEquals(listOf("kept", "new"), names())
    until("complete") { status().completedAt != null }
  }

  @Test
  fun `a full resync on demand drops what is gone, without a gap`() = scene {
    mine("gone", "kept")
    signIn()
    core.sync.sync()
    goneForGood("gone")
    assertTrue(core.sync.sync())
    assertEquals("the server no longer says so", listOf("gone", "kept"), names())
    val before = model.streamed.size
    assertTrue(core.sync.resync())
    assertEquals(listOf("kept"), names())
    assertEquals(before + 1, model.streamed.size)
  }

  @Test
  fun `a restart without the server shows what was here, and still knows it was complete`() = scene {
    mine("a")
    signIn()
    core.sync.sync()
    until("completed") { status().completedAt != null }
    val at = status().completedAt
    server.web.close()
    restart()
    until("completed again") { status().completedAt == at }
    assertEquals(listOf("a"), names())
    assertFalse(core.sync.sync())
    assertNotNull(status().error)
    assertEquals(listOf("a"), names())
  }

  @Test
  fun `nothing of an account is left after its sign-out, nor seen by the next user`() = scene {
    mine("secret")
    signIn()
    core.sync.sync()
    core.session.signOut()
    assertEquals(JsonObject(emptyMap()), core.tables())
    until("no status") { status().completedAt == null }
    signIn()
    core.sync.sync()
    assertEquals(listOf("secret"), names())
    signIn("other")
    assertEquals(JsonObject(emptyMap()), core.tables())
  }

  // What cannot be read

  private fun Scene.unreadable(type: String) = model.put(type, data("id" to "not an id"))

  @Test
  fun `what cannot be read is said, stays on the server, and nothing it may have brought is taken away`() = scene {
    mine("kept", "gone")
    model.put("PersonV1", data("id" to id("person"), "ownerId" to id("viewer"), "name" to "Ann"))
    signIn()
    assertTrue(core.sync.sync())
    assertEquals(emptySet<String>(), status().held)
    goneForGood("gone")
    goneForGood("person")
    unreadable("AssetV2")
    model.pendingReset = true
    assertTrue("a whole stream", core.sync.sync())
    until("said") { status().held == setOf("AssetV2") }
    assertTrue(status().holdsBackup)
    assertNotNull(status().completedAt)
    assertNull(status().error)
    assertEquals(listOf("gone", "kept"), names())
    assertEquals(emptyList<JsonObject>(), rows("person"))
    assertNull(model.checkpoints["SyncCompleteV1"])
    // Still known after a restart without the server.
    restart()
    until("remembered") { status().held == setOf("AssetV2") && status().holdsBackup }
    // A version, or a server, that can.
    model.remove("gone", data()) { _, data -> "not an id" in "$data" }
    model.forgetDeletions()
    assertTrue(core.sync.sync())
    assertEquals(listOf("kept"), names())
    until("nothing held") { status().held.isEmpty() && !status().holdsBackup }
  }

  @Test
  fun `a memory that cannot be read does not hold the backup`() = scene {
    mine("a")
    unreadable("MemoryV2")
    signIn()
    assertTrue(core.sync.sync())
    until("said") { status().held == setOf("MemoryV2") }
    assertFalse(status().holdsBackup)
    core.session.signOut()
    until("nothing of another account's") { status().held.isEmpty() }
  }

  /** The server asks for a reset where an acknowledged end of a sync is too old; here it always is. */
  @Test
  fun `what is held makes no resets without end`() = scene {
    mine("a")
    signIn()
    core.sync.sync()
    unreadable("MemoryV2")
    model.endsAreTooOld = true
    repeat(5) { assertTrue(core.sync.sync()) }
    assertEquals(1, model.streamed.count { stream -> "SyncResetV1" in stream.first() })
    assertEquals(listOf("a"), names())
  }

  // One at a time

  @Test
  fun `several who ask at once share one sync`() = scene {
    mine("a")
    signIn()
    val scope = CoroutineScope(Dispatchers.Default)
    // Not over before the last has asked.
    val hold = server.holdStreams()
    val asking = List(8) { scope.async(start = CoroutineStart.UNDISPATCHED) { core.sync.sync() } }
    hold.countDown()
    assertTrue(asking.map { it.await() }.all { it })
    assertEquals(1, model.streamed.size)
  }

  @Test
  fun `what changes while a sync runs is fetched by one more`() = scene {
    mine("a")
    signIn()
    val hold = server.holdStreams()
    val scope = CoroutineScope(Dispatchers.Default)
    val first = scope.async { core.sync.sync() }
    until("the stream is open") { server.held > 0 }
    assertTrue(status().isRunning)
    mine("b")
    repeat(5) { core.sync.request() }
    // Longer than requests are gathered for.
    quietly()
    hold.countDown()
    assertTrue(first.await())
    until("b") { names() == listOf("a", "b") }
    quietly()
    assertEquals(2, model.streamed.size)
  }

  @Test
  fun `what was asked for during a sync that failed waits for the next one`() {
    gather(20)
    scene {
      mine("a")
      broken()
      signIn()
      val hold = server.holdStreams()
      val first = CoroutineScope(Dispatchers.Default).async { core.sync.sync() }
      until("the stream is open") { server.held > 0 }
      core.sync.request()
      // Many times as long as requests are gathered for.
      delay(1_000)
      hold.countDown()
      assertFalse(first.await())
      delay(500)
      assertEquals(1, model.streamed.size)
    }
  }

  // By itself

  @Test
  fun `coming to the front syncs, staying in the back does not`() = scene {
    mine("a")
    signIn()
    delay(300)
    assertEquals(0, model.streamed.size)
    core.front(true)
    until("a") { names() == listOf("a") }
    // And the one a new connection asks for.
    settled()
    val before = model.streamed.size
    core.front(false)
    mine("b")
    quietly()
    assertEquals(before, model.streamed.size)
    core.front(true)
    until("b") { names() == listOf("a", "b") }
  }

  @Test
  fun `signing in while in front syncs`() = scene {
    mine("a")
    core.front(true)
    signIn()
    until("a") { names() == listOf("a") }
  }

  @Test
  fun `a sync that hung while the app was away is given up for a new one`() = scene {
    mine("a")
    signIn()
    core.front(true)
    until("a") { names() == listOf("a") }
    settled()
    mine("b")
    val errors = CopyOnWriteArrayList<AppError>()
    val watch = CoroutineScope(Dispatchers.Default).launch { core.sync.status.collect { status -> status.error?.let(errors::add) } }
    val hold = server.holdStreams()
    core.sync.request()
    until("a stream hangs") { server.held > 0 }
    core.front(false)
    until("away") { server.sockets.isEmpty() }
    server.holdStreams(null)
    core.front(true)
    until("b") { names() == listOf("a", "b") }
    assertEquals("giving up is no error", emptyList<AppError>(), errors)
    watch.cancel()
    hold.countDown()
  }

  @Test
  fun `a server that comes back is synced with`() = scene {
    mine("a")
    signIn()
    server.ping = { MockResponse.Builder().code(502).build() }
    core.front(true)
    delay(500)
    assertEquals(0, model.streamed.size)
    server.ping = server.alive
    until("a") { names() == listOf("a") }
  }

  // Events

  private fun uploadReady(scene: Scene, name: String, vararg more: Pair<String, Any?>) =
    data("asset" to scene.asset(name, "viewer", *more), "exif" to data("assetId" to id(name), "city" to "Berlin"))

  protected suspend fun Scene.connected() {
    signIn()
    core.front(true)
    settled()
  }

  @Test
  fun `an upload is here before any sync, gathered with others`() = scene {
    connected()
    val syncs = model.streamed.size
    val since = System.nanoTime()
    server.emit("AssetUploadReadyV2", uploadReady(this, "one"))
    server.emit("AssetUploadReadyV1", uploadReady(this, "two", "duration" to "0:00:01.500000"))
    delay(uploadsQuiet / 5)
    val early = names()
    // They are gathered for a while. A machine that let a fifth of it become most of it has nothing to say about that.
    if (System.nanoTime() - since < uploadsQuiet * 800_000) assertEquals("gathered", emptyList<String>(), early)
    until("the first of them") { names().isNotEmpty() }
    assertEquals("and the other with it", listOf("one", "two"), names())
    assertEquals(listOf(1500L.toString()), rows("remote_asset").filter { it.getValue("name").jsonPrimitive.content == "two" }.map { "${it["duration_ms"]}" })
    assertEquals(2, rows("remote_exif").size)
    assertEquals(syncs, model.streamed.size)
  }

  @Test
  fun `the editor hears of its edit once it is stored`() = scene {
    mine("photo")
    model.put("AssetEditV1", data("id" to id("old edit"), "assetId" to id("photo"), "action" to "rotate", "parameters" to data(), "sequence" to 0))
    connected()
    val done = CoroutineScope(Dispatchers.Default).async(start = CoroutineStart.UNDISPATCHED) { core.sync.edited.first() to rows("asset_edit") }
    val edit = data("id" to id("edit"), "assetId" to id("photo"), "action" to "crop", "parameters" to data("x" to 1), "sequence" to 0)
    server.emit("AssetEditReadyV2", data("asset" to asset("photo", more = arrayOf("isEdited" to true)), "edit" to JsonArray(listOf(edit))))
    val (asset, edits) = withTimeout(LONG) { done.await() }
    assertEquals(id("photo"), "$asset")
    assertEquals(listOf("crop"), edits.map { it.getValue("action").jsonPrimitive.content })
    assertEquals("true", rows("remote_asset").single()["is_edited"].toString())
  }

  @Test
  fun `any other change is fetched soon`() = scene {
    connected()
    for ((i, event) in listOf("on_album_update", "on_asset_trash", "on_asset_update", "on_asset_stack_update", "on_asset_delete", "on_asset_restore", "on_asset_hidden").withIndex()) {
      mine("photo $i")
      server.emit(event, JsonPrimitive("x"))
      until("$event is followed") { "photo $i" in names() }
    }
    // Unreadable ones are followed as well, others ignored.
    mine("photo 7")
    server.emit("AssetUploadReadyV2", data("asset" to 3))
    until("an unreadable upload is fetched") { "photo 7" in names() }
    val syncs = model.streamed.size
    server.emit("on_person_thumbnail", JsonPrimitive("x"))
    quietly()
    // One that is followed, after it: one sync for it, none for the other.
    mine("photo 8")
    server.emit("on_asset_update", JsonPrimitive("x"))
    until("the one after it") { "photo 8" in names() }
    assertEquals(syncs + 1, model.streamed.size)
  }

  @Test
  fun `a storm of events is one sync`() {
    // Longer than the machine is likely to pause between two of them.
    gather(1_500)
    scene {
      connected()
      val syncs = model.streamed.size
      mine("a")
      repeat(50) { server.emit("on_asset_update", JsonPrimitive("$it")) }
      until("a") { "a" in names() }
      // A sync more for the storm would follow the first at once.
      delay(2_000)
      assertEquals(syncs + 1, model.streamed.size)
    }
  }

  @Test
  fun `a lost connection is made again, and what was missed is fetched`() = scene {
    connected()
    server.dropSockets()
    mine("missed")
    until("connected again") { server.sockets.isNotEmpty() }
    until("missed") { "missed" in names() }
  }

  @Test
  fun `events are heard only in front`() = scene {
    connected()
    core.front(false)
    until("disconnected") { server.sockets.isEmpty() }
    delay(1_500)
    assertEquals(0, server.sockets.size)
  }

  @Test
  fun `the handshake says it is Gallery`() = scene {
    connected()
    val handshake = server.requests.first { it.url.encodedPath == "/api/socket.io/" }
    assertNotNull(handshake.headers["x-gallery-app"])
    assertTrue("immich_access_token=token-of-viewer" in handshake.headers["Cookie"].orEmpty())
    assertEquals("4" to "websocket", handshake.url.queryParameter("EIO") to handshake.url.queryParameter("transport"))
  }

  // Preferences

  @Test
  fun `preferences follow the server's`() = scene {
    signIn()
    assertNull(core.sync.preferences.first())
    fun preferences(value: JsonObject) = model.put("UserMetadataV1", data("userId" to id("viewer"), "key" to "preferences", "value" to value), "userId", "key")
    preferences(data("ratings" to data("enabled" to true), "people" to data("enabled" to false, "minimumFaces" to 5)))
    core.sync.sync()
    assertEquals(UserPreferences(ratings = true, people = false, minimumFaces = 5), core.sync.preferences.first())
    preferences(data("ratings" to data("enabled" to JsonNull), "tags" to data("enabled" to true), "memories" to data("enabled" to false)))
    core.sync.sync()
    assertEquals(UserPreferences(tags = true, memories = false), core.sync.preferences.first())
    core.session.signOut()
    assertNull(core.sync.preferences.first())
  }

  // Gallery's own

  @Test
  @Category(Fork::class)
  fun `a space's photo is here as long as one path leads to it`() = scene {
    model.put("SharedSpaceMemberV1", data("spaceId" to id("space"), "userId" to id("viewer"), "role" to "editor", "showInTimeline" to true), "spaceId", "userId")
    model.put("SharedSpaceAssetCreateV1", asset("theirs", "peer"))
    model.put("SharedSpaceToAssetV1", data("spaceId" to id("space"), "assetId" to id("theirs")), "spaceId", "assetId")
    model.put("SharedSpaceAlbumToAssetV1", data("albumId" to id("album"), "assetId" to id("theirs")), "albumId", "assetId")
    signIn()
    core.sync.sync()
    assertEquals(listOf("theirs"), names())
    model.remove("SharedSpaceToAssetDeleteV1", data("spaceId" to id("space"), "assetId" to id("theirs"))) { type, _ -> type == "SharedSpaceToAssetV1" }
    core.sync.sync()
    assertEquals(listOf("theirs"), names())
    model.remove("SharedSpaceAlbumToAssetDeleteV1", data("albumId" to id("album"), "assetId" to id("theirs"))) { type, _ -> type == "SharedSpaceAlbumToAssetV1" }
    core.sync.sync()
    assertEquals(emptyList<String>(), names())
  }

  @Test
  @Category(Fork::class)
  fun `the viewer's favorite is the viewer's, on photos of anyone`() = scene {
    model.put("PartnerV1", data("sharedById" to id("peer"), "sharedWithId" to id("viewer"), "inTimeline" to true), "sharedById")
    model.put("PartnerAssetV2", asset("theirs", "peer"))
    model.put("AssetFavoriteV1", data("assetId" to id("theirs")), "assetId")
    signIn()
    core.sync.sync()
    assertEquals("true", "${rows("remote_asset").single()["is_favorite"]}")
    model.remove("AssetFavoriteDeleteV1", data("assetId" to id("theirs"))) { type, _ -> type == "AssetFavoriteV1" }
    core.sync.sync()
    assertEquals("false", "${rows("remote_asset").single()["is_favorite"]}")
  }

  @Test
  @Category(Fork::class)
  fun `features that cannot be read for once leave the fork's types as they were`() = scene {
    server.syncRequestTypes = listOf("SharedSpacesV1", "AssetFavoritesV1")
    signIn()
    core.sync.sync()
    server.features = { SyncServerModel.json(data(), 500) }
    core.sync.sync()
    val asked = server.requests.filter { it.url.encodedPath == "/api/sync/stream" }.map { "AssetFavoritesV1" in it.body!!.utf8() }
    assertEquals(listOf(true, true), asked)
  }

  protected companion object {
    const val NOON = "2024-01-01T12:00:00.000Z"
  }
}
