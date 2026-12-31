package de.opennoodle.gallery.core.db

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.IndexSnapshot
import de.opennoodle.gallery.core.api.RowChange
import de.opennoodle.gallery.core.api.TileFlags
import de.opennoodle.gallery.core.api.TimelineCapability
import de.opennoodle.gallery.core.api.LinkedPhoto
import de.opennoodle.gallery.core.api.TimelineProvider
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.model.GeoBounds
import de.opennoodle.gallery.core.api.TimelineSource
import de.opennoodle.gallery.core.api.TimelineState
import de.opennoodle.gallery.core.api.anchorAt
import de.opennoodle.gallery.core.api.positionOf
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

/** The port over a real database, in real time. How often it reads is IndexFeedTest's. */
@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseTimelinesTest {
  private class Scene(val world: World) {
    val app = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val session = MutableStateFlow<SessionState>(SessionState.Active(world.session))
    val zone = MutableStateFlow(world.zone)
    val failures = CopyOnWriteArrayList<Throwable>()
    val searches = TimelineProvider { error("$it") }
    val lockedFolder = MutableStateFlow(false)
    val timelines =
      DatabaseTimelines(app, world.db, session, zone, mapOf("search" to searches), { failures += it }, Pace(rest = 0, least = 0.milliseconds), lockedFolder)

    fun open(scope: TimelineScope = TimelineScope.Main()): TimelineSource = timelines.open(scope)!!

    /** The first snapshot that shows [names]. */
    suspend fun TimelineSource.until(vararg names: String): IndexSnapshot = try {
      withTimeout(LONG) {
        state.filterIsInstance<TimelineState.Ready>().first { names.toList() == world.names(it.snapshot) }.snapshot
      }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
      throw AssertionError("never ${names.toList()} but ${(state.value as? TimelineState.Ready)?.let { world.names(it.snapshot) }}", e)
    }
  }

  private fun scene(block: suspend Scene.() -> Unit) = world {
    val scene = Scene(this)
    try {
      scene.block()
    } finally {
      scene.app.cancel()
    }
  }

  @Test
  fun `a timeline follows the database`() = scene {
    val source = open()
    assertEquals(TimelineState.Loading, source.state.value)
    source.until()
    world.asset("a")
    source.until("a")
    world.asset("b", at = "2024-01-02T12:00:00Z")
    source.until("b", "a")
    world.deleteAsset("a")
    source.until("b")
  }

  /** `remote_asset_repository_test.dart`, getStackChildren: the cover first, then the others from the oldest. */
  @Test
  fun `a stack is its cover and then the others from the oldest, never locked or trashed`() = scene {
    world.asset("older", at = "2024-01-01T12:00:00Z", stack = "s")
    world.asset("cover", at = "2024-01-03T12:00:00Z", stack = "s")
    world.asset("newer", at = "2024-01-02T12:00:00Z", stack = "s")
    world.asset("locked", at = "2024-01-01T10:00:00Z", stack = "s", visibility = "locked")
    world.asset("trashed", at = "2024-01-01T11:00:00Z", stack = "s", deleted = true)
    world.asset("elsewhere", stack = "t")
    world.stack("s", "cover")
    val source = open()
    source.state.filterIsInstance<TimelineState.Ready>().first()
    assertEquals(listOf("cover", "older", "newer"), source.stack(world.id("s")).map { world.nameOf(it.ref.remote!!) })
    assertEquals(emptyList<Any>(), source.stack(world.id("nothing")))
    assertEquals(listOf(true, false, false), source.stack(world.id("s")).map { it.isStackTop })
  }

  @Test
  fun `another photo put on top of a stack takes its place in the timeline`() = scene {
    world.asset("top", at = "2024-01-03T12:00:00Z", stack = "s")
    world.asset("other", at = "2024-01-02T12:00:00Z", stack = "s")
    world.stack("s", "top")
    world.asset("alone", at = "2024-01-01T12:00:00Z")
    val source = open()
    source.until("top", "alone")
    world.db.write { patchStackCover(world.id("s"), world.id("other"), 1) }
    source.until("other", "alone")
    val snapshot = (source.state.value as TimelineState.Ready).snapshot
    assertEquals(listOf(true, false), source.details(listOf(snapshot.key(0), snapshot.key(1))).map { it.isStackTop })
  }

  @Test
  fun `every timeline hears of the tables its rules read`() = scene {
    val space = setOf("shared_space_asset", "shared_space_library", "shared_space_album_asset", "shared_space_album_link")
    val member = space + "shared_space_member"
    val copies = setOf("remote_asset", "device_asset")
    val expected = mapOf(
      TimelineScope.Favorites to copies + member + "partner" + "shared_space_album_hidden",
      TimelineScope.Archive to copies,
      TimelineScope.Trash to copies,
      TimelineScope.Locked to copies,
      TimelineScope.Videos to copies + member + "partner",
      TimelineScope.RecentlyAdded to copies,
      TimelineScope.RecentlyTaken to copies,
      TimelineScope.Partner(world.id("p")) to copies,
      TimelineScope.Album(world.id("a")) to copies + "remote_album" + "remote_album_asset" + "stack",
      TimelineScope.SpaceAlbum(world.id("s"), world.id("a")) to copies + "shared_space_album_asset" + "stack",
      TimelineScope.Space(world.id("s")) to copies + space + "stack",
      TimelineScope.Person(world.id("p")) to copies + "asset_face" + "partner",
      TimelineScope.Place("Berlin") to copies + member + "partner" + "remote_exif",
      TimelineScope.Map(GeoBounds.World) to copies + member + "partner" + "remote_exif",
      TimelineScope.RemoteAssets(emptyList()) to copies,
      TimelineScope.DeviceAlbum("v", "b") to copies + "device_album",
    )
    for ((scope, tables) in expected) {
      assertEquals("$scope", tables, world.db.tablesOf(indexQuery(scope, world.session.account, world.zone)!!.statements))
    }
  }

  @Test
  fun `a list that lost or gained a photo through a joined table shows it`() = scene {
    world.asset("theirs", owner = "peer", favorite = true, type = "video", library = "library")
    world.taken("theirs", 52.5, 13.4, "Berlin")
    world.member("space")
    world.linkAlbum("space", "album")
    world.inAlbum("album", "theirs")
    val favorites = open(TimelineScope.Favorites)
    val videos = open(TimelineScope.Videos)
    val place = open(TimelineScope.Place("Berlin"))
    val map = open(TimelineScope.Map(GeoBounds.World))
    val space = open(TimelineScope.Space(world.id("space")))
    val album = open(TimelineScope.SpaceAlbum(world.id("space"), world.id("album")))
    for (source in listOf(favorites, videos, place, map, space, album)) source.until("theirs")
    world.linkAlbum("space", "album", shown = false)
    for (source in listOf(videos, place, map, space)) source.until()
    world.inSpace("space", "theirs")
    for (source in listOf(videos, place, map, space)) source.until("theirs")
    world.member("space", shown = false)
    for (source in listOf(videos, place)) source.until()
    world.db.write { delete(RemoteTable.SharedSpaceMember, world.id("space"), world.id(world.viewer)) }
    favorites.until()
    world.db.write { delete(RemoteTable.SharedSpaceAsset, world.id("space"), world.id("theirs")) }
    space.until()
    world.linkLibrary("space", "library")
    space.until("theirs")
    world.db.write { delete(RemoteTable.SharedSpaceLibrary, world.id("space"), world.id("library")) }
    space.until()
    world.db.write { delete(RemoteTable.SharedSpaceAlbumAsset, world.id("album"), world.id("theirs")) }
    album.until()
  }

  @Test
  fun `one account's photos are gone before another's are shown`() = scene {
    world.asset("mine")
    world.album("camera", camera = true)
    world.file("file", "camera")
    val source = open()
    source.until("file", "mine")
    val states = Channel<TimelineState>(Channel.UNLIMITED)
    // Unconfined: in the thread that sets a state, so that the next one does not hide it.
    val job = app.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { source.state.collect { states.send(it) } }
    assertTrue(states.receive() is TimelineState.Ready)
    val other = AccountKey(world.id("somebody"), "here")
    session.value = SessionState.Active(Session(other, 2))
    assertEquals(TimelineState.Loading, withTimeout(LONG) { states.receive() })
    source.until("file")
    session.value = SessionState.SignedOut
    assertEquals(TimelineState.Loading, withTimeout(LONG) { states.first { it == TimelineState.Loading } })
    job.cancel()
  }

  private suspend fun Channel<TimelineState>.first(that: (TimelineState) -> Boolean): TimelineState {
    while (true) receive().let { if (that(it)) return it }
  }

  @Test
  fun `the phone's photos show with nobody signed in, and as the account chose after a 401`() = scene {
    world.album("camera", camera = true)
    world.album("downloads", AlbumSelection.Selected)
    world.file("photo", "camera", at = "2024-01-02T12:00:00Z")
    world.file("chosen", "downloads")
    session.value = SessionState.SignedOut
    val source = open()
    source.until("photo")
    session.value = SessionState.Expired(world.session.account)
    source.until("photo", "chosen")
    assertNotNull(open(TimelineScope.Favorites))
  }

  @Test
  fun `a list of the server's is loading, not empty, while nobody is signed in`() = scene {
    session.value = SessionState.SignedOut
    val source = open(TimelineScope.Favorites)
    val job = app.launch { source.state.collect {} }
    kotlinx.coroutines.delay(200)
    assertEquals(TimelineState.Loading, source.state.value)
    job.cancel()
  }

  @Test
  fun `an uploaded photo is the same row, and whoever holds it is told`() = scene {
    world.album("camera", camera = true)
    val file = world.file("photo", "camera")
    val other = world.file("another", "camera", at = "2024-01-02T12:00:00Z")
    val source = open()
    val before = source.until("another", "photo")
    val told = Channel<RowChange>(Channel.UNLIMITED)
    // Undispatched: it has seen the snapshot of now when the next line runs.
    val job = app.launch(start = CoroutineStart.UNDISPATCHED) { source.changes.collect { told.send(it) } }
    world.asset("photo of the server", checksum = "bytes of photo")
    // A name would be found in the old snapshot too: the row is the same one.
    val after = withTimeout(LONG) {
      source.state.filterIsInstance<TimelineState.Ready>().first { it.snapshot.flags[1] and TileFlags.ON_SERVER != 0 }.snapshot
    }
    assertEquals(before.key(1), after.key(1))
    assertEquals("nothing stands for itself", 0, after.successors.size)
    val merged = withTimeout(LONG) { told.receive() } as RowChange.Merged
    assertEquals(RowKey(0, file), merged.ref.row)
    assertEquals(world.id("photo of the server"), merged.ref.remote)
    assertTrue(merged.ref.isMerged)
    world.db.write { execute("DELETE FROM device_asset WHERE row_key = ?1", other) }
    assertEquals(RowChange.Gone(RowKey(0, other)), withTimeout(LONG) { told.receive() })
    job.cancel()
  }

  @Test
  fun `a photo the server had all along takes over from its file`() = scene {
    world.album("camera", camera = true)
    world.asset("photo")
    val file = world.file("file", "camera", checksum = null)
    val source = open()
    val before = source.until("file", "photo")
    val told = Channel<RowChange>(Channel.UNLIMITED)
    // Undispatched: it has seen the snapshot of now when the next line runs.
    val job = app.launch(start = CoroutineStart.UNDISPATCHED) { source.changes.collect { told.send(it) } }
    val anchor = before.anchorAt(0, -12)
    world.db.write { setChecksum(file, 1_000, World.millis(World.NOON), World.sha1("bytes of photo")) }
    val after = source.until("photo")
    val change = withTimeout(LONG) { told.receive() } as RowChange.Continued
    assertEquals(RowKey(0, file), change.from)
    assertEquals(after.key(0), change.ref.row)
    assertTrue(change.ref.isMerged)
    assertEquals(0, after.positionOf(anchor, before))
    job.cancel()
  }

  @Test
  fun `a screen restored in a new process stands where it stood`() = scene {
    repeat(30) { world.asset("asset $it", at = "2024-01-${10 + it / 3}T12:00:00Z") }
    val first = open().state.filterIsInstance<TimelineState.Ready>().first().snapshot
    val anchor = first.anchorAt(17, 5)
    val name = world.names(first)[17]
    repeat(5) { world.asset("new $it", at = "2024-02-01T12:00:00Z") }
    // Another process: nothing in memory is left.
    val again = DatabaseTimelines(app, world.db, session, zone).open(TimelineScope.Main())!!
    val restored = again.state.filterIsInstance<TimelineState.Ready>().first().snapshot
    assertEquals(22, restored.positionOf(anchor))
    assertEquals(name, world.names(restored)[22])
  }

  @Test
  fun `days move with the zone`() = scene {
    world.album("camera", camera = true)
    world.file("evening", "camera", at = "2024-05-01T21:30:00Z")
    val source = open()
    val day = { index: IndexSnapshot -> LocalDate.ofEpochDay(index.days.single().toLong()).toString() }
    assertEquals("2024-05-01", day(source.until("evening")))
    world.db.write { refreshDays(ZoneId.of("Asia/Tokyo")) }
    withTimeout(LONG) { source.state.filterIsInstance<TimelineState.Ready>().first { day(it.snapshot) == "2024-05-02" } }
  }

  @Test
  fun `days of uploads are the clock's here, and follow it without a blank`() = scene {
    world.asset("a", at = "2024-05-01T21:30:00Z")
    val source = open(TimelineScope.RecentlyAdded)
    source.until("a")
    val states = Channel<TimelineState>(Channel.UNLIMITED)
    // Unconfined: in the thread that sets a state, so that the next one does not hide it.
    val job = app.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { source.state.collect { states.send(it) } }
    states.receive()
    zone.value = ZoneId.of("Asia/Tokyo")
    val next = withTimeout(LONG) { states.receive() } as TimelineState.Ready
    assertEquals("2024-05-02", LocalDate.ofEpochDay(next.snapshot.days.single().toLong()).toString())
    job.cancel()
  }

  @Test
  fun `two screens of one scope share what is read, and it ends with the last of them`() = scene {
    world.asset("a")
    val one = open(TimelineScope.Archive)
    val two = open(TimelineScope.Archive)
    one.until()
    assertTrue("read for the other already", two.state.value is TimelineState.Ready)
    one.close()
    one.close()
    world.asset("archived", visibility = "archive")
    two.until("archived")
    two.close()
    assertEquals("a new one knows nothing", TimelineState.Loading, open(TimelineScope.Archive).state.value)
  }

  @Test
  fun `a failed read says so and is tried again after five seconds`() = single {
    val failures = mutableListOf<Throwable>()
    val timelines = DatabaseTimelines(
      backgroundScope, it.db, MutableStateFlow(SessionState.Active(it.session)), MutableStateFlow(it.zone), onFailure = { e -> failures += e },
    )
    it.asset("a")
    it.db.write { execute("ALTER TABLE stack RENAME TO away") }
    val source = timelines.open(TimelineScope.Main())!!
    backgroundScope.launch { source.state.collect {} }
    runCurrent()
    assertTrue(source.state.value is TimelineState.Failed)
    assertEquals(1, failures.size)
    it.db.write { execute("ALTER TABLE away RENAME TO stack") }
    advanceTimeBy(4_999)
    assertTrue(source.state.value is TimelineState.Failed)
    advanceTimeBy(2)
    assertEquals(listOf("a"), it.names((source.state.value as TimelineState.Ready).snapshot))
    assertEquals(1, failures.size)
  }

  @Test
  fun `details come in the order asked for, without what is gone`() = scene {
    val thumb = byteArrayOf(1, 2, 3, 4, 5, 6)
    world.album("camera", camera = true)
    world.asset("photo", thumbHash = thumb, favorite = true, stack = "stack", livePhoto = "motion")
    world.asset("video", type = "video")
    world.file("copy", "camera", checksum = "bytes of photo")
    world.file("second copy", "camera", checksum = "bytes of photo")
    val file = world.file("file", "camera", style = "imageAnimated")
    val source = open()
    val snapshot = source.state.filterIsInstance<TimelineState.Ready>().first().snapshot
    val names = world.names(snapshot)
    val keys = listOf("file", "photo", "video").map { snapshot.key(names.indexOf(it)) }
    val (local, photo, video) = source.details(keys + RowKey(0, 9_999) + RowKey(7, keys[0].low))
    assertEquals(keys, listOf(local, photo, video).map { it.ref.row })
    assertEquals(listOf(null, world.id("photo"), world.id("video")), listOf(local, photo, video).map { it.ref.remote })
    assertEquals(RowKey(0, file), local.ref.row)
    assertTrue(local.isAnimated && !local.isMotion && photo.isMotion && photo.isFavorite)
    assertEquals(world.id("motion"), photo.motionVideo)
    assertEquals(world.id("stack"), photo.stack)
    assertEquals(thumb.toList(), photo.thumbHash!!.toList())
    assertTrue("with a copy on the phone", photo.ref.isMerged)
    assertNull(video.ref.device)
    assertEquals(de.opennoodle.gallery.core.api.AssetKind.Video, video.kind)
    assertEquals(emptyList<Any>(), source.details(emptyList()))
  }

  @Test
  fun `the content version changes with the picture and with nothing else`() = scene {
    suspend fun version() = open().let { source ->
      source.details(listOf(source.state.filterIsInstance<TimelineState.Ready>().first().snapshot.key(0))).single().contentVersion
    }
    world.asset("photo", thumbHash = byteArrayOf(1, 2, 3, 4, 5))
    val first = version()
    world.asset("photo", thumbHash = byteArrayOf(1, 2, 3, 4, 5), favorite = true, stack = "stack")
    assertEquals(first, version())
    world.asset("photo", thumbHash = byteArrayOf(1, 2, 3, 4, 6))
    assertTrue(first != version())
  }

  @Test
  fun `a photo named by its id is found in the timeline`() = scene {
    world.asset("a")
    world.asset("b", at = "2024-01-02T12:00:00Z")
    world.asset("locked", visibility = "locked")
    val snapshot = open().until("b", "a")
    assertEquals(1, snapshot.positionOf(timelines.rowOf(world.id("a"))!!))
    assertNull(timelines.rowOf(world.id("locked")))
    assertNull(timelines.rowOf(world.id("not here")))
  }

  @Test
  fun `a link to a photo finds it where it is shown, the viewer's own trash as trash, and nothing locked even with the folder open`() = scene {
    world.asset("shown")
    world.asset("archived", visibility = "archive")
    world.asset("theirs", owner = "peer")
    world.asset("trashed", deleted = true)
    world.asset("their trash", owner = "peer", deleted = true)
    world.asset("locked", visibility = "locked")
    world.asset("motion part", visibility = "hidden")
    lockedFolder.value = true
    for (name in listOf("shown", "archived", "theirs")) assertEquals(name, LinkedPhoto.Shown(timelines.rowOf(world.id(name))!!), timelines.linked(world.id(name)))
    assertEquals(LinkedPhoto.Trashed(timelines.rowOf(world.id("trashed"))!!), timelines.linked(world.id("trashed")))
    for (name in listOf("their trash", "locked", "motion part", "not here")) assertEquals(name, LinkedPhoto.NotHere, timelines.linked(world.id(name)))
  }

  @Test
  fun `what only another slice can show is asked of its provider`() = scene {
    assertNull(timelines.open(TimelineScope.Other("memory", "x")))
    assertEquals("Other(kind=search, argument=x)", runCatching { timelines.open(TimelineScope.Other("search", "x")) }.exceptionOrNull()!!.message)
    assertEquals(setOf(TimelineCapability.Days, TimelineCapability.DevicePhotos), open().capabilities)
    assertEquals(setOf(TimelineCapability.Days), open(TimelineScope.Trash).capabilities)
  }

  // The locked folder

  private suspend fun <T> never(what: String, of: suspend () -> T?) {
    repeat(20) {
      assertNull(what, of())
      kotlinx.coroutines.delay(10)
    }
  }

  private fun TimelineSource.photos() = (state.value as? TimelineState.Ready)?.snapshot

  @Test
  fun `the locked folder is closed until it is opened, whoever asks`() = scene {
    world.asset("secret", visibility = "locked")
    val source = open(TimelineScope.Locked)
    val row = RowKey(0, world.db.read { long("SELECT row_key FROM remote_asset") })
    never("nothing is read") { source.photos() }
    assertEquals(emptyList<Any>(), source.details(listOf(row)))
    lockedFolder.value = true
    assertEquals(row, source.until("secret").key(0))
    assertEquals(listOf(world.id("secret")), source.details(listOf(row)).map { it.ref.remote })
    assertEquals("and it is that folder's alone", emptyList<Any>(), open().details(listOf(row)))
  }

  @Test
  fun `closing it takes everything back at once, also where nobody looks`() = scene {
    world.asset("secret", visibility = "locked")
    lockedFolder.value = true
    val source = open(TimelineScope.Locked)
    val row = source.until("secret").key(0)
    lockedFolder.value = false
    assertEquals("not even a moment later", emptyList<Any>(), source.details(listOf(row)))
    withTimeout(5_000) { source.state.first { it == TimelineState.Loading } }
    world.asset("another", visibility = "locked")
    never("what comes meanwhile is not read") { source.photos() }
    lockedFolder.value = true
    assertEquals(2, withTimeout(5_000) { source.state.filterIsInstance<TimelineState.Ready>().first { it.snapshot.size == 2 } }.snapshot.size)
  }

  @Test
  fun `what a page showed last is not kept for one that comes back`() = scene {
    world.asset("secret", visibility = "locked")
    lockedFolder.value = true
    val source = open(TimelineScope.Locked)
    source.until("secret")
    // Longer than any other timeline is kept up to date without a page.
    kotlinx.coroutines.delay(5_500)
    lockedFolder.value = false
    withTimeout(5_000) { while (source.state.value != TimelineState.Loading) kotlinx.coroutines.delay(10) }
  }

  @Test
  fun `it closes with the session, also after a 401`() = scene {
    world.asset("secret", visibility = "locked")
    lockedFolder.value = true
    val source = open(TimelineScope.Locked)
    source.until("secret")
    session.value = SessionState.SignedOut
    withTimeout(5_000) { source.state.first { it == TimelineState.Loading } }
  }

  @Test
  fun `it follows photos that are locked and unlocked`() = scene {
    lockedFolder.value = true
    val source = open(TimelineScope.Locked)
    source.until()
    world.asset("a")
    world.asset("b")
    world.db.write(urgent = true) { patchVisibility(listOf(world.id("a")), "locked", 1) }
    source.until("a")
    open().until("b")
    world.db.write(urgent = true) { patchVisibility(listOf(world.id("a")), "timeline", 2) }
    source.until()
  }

  @Test
  fun `what is locked is known by what its pictures were kept under`() = scene {
    val photos = DatabaseLockedPhotos(world.db)
    world.asset("a", thumbHash = byteArrayOf(1, 2, 3))
    world.asset("theirs", owner = "peer")
    assertEquals(emptySet<Any>(), photos.rows.first())
    world.db.write(urgent = true) { patchVisibility(listOf(world.id("a")), "locked", 1) }
    val rows = photos.rows.first()
    val found = photos.details(rows).single()
    assertEquals(world.id("a") to listOf<Byte>(1, 2, 3), found.ref.remote to found.thumbHash!!.toList())
    assertTrue(photos.contains(world.id("a")))
    assertEquals(false, photos.contains(world.id("theirs")))
    assertEquals(false, photos.contains(world.id("nowhere")))
    world.asset("theirs", owner = "peer", visibility = "locked")
    val both = withTimeout(5_000) { photos.rows.first { it.size == 2 } }
    world.asset("theirs", owner = "peer")
    assertEquals("unlocked meanwhile", listOf(world.id("a")), photos.details(both).map { it.ref.remote })
  }
}
