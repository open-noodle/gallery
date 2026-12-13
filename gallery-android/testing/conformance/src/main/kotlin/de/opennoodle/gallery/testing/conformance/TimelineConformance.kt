package de.opennoodle.gallery.testing.conformance

import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.LibraryView
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineOrder
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.util.Base64

/** One core over one folder, as far as a timeline needs it. */
interface TimelineCoreUnderTest : AutoCloseable {
  val session: SessionPort
  val sync: SyncStatusPort
  val timelines: TimelinePort

  /** Whether the locked folder is open. */
  val lockedFolder: MutableStateFlow<Boolean>
}

/**
 * What any core shows of a server's library. A server goes in, timelines come out. Rules between photos of the phone and the
 * server's need a phone, and stay with the core's own tests.
 */
abstract class TimelineConformance {
  @get:Rule val folder = TemporaryFolder()

  /** A second one over the same folder is the same app started again. */
  protected abstract fun core(folder: File, server: HttpUrl): TimelineCoreUnderTest

  protected class Scene(val server: SyncServerModel, private val start: () -> TimelineCoreUnderTest) {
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

    /** Taken on [day] of January 2024. */
    fun asset(name: String, day: Int = 1, owner: String = "viewer", vararg more: Pair<String, Any?>, type: String = "AssetV2") {
      val at = "2024-01-%02dT12:00:00.000Z".format(day)
      model.put(
        type,
        JsonObject(
          data(
            "id" to id(name), "checksum" to Base64.getEncoder().encodeToString(name.toByteArray()), "originalFileName" to name,
            "type" to "IMAGE", "visibility" to "timeline", "ownerId" to id(owner), "isFavorite" to false, "isEdited" to false,
            "createdAt" to at, "fileCreatedAt" to at, "fileModifiedAt" to at, "localDateTime" to at, "height" to 3, "width" to 4,
          ) + data(*more),
        ),
      )
    }

    fun put(type: String, key: List<String>, vararg values: Pair<String, Any?>) = model.put(type, data(*values), *key.toTypedArray())

    fun open(scope: TimelineScope = TimelineScope.Main()): TimelineSource = core.timelines.open(scope)!!

    /** By name, as a screen would have it: the index, and details for its rows. */
    suspend fun names(source: TimelineSource, snapshot: IndexSnapshot): List<String> {
      val details = source.details(List(snapshot.size, snapshot::key)).associate { it.ref.row to it.name }
      return List(snapshot.size) { details[snapshot.key(it)] ?: "?" }
    }

    /** The first snapshot that shows [expected]. */
    suspend fun TimelineSource.until(vararg expected: String): IndexSnapshot {
      var last: List<String>? = null
      try {
        return withTimeout(LONG) {
          state.filterIsInstance<TimelineState.Ready>().first { ready ->
            names(this@until, ready.snapshot).also { last = it } == expected.toList()
          }.snapshot
        }
      } catch (e: TimeoutCancellationException) {
        throw AssertionError("never ${expected.toList()}, but $last", e)
      }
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

  private fun remote(name: String) = RemoteId.parse(id(name))!!

  @Test
  fun `locked photos show in the locked folder alone, and there only while it is open`() = scene {
    asset("shown", 1)
    asset("secret", 2, "viewer", "visibility" to "locked")
    asset("theirs", 3, "partner", "visibility" to "locked")
    signIn()
    core.sync.sync()
    val locked = open(TimelineScope.Locked)
    open().until("shown")
    assertEquals(null, withTimeoutOrNull(300) { locked.state.filterIsInstance<TimelineState.Ready>().first() })
    core.lockedFolder.value = true
    val row = locked.until("secret").key(0)
    for (scope in listOf(TimelineScope.Main(), TimelineScope.Archive, TimelineScope.RecentlyTaken, TimelineScope.Trash)) {
      assertEquals("$scope", emptyList<Any>(), open(scope).details(listOf(row)))
    }
    assertEquals("a link finds it nowhere", null, core.timelines.rowOf(RemoteId.parse(id("secret"))!!))
    core.lockedFolder.value = false
    assertEquals(emptyList<Any>(), locked.details(listOf(row)))
    withTimeout(5_000) { locked.state.first { it !is TimelineState.Ready } }
  }

  @Test
  fun `photos come by day, the newest first, with what a tile draws`() = scene {
    asset("old", 1)
    asset("video", 3, more = arrayOf("type" to "VIDEO", "isFavorite" to true))
    asset("live", 2, more = arrayOf("livePhotoVideoId" to id("motion")))
    signIn()
    assertTrue(core.sync.sync())
    val snapshot = open().until("video", "live", "old")
    assertEquals(listOf(3, 2, 1), snapshot.days.map { LocalDate.ofEpochDay(it.toLong()).dayOfMonth })
    assertEquals(listOf(0, 1, 2), snapshot.sectionStarts.toList())
    val bits = listOf(TileFlags.VIDEO or TileFlags.FAVORITE, TileFlags.MOTION, 0).map { it or TileFlags.ON_SERVER }
    assertEquals(bits, snapshot.flags.toList())
    assertEquals(TimelineOrder.NewestFirst, snapshot.order)
  }

  @Test
  fun `a timeline that is open shows what a sync brings and takes`() = scene {
    asset("a", 1)
    signIn()
    core.sync.sync()
    val source = open()
    val first = source.until("a")
    asset("b", 2)
    core.sync.sync()
    val second = source.until("b", "a")
    assertEquals("a photo keeps its row", first.key(0), second.key(1))
    assertEquals(1, second.positionOf(first.anchorAt(0, 0), first))
    model.remove("AssetDeleteV1", data("assetId" to id("a"))) { _, data -> id("a") in "$data" }
    core.sync.sync()
    source.until("b")
  }

  @Test
  fun `what is not the timeline's shows where it belongs, and a locked photo nowhere`() = scene {
    asset("photo", 5)
    asset("archived", 4, more = arrayOf("visibility" to "archive"))
    asset("trashed", 3, more = arrayOf("deletedAt" to "2024-02-01T00:00:00.000Z"))
    asset("locked", 2, more = arrayOf("visibility" to "locked", "isFavorite" to true))
    asset("locked and trashed", 1, more = arrayOf("visibility" to "locked", "deletedAt" to "2024-02-01T00:00:00.000Z"))
    signIn()
    core.sync.sync()
    open().until("photo")
    open(TimelineScope.Archive).until("archived")
    open(TimelineScope.Trash).until("trashed")
    open(TimelineScope.Favorites).until()
    open(TimelineScope.RecentlyTaken).until("photo")
    open(TimelineScope.RecentlyAdded).until("photo", "archived")
    open(TimelineScope.Videos).until()
  }

  @Test
  fun `a reset leaves the timeline standing until everything is back`() = scene {
    asset("kept", 2)
    asset("gone", 1)
    signIn()
    core.sync.sync()
    val source = open()
    source.until("kept", "gone")
    model.remove("gone", data()) { _, data -> id("gone") in "$data" }
    model.forgetDeletions()
    asset("new", 3)
    model.pendingReset = true
    model.transmit = { body -> SyncServerModel.lines(body.lines().filter { "SyncCompleteV1" !in it }.joinToString("\n")) }
    core.sync.sync()
    source.until("new", "kept", "gone")
    model.transmit = SyncServerModel::lines
    core.sync.sync()
    source.until("new", "kept")
  }

  @Test
  fun `started again without the server, everything is there, and a screen stands where it stood`() = scene {
    for (day in 1..20) asset("photo $day", day)
    signIn()
    core.sync.sync()
    val names = (20 downTo 1).map { "photo $it" }.toTypedArray()
    val anchor = open().until(*names).anchorAt(12, 7)
    server.web.close()
    restart()
    assertEquals(12, open().until(*names).positionOf(anchor))
  }

  @Test
  fun `nothing of an account is shown after it`() = scene {
    asset("secret")
    signIn()
    core.sync.sync()
    val source = open()
    source.until("secret")
    core.session.signOut()
    source.until()
    signIn("other")
    source.until()
  }

  @Test
  fun `albums have an order of their own`() = scene {
    val album = { order: String ->
      put("AlbumV2", listOf("id"), "id" to id("album"), "name" to "Album", "description" to "", "createdAt" to AT, "updatedAt" to AT,
        "thumbnailAssetId" to null, "isActivityEnabled" to true, "order" to order)
    }
    album("desc")
    for (day in 1..3) {
      asset("photo $day", day)
      put("AlbumToAssetV1", listOf("albumId", "assetId"), "albumId" to id("album"), "assetId" to id("photo $day"))
    }
    signIn()
    core.sync.sync()
    val source = open(TimelineScope.Album(remote("album")))
    source.until("photo 3", "photo 2", "photo 1")
    album("asc")
    core.sync.sync()
    assertEquals(TimelineOrder.OldestFirst, source.until("photo 1", "photo 2", "photo 3").order)
  }

  @Test
  fun `a stack is its cover`() = scene {
    asset("cover", 1, more = arrayOf("stackId" to id("stack")))
    asset("below", 2, more = arrayOf("stackId" to id("stack")))
    put("StackV1", listOf("id"), "id" to id("stack"), "createdAt" to AT, "updatedAt" to AT, "primaryAssetId" to id("cover"), "ownerId" to id("viewer"))
    signIn()
    core.sync.sync()
    assertEquals(TileFlags.STACK or TileFlags.ON_SERVER, open().until("cover").flags.single())
    open(TimelineScope.RecentlyTaken).until("below", "cover")
  }

  @Test
  fun `a partner's photos are in the timeline while the viewer wants them there`() = scene {
    val partner = { shown: Boolean ->
      put("PartnerV1", listOf("sharedById"), "sharedById" to id("partner"), "sharedWithId" to id("viewer"), "inTimeline" to shown)
    }
    partner(true)
    asset("theirs", 2, owner = "partner", type = "PartnerAssetV2")
    asset("mine", 1)
    signIn()
    core.sync.sync()
    val source = open()
    source.until("theirs", "mine")
    partner(false)
    core.sync.sync()
    source.until("mine")
    open(TimelineScope.Partner(remote("partner"))).until("theirs")
  }

  @Test
  @Category(Fork::class)
  fun `a space's photos show in it, and in the timeline of who wants them there`() = scene {
    val member = { shown: Boolean ->
      put("SharedSpaceMemberV1", listOf("spaceId", "userId"), "spaceId" to id("space"), "userId" to id("viewer"), "role" to "viewer", "showInTimeline" to shown, "joinedAt" to AT)
    }
    member(true)
    asset("theirs", 2, owner = "peer", type = "SharedSpaceAssetCreateV1")
    put("SharedSpaceToAssetV1", listOf("spaceId", "assetId"), "spaceId" to id("space"), "assetId" to id("theirs"))
    asset("mine", 1)
    signIn()
    core.sync.sync()
    val both = open()
    both.until("theirs", "mine")
    open(TimelineScope.Main(LibraryView.Personal)).until("mine")
    open(TimelineScope.Main(LibraryView.Spaces)).until("theirs")
    member(false)
    core.sync.sync()
    both.until("mine")
    open(TimelineScope.Space(remote("space"))).until("theirs")
  }

  @Test
  @Category(Fork::class)
  fun `a favorite is the viewer's, whoever's photo it is`() = scene {
    put("SharedSpaceMemberV1", listOf("spaceId", "userId"), "spaceId" to id("space"), "userId" to id("viewer"), "role" to "viewer", "showInTimeline" to false, "joinedAt" to AT)
    asset("theirs", 2, owner = "peer", more = arrayOf("isFavorite" to true), type = "SharedSpaceAssetCreateV1")
    put("SharedSpaceToAssetV1", listOf("spaceId", "assetId"), "spaceId" to id("space"), "assetId" to id("theirs"))
    signIn()
    core.sync.sync()
    open(TimelineScope.Favorites).until("theirs")
    open().until()
  }

  private companion object {
    const val AT = "2024-01-01T12:00:00.000Z"
  }
}
