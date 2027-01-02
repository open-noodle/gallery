package de.opennoodle.gallery.testing.conformance

import de.opennoodle.gallery.core.api.ActionVerb
import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.AssetMutationsPort
import de.opennoodle.gallery.core.api.CheckedCopies
import de.opennoodle.gallery.core.api.CopyDeletion
import de.opennoodle.gallery.core.api.CopyRefusal
import de.opennoodle.gallery.core.api.DeviceDeletion
import de.opennoodle.gallery.core.api.FileStat
import de.opennoodle.gallery.core.api.Mutation
import de.opennoodle.gallery.core.api.MutationResult
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.api.TaskProgressStore
import de.opennoodle.gallery.core.api.TaskState
import de.opennoodle.gallery.core.api.TimelinePort
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.json
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.OffsetDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

interface MutationCoreUnderTest : AutoCloseable {
  val session: SessionPort
  val sync: SyncStatusPort
  val timelines: TimelinePort
  val mutations: AssetMutationsPort
}

/** What a core is given. */
class MutationWorld {
  var capabilities = Capabilities(setOf(Capability.ViewerFavorites, Capability.Trash), loaded = true)
  val tasks = TaskProgressStore()
  val task: TaskState get() = tasks.tasks.value.values.single().state
  val device = FakeDevice()

  /** Photos of one request. */
  val step = 3
}

/** A phone whose files may be deleted, when a test says so. */
class FakeDevice : DeviceDeletion {
  override var isAllowed = false

  /** Those that go: by default all. */
  var answer: (List<DeviceKey>) -> Set<DeviceKey> = { it.toSet() }
  val asked = CopyOnWriteArrayList<Pair<List<DeviceKey>, Boolean>>()
  var whenAsked: () -> Unit = { }

  /** The system failing to ask, rather than the user saying no. */
  var fails: Throwable? = null

  /** What was read and checked with the server, and which of it the server lacks. */
  val checked = CopyOnWriteArrayList<DeviceKey>()
  var notOnServer: Set<DeviceKey> = emptySet()

  override suspend fun deleteEverywhere(files: List<DeviceKey>, trash: Boolean): CopyDeletion = asked(files, trash, emptyMap())

  override suspend fun check(copies: List<DeviceKey>): CheckedCopies {
    if (!isAllowed) return CheckedCopies()
    checked += copies
    val (kept, sure) = copies.partition { it in notOnServer }
    return CheckedCopies(sure.associateWith { FileStat(0, 0, 0) }, kept.associateWith { CopyRefusal.NotOnServer })
  }

  override suspend fun remove(checked: CheckedCopies, trash: Boolean): CopyDeletion =
    if (checked.sure.isEmpty()) CopyDeletion(kept = checked.kept) else asked(checked.sure.keys.toList(), trash, checked.kept)

  private fun asked(files: List<DeviceKey>, trash: Boolean, kept: Map<DeviceKey, CopyRefusal>): CopyDeletion {
    if (!isAllowed) return CopyDeletion()
    whenAsked()
    asked += files to trash
    fails?.let { return CopyDeletion(kept = kept + files.associateWith { CopyRefusal.Unreadable }, failure = it) }
    val gone = answer(files)
    return CopyDeletion(gone, kept, declined = gone.isEmpty())
  }
}

/** What becomes of a change the user asks for: requests go out, timelines change, and nothing takes that back. */
abstract class MutationConformance {
  @get:Rule val folder = TemporaryFolder()

  protected abstract fun core(folder: File, server: HttpUrl, world: MutationWorld): MutationCoreUnderTest

  protected class Scene(val server: SyncServerModel, val world: MutationWorld, val core: MutationCoreUnderTest) {
    val assets = AssetServerModel(server)

    suspend fun signIn() = core.session.signIn(
      AccountKey(RemoteId.parse(id("viewer"))!!, "here"), SessionSecret("${server.address}", "token", SignedInUser("viewer", "viewer@test.local")),
    )

    fun ids(vararg names: String) = names.map { RemoteId.parse(id(it))!! }
    fun id1(name: String) = ids(name).single()

    suspend fun perform(mutation: Mutation): MutationResult = core.mutations.start(mutation).await()

    suspend fun photos(vararg names: String) {
      names.forEachIndexed { i, name -> assets.asset(name, day = 28 - i) }
      signIn()
      core.sync.sync()
    }

    fun open(scope: TimelineScope = TimelineScope.Main()): TimelineSource = core.timelines.open(scope)!!

    suspend fun names(source: TimelineSource): List<String> =
      (source.state.value as? TimelineState.Ready)?.snapshot.let { s -> s?.let { source.details(List(it.size, it::key)).map(AssetDetails::name) } ?: listOf("not ready") }

    suspend fun TimelineSource.until(vararg expected: String) {
      var last: List<String>? = null
      try {
        withTimeout(LONG) {
          state.filterIsInstance<TimelineState.Ready>().first { ready ->
            details(List(ready.snapshot.size, ready.snapshot::key)).map { it.name }.also { last = it } == expected.toList()
          }
        }
      } catch (e: TimeoutCancellationException) {
        throw AssertionError("never ${expected.toList()}, but $last", e)
      }
    }

    suspend fun details(name: String, scope: TimelineScope = TimelineScope.RemoteAssets(ids(name))): AssetDetails = open(scope).use { source ->
      val snapshot = withTimeout(LONG) { source.state.filterIsInstance<TimelineState.Ready>().first() }.snapshot
      source.details(List(snapshot.size, snapshot::key)).single { it.name == name }
    }

  }

  protected fun scene(block: suspend Scene.() -> Unit) = runBlocking {
    SyncServerModel(id("viewer")).start().use { server ->
      val world = MutationWorld()
      val scene = Scene(server, world, core(folder.root, server.address, world))
      try {
        withTimeout(LONGEST) { scene.block() }
      } finally {
        server.release()
        scene.core.close()
      }
    }
  }

  // What is asked for, and what shows

  @Test
  fun `archiving takes photos out of the timeline at once, and can be taken back`() = scene {
    photos("a", "b", "c")
    val timeline = open()
    timeline.until("a", "b", "c")
    val result = perform(Mutation.Archive(ids("a", "c")))
    assertEquals(listOf("""PATCH /assets {"ids":["a","c"],"visibility":"archive"}"""), assets.calls)
    assertEquals(ids("a", "c"), result.done)
    timeline.until("b")
    open(TimelineScope.Archive).until("a", "c")
    val undo = result.undo!!
    assertEquals(Mutation.Unarchive(ids("a", "c")), undo)
    perform(undo)
    timeline.until("a", "b", "c")
    assertEquals(Mutation.Archive(ids("a", "c")), perform(undo).undo)
  }

  @Test
  fun `the trash, what comes out of it, and what is deleted for good`() = scene {
    photos("a", "b", "c")
    val timeline = open()
    val trash = open(TimelineScope.Trash)
    val trashed = perform(Mutation.Trash(ids("a", "b")))
    timeline.until("c")
    trash.until("a", "b")
    assertEquals(Mutation.Restore(ids("a", "b")), trashed.undo)
    val restored = perform(Mutation.Restore(ids("a")))
    timeline.until("a", "c")
    assertEquals(Mutation.Trash(ids("a")), restored.undo)
    val deleted = perform(Mutation.DeleteForever(ids("b")))
    trash.until()
    assertNull(deleted.undo)
    assertEquals(
      listOf("""DELETE /assets {"ids":["a","b"],"force":false}""", """POST /trash/restore/assets {"ids":["a"]}""", """DELETE /assets {"ids":["b"],"force":true}"""),
      assets.calls,
    )
    core.sync.sync()
    timeline.until("a", "c")
  }

  @Test
  fun `a server that is slow to delete does not bring photos back into the trash`() = scene {
    photos("a", "b")
    assets.deletesAtOnce = false
    val timeline = open()
    val trash = open(TimelineScope.Trash)
    timeline.until("a", "b")
    perform(Mutation.DeleteForever(ids("a")))
    core.sync.sync()
    core.sync.sync()
    timeline.until("b")
    trash.until()
  }

  @Test
  @Category(Fork::class)
  fun `a favorite is the viewer's own, for anyone's photo`() = scene {
    server.syncRequestTypes = listOf("AssetsV2", "PartnersV1", "PartnerAssetsV2", "AssetFavoritesV1", "AssetExifsV1")
    assets.asset("theirs", day = 9, owner = "peer")
    (server.streams as SyncServerModel.Model).put("PartnerV1", data("sharedById" to id("peer"), "sharedWithId" to id("viewer"), "inTimeline" to true), "sharedById")
    photos("a")
    val result = perform(Mutation.SetFavorite(ids("a", "theirs"), true))
    assertEquals(listOf("""PUT /assets/favorites {"ids":["a","theirs"],"isFavorite":true}"""), assets.calls)
    assertNull(result.undo)
    open(TimelineScope.Favorites).until("a", "theirs")
    core.sync.sync()
    open(TimelineScope.Favorites).until("a", "theirs")
    perform(Mutation.SetFavorite(ids("theirs"), false))
    open(TimelineScope.Favorites).until("a")
  }

  @Test
  fun `hearts given and taken are told as the server confirmed them`() = scene {
    assets.asset("theirs", day = 2, owner = "peer")
    world.capabilities = Capabilities(setOf(Capability.Trash), loaded = true)
    photos("a", "b")
    val told = CopyOnWriteArrayList<Mutation.SetFavorite>()
    val listening = CompletableDeferred<Unit>()
    coroutineScope {
      val listener = launch(Dispatchers.Default) { core.mutations.favorites.onStart { listening.complete(Unit) }.collect { told += it } }
      listening.await()
      // "b" only until it is heard.
      withTimeout(LONG) { while (told.isEmpty()) perform(Mutation.SetFavorite(ids("b"), true)).also { delay(10.milliseconds) } }
      // Refused for somebody else's photo on such a server: only what was done is told.
      val some = perform(Mutation.SetFavorite(ids("a", "theirs"), true))
      assertEquals(setOf(id1("theirs")), some.failed.keys)
      perform(Mutation.SetFavorite(ids("theirs"), true))
      perform(Mutation.SetFavorite(ids("a"), false))
      withTimeout(LONG) { while (told.count { it.assets != ids("b") } < 2) delay(10.milliseconds) }
      listener.cancel()
    }
    assertEquals(listOf(Mutation.SetFavorite(ids("a"), true), Mutation.SetFavorite(ids("a"), false)), told.filter { it.assets != ids("b") })
  }

  @Test
  fun `on a server without that it goes the older way`() = scene {
    world.capabilities = Capabilities(setOf(Capability.Trash), loaded = true)
    photos("a")
    perform(Mutation.SetFavorite(ids("a"), true))
    assertEquals(listOf("""PATCH /assets {"ids":["a"],"isFavorite":true}"""), assets.calls)
    assertTrue(details("a").isFavorite)
  }

  @Test
  fun `locked photos are nowhere, and unlocking can be taken back`() = scene {
    photos("a", "b")
    val timeline = open()
    val locked = perform(Mutation.Lock(ids("a")))
    timeline.until("b")
    open(TimelineScope.Archive).until()
    assertNull("it takes the PIN", locked.undo)
    val unlocked = perform(Mutation.Unlock(ids("a")))
    timeline.until("a", "b")
    assertEquals(Mutation.Lock(ids("a")), unlocked.undo)
    assertEquals(
      listOf("""PATCH /assets {"ids":["a"],"visibility":"locked"}""", """PATCH /assets {"ids":["a"],"visibility":"timeline"}"""), assets.calls,
    )
  }

  @Test
  fun `stacking, another cover, and unstacking`() = scene {
    photos("a", "b", "c")
    val timeline = open()
    perform(Mutation.Stack(ids("b", "a")))
    timeline.until("b", "c")
    val stack = details("b").stack!!
    perform(Mutation.SetStackCover(stack, id1("a")))
    timeline.until("a", "c")
    perform(Mutation.Unstack(ids("a"), setOf(stack)))
    timeline.until("a", "b", "c")
    assertEquals(
      listOf(
        """POST /stacks {"assetIds":["b","a"]}""", """PATCH /stacks/stack 1 {"primaryAssetId":"a"}""", """DELETE /stacks {"ids":["stack 1"]}""",
      ),
      assets.calls,
    )
    core.sync.sync()
    timeline.until("a", "b", "c")
  }

  @Test
  fun `the date moves a photo, and goes out with its offset`() = scene {
    photos("a", "b", "c")
    val timeline = open()
    timeline.until("a", "b", "c")
    perform(Mutation.SetDateTime(ids("c"), OffsetDateTime.parse("2024-03-01T09:08:07.006+02:00")))
    timeline.until("c", "a", "b")
    val moved = details("c")
    assertEquals(OffsetDateTime.parse("2024-03-01T07:08:07.006Z").toInstant().toEpochMilli(), moved.createdAt)
    assertEquals("the wall clock", OffsetDateTime.parse("2024-03-01T09:08:07.006Z").toInstant().toEpochMilli(), moved.localDateTime)
    perform(Mutation.SetDateTime(ids("b"), OffsetDateTime.parse("2024-03-02T00:00:00Z")))
    timeline.until("b", "c", "a")
    assertEquals(
      listOf(
        """PATCH /assets {"ids":["c"],"dateTimeOriginal":"2024-03-01T09:08:07.006+02:00"}""",
        """PATCH /assets {"ids":["b"],"dateTimeOriginal":"2024-03-02T00:00:00.000+00:00"}""",
      ),
      assets.calls,
    )
  }

  @Test
  fun `description, rating and place`() = scene {
    photos("a", "b")
    perform(Mutation.SetDescription(id1("a"), "Ünï \"🙂\""))
    perform(Mutation.SetRating(id1("a"), 4))
    perform(Mutation.SetRating(id1("a"), null))
    perform(Mutation.SetLocation(ids("a", "b"), 52.5, -13.25))
    assertEquals(
      listOf(
        """PATCH /assets/a {"description":"Ünï \"🙂\""}""", """PATCH /assets/a {"rating":4}""", """PATCH /assets/a {"rating":null}""",
        """PATCH /assets {"ids":["a","b"],"latitude":52.5,"longitude":-13.25}""",
      ),
      assets.calls,
    )
  }

  @Test
  fun `new tags are made first, and the server says what it left out`() = scene {
    assets.asset("theirs", day = 2, owner = "peer")
    photos("a", "b")
    val result = perform(Mutation.AddTags(ids("a", "b", "theirs"), setOf(id1("old")), setOf("new/one")).also { assets.name("old") })
    assertEquals(
      listOf("""PUT /tags {"tags":["new/one"]}""", """PUT /tags/assets {"tagIds":["old","new/one"],"assetIds":["a","b","theirs"]}"""), assets.calls,
    )
    assertEquals(ids("a", "b"), result.done)
    assertEquals(4, result.count)
    assertEquals(mapOf(id1("theirs") to AppError.Forbidden), result.failed)
    assets.calls.clear()
    assertTrue(perform(Mutation.AddTags(ids("a"), emptySet())).isSuccess)
    assertEquals("nothing chosen, nothing asked", emptyList<String>(), assets.calls)
    val removed = perform(Mutation.RemoveTag(ids("a", "theirs"), id1("old")))
    assertEquals(listOf("""DELETE /tags/old/assets {"ids":["a","theirs"]}"""), assets.calls)
    assertEquals(ids("a") to setOf(id1("theirs")), removed.done to removed.failed.keys)
  }

  @Test
  fun `out of an album, and its cover`() = scene {
    assets.asset("theirs", day = 2, owner = "peer")
    val model = server.streams as SyncServerModel.Model
    model.put(
      "AlbumV2",
      data("id" to assets.name("album"), "name" to "album", "description" to "", "createdAt" to "2024-01-01T00:00:00.000Z", "updatedAt" to "2024-01-01T00:00:00.000Z", "thumbnailAssetId" to null, "isActivityEnabled" to true, "order" to "desc"),
    )
    for (name in listOf("a", "b", "theirs")) model.put("AlbumToAssetV1", data("albumId" to id("album"), "assetId" to id(name)), "albumId", "assetId")
    photos("a", "b")
    val album = open(TimelineScope.Album(id1("album")))
    album.until("a", "b", "theirs")
    val result = perform(Mutation.RemoveFromAlbum(id1("album"), ids("a", "theirs")))
    album.until("b", "theirs")
    assertEquals(ids("a") to mapOf(id1("theirs") to AppError.Forbidden), result.done to result.failed)
    perform(Mutation.SetAlbumCover(id1("album"), id1("b")))
    assertEquals(listOf("""DELETE /albums/album/assets {"ids":["a","theirs"]}""", """PATCH /albums/album {"albumThumbnailAssetId":"b"}"""), assets.calls)
  }

  @Test
  fun `all of the trash`() = scene {
    photos("a", "b", "c")
    val timeline = open()
    val trash = open(TimelineScope.Trash)
    perform(Mutation.Trash(ids("a", "b")))
    val restored = perform(Mutation.RestoreTrash)
    timeline.until("a", "b", "c")
    assertEquals(2, restored.count)
    perform(Mutation.Trash(ids("c")))
    assertEquals(1, perform(Mutation.EmptyTrash).count)
    trash.until()
    timeline.until("a", "b")
    assertEquals(listOf("POST /trash/restore", "POST /trash/empty"), assets.calls.filter { it.startsWith("POST") })
  }

  @Test
  fun `the profile picture`() = scene {
    photos("a")
    val png = byteArrayOf(1, 2, 3)
    assertNull(core.mutations.setProfilePicture(png))
    val request = server.requests.single { it.url.encodedPath.endsWith("profile-image") }
    val body = request.body!!.utf8()
    assertTrue(body, body.contains("name=\"file\"; filename=\"profile-picture.png\"") && body.contains("image/png"))
    assets.instead = { json(data("message" to "too large"), 413) }
    assertEquals(AppError.Validation("too large"), core.mutations.setProfilePicture(png))
  }

  // In steps, and what fails

  @Test
  fun `many photos go in steps, and each step shows when it is confirmed`() = scene {
    photos(*NAMES.take(8).toTypedArray())
    val timeline = open()
    val second = CountDownLatch(1)
    assets.delay = { if ("\"d\"" in it) second.await(LONG, TimeUnit.MILLISECONDS) }
    val task = core.mutations.start(Mutation.Archive(ids(*NAMES.take(7).toTypedArray())))
    timeline.until("d", "e", "f", "g", "h")
    withTimeout(LONG) { world.tasks.tasks.first { world.task == TaskState.Running(3, 7) } }
    assertFalse(task.isCompleted)
    second.countDown()
    assertEquals(7, task.await().done.size)
    timeline.until("h")
    assertEquals(3, assets.calls.size)
    assertEquals(ActionVerb.Archive to TaskState.Done(), world.tasks.tasks.value.values.single().verb to world.task)
  }

  @Test
  fun `one photo that is refused does not hold back the others`() = scene {
    assets.asset("theirs", day = 2, owner = "peer")
    photos("a", "b", "c", "d")
    val timeline = open()
    val result = perform(Mutation.Archive(ids("a", "theirs", "b", "c", "d")))
    assertEquals(ids("a", "b", "c", "d").toSet(), result.done.toSet())
    assertEquals(setOf(id1("theirs")), result.failed.keys)
    assertTrue(result.error is AppError.Validation)
    timeline.until()
    assertEquals("only what was done is taken back", Mutation.Unarchive(result.done), result.undo)
    assertEquals(TaskState.Failed(result.error!!), world.task)
  }

  @Test
  fun `what is wrong with the request is wrong for each, and is asked once`() = scene {
    photos("a", "b", "c")
    assets.instead = { json(data("message" to "latitude must be a latitude"), 400) }
    val result = perform(Mutation.SetLocation(ids("a", "b", "c"), 99.0, 0.0))
    assertEquals(1, assets.calls.size)
    assertEquals(AppError.Validation("latitude must be a latitude"), result.error)
    assertEquals(3, result.failed.size)
    assertNull(result.undo)
  }

  @Test
  fun `a selection that is refused altogether is not asked for one by one without end`() = scene {
    photos("a")
    assets.instead = { json(data("message" to "Not found or no asset.update access"), 400) }
    val many = List(900) { id1("stranger $it") }
    val result = perform(Mutation.Archive(many))
    assertEquals(900, result.failed.size)
    assertTrue("${assets.calls.size}", assets.calls.size <= 300 + 250)
  }

  @Test
  fun `when the server goes away, what was done is done and the rest failed, and nothing is asked again later`() = scene {
    photos(*NAMES.take(7).toTypedArray())
    val timeline = open()
    assets.instead = { call -> if ("\"d\"" in call) json(data("message" to "busy"), 500) else null }
    val result = perform(Mutation.Archive(ids(*NAMES.take(7).toTypedArray())))
    assertEquals(ids("a", "b", "c"), result.done)
    assertEquals(ids("d", "e", "f", "g").toSet(), result.failed.keys)
    assertEquals(AppError.Unreachable, result.error)
    timeline.until("d", "e", "f", "g")
    assertEquals("the rest was not tried", 2, assets.calls.size)
    assets.instead = { null }
    core.sync.sync()
    delay(300.milliseconds)
    assertEquals(2, assets.calls.size)
    assertEquals("timeline", assets.field("d", "visibility"))
  }

  @Test
  fun `nobody signed in`() = scene {
    val result = perform(Mutation.Archive(ids("a")))
    assertEquals(mapOf(id1("a") to AppError.Unauthorized), result.failed)
    assertEquals(AppError.Unauthorized, core.mutations.setProfilePicture(byteArrayOf(1)))
    assertEquals(emptyList<String>(), assets.calls)
  }

  @Test
  fun `what is confirmed after the session ended is not written into the next one's tables`() = scene {
    photos("a", "b")
    val answered = CountDownLatch(1)
    assets.delay = { answered.await(LONG, TimeUnit.MILLISECONDS) }
    val task = core.mutations.start(Mutation.Archive(ids("a", "b")))
    while (assets.calls.isEmpty()) delay(5.milliseconds)
    val ending = CoroutineScope(Dispatchers.Default).launch { core.session.signOut() }
    while (core.session.state.value is SessionState.Active) delay(5.milliseconds)
    answered.countDown()
    ending.join()
    assertEquals(emptyList<RemoteId>(), task.await().done)
    signIn()
    assertEquals("the second photo was not asked for either", 1, assets.calls.size)
  }

  // Whatever else goes on

  @Test
  fun `it goes on when the screen that asked is gone`() = scene {
    photos("a", "b")
    val answered = CountDownLatch(1)
    assets.delay = { answered.await(LONG, TimeUnit.MILLISECONDS) }
    val timeline = open()
    val screen = CoroutineScope(Dispatchers.Default).async { perform(Mutation.Archive(ids("a"))) }
    while (assets.calls.isEmpty()) delay(5.milliseconds)
    screen.cancel()
    answered.countDown()
    timeline.until("b")
    withTimeout(LONG) { world.tasks.tasks.first { it.values.single().state == TaskState.Done() } }
  }

  @Test
  fun `the last word on a photo is the last one asked for, and other photos do not wait`() = scene {
    photos("a", "b")
    val first = CountDownLatch(1)
    assets.delay = { if ("\"archive\"" in it && "\"a\"" in it) first.await(LONG, TimeUnit.MILLISECONDS) }
    val archive = core.mutations.start(Mutation.Archive(ids("a")))
    val back = core.mutations.start(Mutation.Unarchive(ids("a")))
    val favorite = core.mutations.start(Mutation.SetFavorite(ids("b"), true))
    assertTrue(favorite.await().isSuccess)
    assertFalse(archive.isCompleted || back.isCompleted)
    first.countDown()
    joinAll(archive, back)
    assertEquals("timeline", assets.field("a", "visibility"))
    open().until("a", "b")
  }

  @Test
  fun `a sync that was under way does not bring back what was archived, trashed or liked`() = scene {
    photos("a", "b", "c", "d")
    val timeline = open()
    timeline.until("a", "b", "c", "d")
    // Read before the changes, sent after them.
    for (name in listOf("a", "b", "c")) assets.change(name, "isEdited" to true)
    val hold = server.holdStreams()
    val sync = CoroutineScope(Dispatchers.Default).async { core.sync.sync() }
    while (server.held == 0) delay(5.milliseconds)
    perform(Mutation.Archive(ids("a")))
    perform(Mutation.Trash(ids("b")))
    perform(Mutation.SetFavorite(ids("c"), true))
    perform(Mutation.DeleteForever(ids("d")))
    timeline.until("c")
    val seen = CopyOnWriteArrayList<List<String>>()
    val watching = CoroutineScope(Dispatchers.Default).launch {
      timeline.state.filterIsInstance<TimelineState.Ready>().collect { ready -> seen += timeline.details(List(ready.snapshot.size, ready.snapshot::key)).map { it.name + if (it.isFavorite) " liked" else "" } }
    }
    hold.countDown()
    server.holdStreams(null)
    assertTrue(sync.await())
    core.sync.sync()
    core.sync.sync()
    delay(1_000.milliseconds)
    watching.cancel()
    assertEquals(setOf(listOf("c liked")), seen.toSet())
    assertTrue("what the stream brought besides is here", details("c").isEdited)
    open(TimelineScope.Archive).until("a")
    open(TimelineScope.Trash).until("b")
  }

  @Test
  fun `what another device does afterwards is seen`() = scene {
    photos("a", "b")
    val timeline = open()
    perform(Mutation.Archive(ids("a")))
    timeline.until("b")
    assets.change("a", "visibility" to "timeline")
    core.sync.sync()
    timeline.until("a", "b")
  }

  // The phone's own files

  private val file = DeviceKey("external_primary", "1", 7)

  @Test
  fun `no file of the phone is asked for while that is off`() = scene {
    photos("a", "b", "c")
    val results = listOf(
      perform(Mutation.Trash(ids("a"), listOf(file))), perform(Mutation.Lock(ids("b"), listOf(file))), perform(Mutation.DeleteForever(ids("c"), listOf(file))),
    )
    assertTrue(results.all { it.isSuccess && it.deviceDeleted == 0 && it.deviceKept == 1 })
    assertEquals(0, world.device.asked.size)
    open().until()
  }

  @Test
  fun `the phone's trash comes first, and who declines declines the server's too`() = scene {
    photos("a", "b")
    world.device.isAllowed = true
    world.device.answer = { emptySet() }
    val declined = perform(Mutation.Trash(ids("a"), listOf(file)))
    assertTrue(declined.declined && !declined.isSuccess && declined.done.isEmpty())
    assertEquals(emptyList<String>(), assets.calls)
    assertEquals(TaskState.Cancelled, world.task)
    world.device.answer = { it.toSet() }
    world.device.whenAsked = { assertEquals(emptyList<String>(), assets.calls) }
    val result = perform(Mutation.Trash(ids("a"), listOf(file)))
    assertEquals(1 to 0, result.deviceDeleted to result.deviceKept)
    assertEquals(listOf(listOf(file) to true, listOf(file) to true), world.device.asked)
    open().until("b")
  }

  /** The phone's copies are gone by then: that the server's trash failed must be said, not taken for done. */
  @Test
  fun `a server that refuses or is away after the phone's copies went is a failure`() = scene {
    photos("a", "b")
    world.device.isAllowed = true
    assets.instead = { json(data("message" to "no"), 403) }
    val refused = perform(Mutation.Trash(ids("a"), listOf(file)))
    assertEquals(1, refused.deviceDeleted)
    assertEquals(AppError.Forbidden, refused.error)
    assertFalse(refused.isSuccess || refused.declined)
    assertEquals(ids("a"), refused.failed.keys.toList())
    assets.instead = { json(data("message" to "busy"), 500) }
    val away = perform(Mutation.Trash(ids("b"), listOf(file)))
    assertEquals(AppError.Unreachable, away.error)
    assertFalse(away.isSuccess || away.declined)
  }

  @Test
  fun `of the phone's copies, those the system did not take are counted as kept, and the server's trash goes on`() = scene {
    photos("a", "b")
    world.device.isAllowed = true
    val other = DeviceKey("external_primary", "1", 8)
    world.device.answer = { setOf(file) }
    val result = perform(Mutation.Trash(ids("a", "b"), listOf(file, other)))
    assertEquals(1 to 1, result.deviceDeleted to result.deviceKept)
    assertEquals(ids("a", "b"), result.done)
  }

  /** A permission taken away meanwhile is no answer of the user's: it is said as a failure, and the server is not asked. */
  @Test
  fun `the system failing to delete the phone's copies is a failure, not a decline`() = scene {
    photos("a")
    world.device.isAllowed = true
    world.device.fails = SecurityException("not allowed")
    for (mutation in listOf(Mutation.Trash(ids("a"), listOf(file)), Mutation.DeleteDeviceFiles(listOf(file)), Mutation.RemoveDeviceCopies(listOf(file)))) {
      val result = perform(mutation)
      assertFalse("$mutation", result.declined)
      assertTrue("$mutation", result.error is AppError.Bug)
      assertEquals("$mutation", 0 to 1, result.deviceDeleted to result.deviceKept)
    }
    assertEquals(emptyList<String>(), assets.calls)
  }

  @Test
  fun `deleting for good and locking ask the server first, and keep the files when it refuses`() = scene {
    photos("a", "b", "c")
    world.device.isAllowed = true
    world.device.whenAsked = { assertEquals(1, assets.calls.size) }
    perform(Mutation.DeleteForever(ids("a"), listOf(file)))
    assets.calls.clear()
    val locked = perform(Mutation.Lock(ids("b"), listOf(file)))
    assertEquals(1, locked.deviceDeleted)
    assertEquals("a locked photo's copy goes for good", listOf(true, false), world.device.asked.map { it.second })
    assets.instead = { json(data("message" to "no"), 403) }
    assets.calls.clear()
    val refused = perform(Mutation.Lock(ids("c"), listOf(file)))
    assertEquals(0 to 1, refused.deviceDeleted to refused.deviceKept)
    assertEquals(2, world.device.asked.size)
  }

  @Test
  fun `a locked photo's copy is checked with the server before it leaves the timeline, and stays when the server lacks it`() = scene {
    photos("a", "b")
    world.device.isAllowed = true
    world.device.notOnServer = setOf(file)
    val locked = perform(Mutation.Lock(ids("a"), listOf(file)))
    assertEquals(listOf(file), world.device.checked)
    assertEquals(0 to 1, locked.deviceDeleted to locked.deviceKept)
    assertEquals(0, world.device.asked.size)
  }

  @Test
  fun `the phone's own files go through the deleter alone, and the server is not asked to change anything`() = scene {
    photos("a")
    world.device.isAllowed = true
    val other = DeviceKey("external_primary", "1", 8)
    world.device.notOnServer = setOf(other)
    val removed = perform(Mutation.RemoveDeviceCopies(listOf(file, other)))
    assertEquals(1 to 1, removed.deviceDeleted to removed.deviceKept)
    assertEquals(listOf(file, other), world.device.checked)
    val deleted = perform(Mutation.DeleteDeviceFiles(listOf(other)))
    assertEquals(1 to 0, deleted.deviceDeleted to deleted.deviceKept)
    assertEquals(listOf(listOf(file) to true, listOf(other) to true), world.device.asked)
    assertEquals(emptyList<String>(), assets.calls)
    world.device.answer = { emptySet() }
    assertTrue(perform(Mutation.DeleteDeviceFiles(listOf(file))).declined)
  }

  @Test
  fun `switched off, the phone's own files stay and nothing is asked`() = scene {
    photos("a")
    val removed = perform(Mutation.RemoveDeviceCopies(listOf(file)))
    val deleted = perform(Mutation.DeleteDeviceFiles(listOf(file)))
    assertTrue(removed.deviceDeleted == 0 && removed.deviceKept == 1 && removed.error == AppError.Unsupported)
    assertTrue(deleted.deviceDeleted == 0 && deleted.deviceKept == 1)
    assertEquals(0, world.device.asked.size + world.device.checked.size)
  }

  private companion object {
    val NAMES = ('a'..'z').map { "$it" }
  }
}
