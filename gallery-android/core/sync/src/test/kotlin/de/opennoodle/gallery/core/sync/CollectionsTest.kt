package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.Album
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionUploads
import de.opennoodle.gallery.core.api.MemberPermission
import de.opennoodle.gallery.core.api.MemberPreference
import de.opennoodle.gallery.core.api.PendingUpload
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerManagement
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.SpaceRemovalMessage
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.message
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.testing.conformance.LONG
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** What changes do to each other, to a sync under way, without the server and without a session. */
class CollectionsTest {
  @get:Rule val folder = TemporaryFolder()

  private fun id(name: String) = RemoteId.parse(SyncServerModel.id(name))!!
  private fun photo(name: String) = AssetRef(RowKey(0, name.hashCode().toLong()), id(name))
  private fun file(name: String) = DeviceKey("external_primary", "v1", name.hashCode().toLong())
  private fun deviceOnly(name: String) = AssetRef(RowKey(0, name.hashCode().toLong()), null, file(name))

  private inner class World(val model: SyncServerModel, val rig: Rig, uploads: CollectionUploads?, step: Int) {
    val app = CollectionRig(rig, uploads, step)
    val collections get() = app.collections

    /** As "PUT /albums/x/assets {…}". */
    val calls = CopyOnWriteArrayList<String>()
    var answer: (String) -> MockResponse = { SyncServerModel.json(JsonObject(emptyMap())) }

    init {
      model.other = { request ->
        val text = request.body?.utf8().orEmpty()
        val call = "${request.method} ${request.url.encodedPath.removePrefix("/api")}" + if (text.startsWith("{")) " $text" else ""
        calls += call
        answer(call)
      }
      runBlocking {
        rig.db.write {
          startSession(rig.session)
          upsert(RemoteTable.User, id("viewer"), "Viewer", "v@test.local", false, 0L, "primary")
          upsert(RemoteTable.RemoteAlbum, id("album"), "album", "", 1L, 1L, null, true, false, "desc")
          upsert(RemoteTable.RemoteAlbumUser, id("album"), id("viewer"), "owner")
          upsert(RemoteTable.SharedSpace, id("space"), "space", null, null, id("viewer"), null, null, true, true, null, 1L, 1L)
          upsert(RemoteTable.SharedSpaceMember, id("space"), id("viewer"), "owner", 0L, true)
        }
      }
    }

    suspend fun start(change: CollectionChange) = collections.start(change).await()
    suspend fun albums(): List<Album> = collections.albums.first()
    suspend fun albumName() = albums().single { it.id == id("album") }.name
    suspend fun count(table: String) = rig.db.read { long("SELECT count(*) FROM $table") }
    suspend fun inAlbum(): Set<RemoteId> = rig.db.read { query("SELECT asset_id FROM remote_album_asset WHERE album_id = ?1", id("album")) { it.id(0) }.toSet() }
    fun ids(call: String) = Json.parseToJsonElement(call.substring(call.indexOf('{'))).jsonObject.getValue("ids").jsonArray.map { RemoteId.parse(it.jsonPrimitive.content)!! }

    /** The server adds what it is asked to, apart from [refused]. */
    fun adds(refused: Map<String, String> = emptyMap()): (String) -> MockResponse = { call ->
      val errors = refused.mapKeys { id(it.key) }
      SyncServerModel.json(JsonArray(ids(call).map { asset -> errors[asset]?.let { data("id" to "$asset", "success" to false, "error" to it) } ?: data("id" to "$asset", "success" to true) }))
    }
  }

  private fun world(uploads: CollectionUploads? = null, step: Int = 500, block: suspend World.() -> Unit) = runBlocking {
    SyncServerModel().start().use { model ->
      Rig(folder.newFolder(), model.address, RemoteId.parse(model.userId)!!).use { rig ->
        withTimeout(LONGEST) { World(model, rig, uploads, step).block() }
      }
    }
  }

  private fun failed(code: Int, message: String = "no") = SyncServerModel.json(data("message" to message), code)

  // One after the other

  @Test
  fun `changes of one thing run in their order, of others beside them`() = world {
    val gate = CountDownLatch(1)
    answer = { call ->
      if ("first" in call) gate.await(LONG, TimeUnit.MILLISECONDS)
      SyncServerModel.json(JsonObject(emptyMap()))
    }
    val first = collections.start(CollectionChange.EditAlbum(id("album"), name = "first"))
    val second = collections.start(CollectionChange.EditAlbum(id("album"), name = "second"))
    assertTrue("another thing does not wait", start(CollectionChange.EditSpace(id("space"), name = "other")).isSuccess)
    assertFalse(second.isCompleted)
    gate.countDown()
    first.await()
    second.await()
    assertEquals(listOf("first", "second"), calls.filter { "albums" in it }.map { if ("first" in it) "first" else "second" })
    assertEquals("second", albumName())
  }

  @Test
  fun `a tap too many is one change, and to and fro are all of them`() = world {
    val gate = CountDownLatch(1)
    answer = {
      gate.await(LONG, TimeUnit.MILLISECONDS)
      SyncServerModel.json(JsonObject(emptyMap()))
    }
    val show = CollectionChange.ShowSpaceInTimeline(id("space"), true)
    val hide = CollectionChange.ShowSpaceInTimeline(id("space"), false)
    val first = collections.start(hide)
    assertSame(first, collections.start(hide))
    val back = collections.start(show)
    val again = collections.start(hide)
    assertNotSame("it was changed back since", first, again)
    val create = CollectionChange.CreateAlbum("New")
    assertSame(collections.start(create), collections.start(create))
    val add = collections.add(CollectionTarget.Album(id("album")), listOf(photo("a")))
    assertSame(add, collections.add(CollectionTarget.Album(id("album")), listOf(photo("a"))))
    assertNotSame(add, collections.add(CollectionTarget.Album(id("album")), listOf(photo("b"))))
    gate.countDown()
    again.await()
    assertTrue(back.isCompleted)
    assertEquals(listOf(false, true, false), calls.filter { "timeline" in it }.map { "true" in it })
    assertEquals(false, collections.spaces.first().single().showsInTimeline)
    assertNotSame("once it is done it can be done again", first, collections.start(hide))
  }

  /** The path says the sender's own, and only what was chosen is sent: the server leaves the other choices as they are. */
  @Test
  fun `a choice for oneself is sent alone, and nothing here changes`() = world {
    for (choice in MemberPreference.entries) for (on in listOf(true, false)) {
      assertTrue(start(CollectionChange.SetMemberPreference(id("space"), choice, on)).isSuccess)
      assertEquals("PATCH /shared-spaces/${id("space")}/members/me/preferences {\"${choice.wire}\":$on}", calls.last { "preferences" in it })
    }
    assertEquals(true, collections.spaces.first().single().showsInTimeline)
  }

  @Test
  fun `it goes on when whoever asked is gone`() = world {
    val gate = CountDownLatch(1)
    answer = {
      gate.await(LONG, TimeUnit.MILLISECONDS)
      SyncServerModel.json(JsonObject(emptyMap()))
    }
    val screen = rig.scope.async { collections.start(CollectionChange.EditAlbum(id("album"), name = "later")).await() }
    while (calls.isEmpty()) delay(5)
    screen.cancel()
    gate.countDown()
    while (albumName() != "later") delay(10)
  }

  // Confirmed and not

  @Test
  fun `nothing shows before the server has confirmed it, nor when it refuses`() = world {
    for ((answer, error) in listOf(
      failed(403) to AppError.Forbidden, failed(404, "gone") to AppError.Gone, failed(404, "Cannot PATCH /x") to AppError.Unsupported,
      failed(400, "why") to AppError.Validation("why"), failed(500) to AppError.Unreachable,
    )) {
      this.answer = { answer }
      for (change in listOf(
        CollectionChange.EditAlbum(id("album"), name = "x"), CollectionChange.CreateAlbum("x"), CollectionChange.AddAlbumUsers(id("album"), listOf(id("ben"))),
        CollectionChange.EditSpace(id("space"), name = "x"), CollectionChange.CreateSpace("x"), CollectionChange.ShowSpaceInTimeline(id("space"), false),
        CollectionChange.SetMemberPreference(id("space"), MemberPreference.ShareFavorites, true),
        CollectionChange.AddSpaceMembers(id("space"), listOf(id("ben"))), CollectionChange.SetSpaceRole(id("space"), id("viewer"), SpaceRole.Viewer),
        CollectionChange.LinkAlbums(id("space"), listOf(id("album"))), CollectionChange.CreateFolder(id("space"), "x"),
        CollectionChange.SetMemberPermission(id("space"), MemberPermission.EditorsAddMembers, true),
      )) {
        val result = start(change)
        assertEquals("$change", error, result.error)
        assertFalse(result.isSuccess)
        assertNull(result.created)
      }
      assertEquals("album", albumName())
      assertEquals(listOf(1L, 1L, 1L, 1L, 0L, 0L, 0L), listOf("remote_album", "remote_album_user", "shared_space", "shared_space_member", "shared_space_album_link", "shared_space_album_folder", "patch").map { count(it) })
      assertEquals(true, collections.spaces.first().single().let { it.role == SpaceRole.Owner && it.showsInTimeline })
    }
  }

  @Test
  fun `a refusal asks for a sync, because what is here may be old, and no server asks for none`() = world {
    answer = { failed(403) }
    start(CollectionChange.EditAlbum(id("album"), name = "x"))
    assertEquals(1, app.sync.asked.get())
    answer = { failed(500) }
    start(CollectionChange.EditAlbum(id("album"), name = "x"))
    assertEquals(1, app.sync.asked.get())
    answer = { SyncServerModel.json(JsonObject(emptyMap())) }
    start(CollectionChange.EditAlbum(id("album"), name = "x"))
    assertEquals(2, app.sync.asked.get())
  }

  @Test
  fun `what is gone already was to go`() = world {
    answer = { failed(404, "gone") }
    for (change in listOf(CollectionChange.DeleteAlbum(id("album")), CollectionChange.UnlinkAlbum(id("space"), id("album")), CollectionChange.DeleteSpace(id("space")))) {
      assertTrue("$change", start(change).isSuccess)
    }
    assertEquals(0, albums().size)
    assertEquals(0, collections.spaces.first().size)
  }

  @Test
  fun `an answer that cannot be read is no failure, and the next sync tells`() = world {
    answer = { MockResponse.Builder().code(201).addHeader("Content-Type", "application/json").body("[]").build() }
    for (change in listOf(CollectionChange.CreateAlbum("x"), CollectionChange.CreateSpace("x"), CollectionChange.CreateFolder(id("space"), "x"))) {
      val result = start(change)
      assertTrue("$change ${result.error}", result.isSuccess)
      assertNull(result.created)
    }
    assertEquals(3, app.sync.asked.get())
    assertEquals(AppError.Unreachable, start(CollectionChange.CreateSpaceAlbum(id("space"), "x")).error)
  }

  @Test
  fun `a captive portal's page is no answer`() = world {
    answer = { MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<html>").build() }
    assertEquals(AppError.Unreachable, start(CollectionChange.EditAlbum(id("album"), name = "x")).error)
    assertEquals("album", albumName())
  }

  // Pinning (specs/2026-12-15-native-album-pinning-design.md)

  /** "album" was changed last, so it leads the list until "beta" is pinned. */
  private suspend fun World.pinWorld() = rig.db.write {
    upsert(RemoteTable.RemoteAlbum, id("beta"), "beta", "", 1L, 0L, null, true, false, "desc")
    upsert(RemoteTable.RemoteAlbumUser, id("beta"), id("viewer"), "owner")
  }

  private suspend fun World.order() = de.opennoodle.gallery.core.api.sortAlbums(albums(), de.opennoodle.gallery.core.api.AlbumSortMode.LastModified).map { it.name }

  @Test
  fun `a pinned album is written to the server, then here, and leads the list at once`() = world {
    pinWorld()
    assertEquals(listOf("album", "beta"), order())
    assertTrue(start(CollectionChange.EditAlbum(id("beta"), isPinned = true)).isSuccess)
    assertEquals("PATCH /albums/${id("beta")} {\"isPinned\":true}", calls.single())
    assertTrue(albums().single { it.id == id("beta") }.isPinned)
    assertEquals(listOf("beta", "album"), order())
    assertTrue(start(CollectionChange.EditAlbum(id("beta"), isPinned = false)).isSuccess)
    assertEquals("PATCH /albums/${id("beta")} {\"isPinned\":false}", calls.last())
    assertEquals(listOf("album", "beta"), order())
  }

  @Test
  fun `a pin the server refuses leaves the album and the list as they were`() = world {
    pinWorld()
    for (refusal in listOf(failed(400, "Album not found"), failed(403), failed(500))) {
      answer = { refusal }
      assertFalse(start(CollectionChange.EditAlbum(id("beta"), isPinned = true)).isSuccess)
      assertFalse(albums().single { it.id == id("beta") }.isPinned)
      assertEquals(listOf("album", "beta"), order())
    }
  }

  @Test
  fun `a space's new cover is sent as its thumbnail and shows uncropped once the server took it`() = world {
    rig.db.write { execute("UPDATE shared_space SET thumbnail_crop_y = 40 WHERE id = ?1", id("space")) }
    assertTrue(start(CollectionChange.EditSpace(id("space"), cover = id("a"))).isSuccess)
    assertEquals("PATCH /shared-spaces/${id("space")} {\"thumbnailAssetId\":\"${id("a")}\"}", calls.last())
    val (cover, crop) = rig.db.read { query("SELECT thumbnail_asset_id, thumbnail_crop_y FROM shared_space WHERE id = ?1", id("space")) { it.id(0) to it.longOrNull(1) }.single() }
    assertEquals(id("a"), cover)
    assertNull(crop)
    // Nothing else is touched by a change of name.
    start(CollectionChange.EditSpace(id("space"), name = "x"))
    assertEquals("PATCH /shared-spaces/${id("space")} {\"name\":\"x\"}", calls.last())
  }

  // Several at once

  @Test
  fun `of several members and albums one that is refused takes no other with it`() = world {
    answer = { call -> if ("${id("b")}" in call) failed(400, "already") else SyncServerModel.json(data("role" to "viewer"), 201) }
    val members = start(CollectionChange.AddSpaceMembers(id("space"), listOf("a", "b", "c").map(::id)))
    assertEquals(listOf(id("a"), id("c")), members.done)
    assertEquals(mapOf(id("b") to AppError.Validation("already")), members.failed)
    assertNull(members.error)
    assertFalse(members.isSuccess)
    assertEquals(3L, count("shared_space_member"))
    val linked = start(CollectionChange.LinkAlbums(id("space"), listOf("a", "b", "c").map(::id), id("folder")))
    assertEquals(listOf(id("a"), id("c")), linked.done)
    assertEquals(2L, count("shared_space_album_link"))
    assertTrue("all at the place that was asked for", calls.filter { "PUT" in it }.size == 3)
  }

  @Test
  fun `when the server goes away in between, the rest is not tried`() = world {
    answer = { call -> if ("${id("b")}" in call) failed(503) else SyncServerModel.json(data("role" to "viewer"), 201) }
    val result = start(CollectionChange.AddSpaceMembers(id("space"), listOf("a", "b", "c").map(::id)))
    assertEquals(listOf(id("a")), result.done)
    assertEquals(setOf(id("b"), id("c")), result.failed.keys)
    assertEquals(2, calls.size)
  }

  @Test
  fun `an empty list is nothing to do`() = world {
    assertTrue(start(CollectionChange.LinkAlbums(id("space"), emptyList())).isSuccess)
    assertTrue(collections.add(CollectionTarget.Space(id("space")), emptyList()).await().isSuccess)
    assertEquals(0, calls.size)
  }

  @Test
  fun `an album made in a space stays when it could not be linked, and is said to`() = world {
    answer = { call -> if ("POST" in call) SyncServerModel.json(data("id" to "${id("new")}", "albumName" to "New", "createdAt" to "2026-01-01T00:00:00.000Z"), 201) else failed(403) }
    val result = start(CollectionChange.CreateSpaceAlbum(id("space"), "New", id("folder")))
    assertEquals(id("new"), result.created)
    assertEquals(AppError.Forbidden, result.error)
    assertEquals(setOf("album", "New"), albums().map { it.name }.toSet())
    assertEquals(0L, count("shared_space_album_link"))
    assertTrue("into the folder", rig.logged.none { "Bug" in it })
    answer = { call -> if ("POST" in call) failed(500) else SyncServerModel.json(JsonObject(emptyMap())) }
    val none = start(CollectionChange.CreateSpaceAlbum(id("space"), "Another"))
    assertNull(none.created)
    assertEquals("not linked either", 1, calls.count { "PUT" in it })
  }

  // Photos

  @Test
  fun `photos go in steps, each with its answer, and a duplicate is no failure`() = world(step = 2) {
    answer = adds(mapOf("b" to "duplicate", "c" to "no_permission", "d" to "not_found", "e" to "unknown"))
    val photos = listOf("a", "b", "c", "d", "e").map(::photo)
    val result = collections.add(CollectionTarget.Album(id("album")), photos).await()
    assertEquals(listOf(2, 2, 1), calls.map { ids(it).size })
    assertEquals(listOf(id("a")), result.added)
    assertEquals(listOf(id("b")), result.already)
    assertEquals(mapOf(id("c") to AppError.Forbidden, id("d") to AppError.Gone, id("e") to AppError.Validation("unknown")), result.failed)
    assertEquals(photos.drop(2), result.left)
    assertEquals(setOf(id("a")), inAlbum())
  }

  @Test
  fun `a step that fails stops there, and what went before is there`() = world(step = 2) {
    val add = adds()
    answer = { call -> if (id("c") in ids(call)) failed(500) else add(call) }
    val photos = listOf("a", "b", "c", "d", "e", "f").map(::photo)
    val result = collections.add(CollectionTarget.Album(id("album")), photos).await()
    assertEquals(listOf("a", "b").map(::id), result.added)
    assertEquals(photos.drop(2), result.left)
    assertEquals(AppError.Unreachable, result.error)
    assertEquals(2, calls.size)
    assertEquals(setOf(id("a"), id("b")), inAlbum())
    answer = add
    val rest = collections.add(CollectionTarget.Album(id("album")), result.left).await()
    assertTrue(rest.isSuccess)
    assertEquals(6, inAlbum().size)
  }

  @Test
  fun `one the server says nothing of is not taken for done`() = world {
    answer = { SyncServerModel.json(JsonArray(listOf(data("id" to "${id("a")}", "success" to true)))) }
    val result = collections.add(CollectionTarget.Album(id("album")), listOf(photo("a"), photo("b"))).await()
    assertEquals(listOf(id("a")), result.added)
    assertEquals(listOf(photo("b")), result.left)
  }

  private class Uploads(val taken: (DeviceKey) -> Boolean = { true }) : CollectionUploads {
    val asked = CopyOnWriteArrayList<Pair<Set<DeviceKey>, CollectionTarget>>()
    override suspend fun request(files: Collection<DeviceKey>, into: CollectionTarget): Set<DeviceKey> {
      asked += files.toSet() to into
      return files.filterTo(HashSet(), taken)
    }

    override fun pending(into: CollectionTarget): Flow<List<PendingUpload>> = flowOf(asked.filter { it.second == into }.flatMap { it.first }.map { PendingUpload(it, "x", 0.5, null) })
    override suspend fun retry(into: CollectionTarget) = Unit
    override suspend fun dismissFailed(into: CollectionTarget) = Unit
  }

  @Test
  fun `what is only on this phone is uploaded into the same place, the rest added at once`() {
    for (target in listOf(CollectionTarget.Album(id("album")), CollectionTarget.Space(id("space")), CollectionTarget.SpaceAlbum(id("space"), id("album")))) {
      val uploads = Uploads()
      world(uploads) {
        if (target !is CollectionTarget.Space) answer = adds()
        val result = collections.add(target, listOf(photo("a"), deviceOnly("x"), deviceOnly("y"))).await()
        assertTrue("${result.error}", result.isSuccess)
        assertEquals(listOf(id("a")), result.added)
        assertEquals(setOf(file("x"), file("y")), result.uploading.toSet())
        assertEquals(listOf(setOf(file("x"), file("y")) to target), uploads.asked)
        assertEquals(2, collections.pendingUploads(target).first().size)
      }
    }
  }

  @Test
  fun `only phone photos need nothing of the server now`() {
    val uploads = Uploads()
    world(uploads) {
      val result = collections.add(CollectionTarget.Space(id("space")), listOf(deviceOnly("x"))).await()
      assertTrue(result.isSuccess)
      assertEquals(0, calls.size)
    }
  }

  @Test
  fun `a file that is gone stays selected, as does what was refused`() {
    val uploads = Uploads { it != file("gone") }
    world(uploads) {
      answer = adds(mapOf("b" to "no_permission"))
      val result = collections.add(CollectionTarget.Album(id("album")), listOf(photo("a"), photo("b"), deviceOnly("x"), deviceOnly("gone"))).await()
      assertEquals(listOf(photo("b"), deviceOnly("gone")), result.left)
      assertEquals(listOf(file("x")), result.uploading)
      assertFalse(result.isSuccess)
    }
  }

  @Test
  fun `nothing is uploaded for a space that takes nothing from the viewer`() {
    val uploads = Uploads()
    world(uploads) {
      answer = { failed(403) }
      val photos = listOf(photo("a"), deviceOnly("x"))
      val result = collections.add(CollectionTarget.Space(id("space")), photos).await()
      assertEquals(photos, result.left)
      assertEquals(0, uploads.asked.size)
    }
  }

  @Test
  fun `a new album takes photos of the phone, too`() {
    val uploads = Uploads()
    world(uploads) {
      answer = { SyncServerModel.json(data("id" to "${id("new")}", "albumName" to "New", "createdAt" to "2026-01-01T00:00:00.000Z"), 201) }
      val result = start(CollectionChange.CreateAlbum("New", assets = listOf(id("a")), device = listOf(file("x"))))
      assertTrue(result.isSuccess)
      assertEquals(listOf(setOf(file("x")) to CollectionTarget.Album(id("new"))), uploads.asked)
    }
    world {
      answer = { SyncServerModel.json(data("id" to "${id("new")}", "albumName" to "New", "createdAt" to "2026-01-01T00:00:00.000Z"), 201) }
      val result = start(CollectionChange.CreateAlbum("New", device = listOf(file("x"))))
      assertEquals(id("new"), result.created)
      assertFalse("nobody uploads it", result.isSuccess)
    }
  }

  @Test
  fun `without an uploader what is only on this phone stays selected`() = world {
    val result = collections.add(CollectionTarget.Space(id("space")), listOf(deviceOnly("x"))).await()
    assertEquals(listOf(deviceOnly("x")), result.left)
    assertEquals(0, collections.pendingUploads(CollectionTarget.Space(id("space"))).first().size)
  }

  @Test
  fun `a whole selection goes into a space in one request, and more than it takes in several`() = world {
    answer = { MockResponse.Builder().code(204).build() }
    val many = List(1_201) { id("photo $it") }
    val result = collections.addToSpace(id("space"), many)
    assertEquals(1_201, result.done.size)
    assertEquals(1, calls.size)
    assertEquals(1_201L, count("shared_space_asset"))
  }

  // Removal (`space_removal_test.dart`)

  private fun World.removing(removed: List<String>, albums: () -> MockResponse): (String) -> MockResponse = { call ->
    if ("linked-albums" in call) albums() else SyncServerModel.json(JsonArray(removed.map { JsonPrimitive("${id(it)}") }))
  }

  @Test
  fun `a removal says what went, and asks why only where something stayed`() = world {
    answer = removing(listOf("a", "b", "sibling")) { failed(500) }
    val all = collections.removeFromSpace(id("space"), listOf(id("a"), id("b")))
    assertEquals(3 to 0, all.removed.size to all.kept)
    assertEquals(1, calls.size)
    assertEquals(SpaceRemovalMessage.Removed(3), all.message)

    answer = removing(listOf("a")) { SyncServerModel.json(JsonArray(listOf("Trip", "Alps", "Trip").map { data("albumId" to it, "albumName" to it) }), 201) }
    assertEquals(SpaceRemovalMessage.KeptByAlbums(2, listOf("Trip", "Alps")), collections.removeFromSpace(id("space"), listOf("a", "b", "c").map(::id)).message)
    assertEquals("""{"assetIds":["${id("b")}","${id("c")}"]}""", calls.last().substringAfter("linked-albums "))

    answer = removing(emptyList()) { SyncServerModel.json(JsonArray(emptyList()), 201) }
    assertEquals(SpaceRemovalMessage.KeptByLibrary(1), collections.removeFromSpace(id("space"), listOf(id("a"))).message)

    answer = removing(emptyList()) { failed(500) }
    assertEquals(SpaceRemovalMessage.Kept, collections.removeFromSpace(id("space"), listOf(id("a"))).message)

    answer = { failed(403) }
    val refused = runCatching { collections.removeFromSpace(id("space"), listOf(id("a"))) }.exceptionOrNull()
    assertEquals(AppError.Forbidden, (refused as AppException).error)
  }

  // Lists

  @Test
  fun `each change reads again what it changed on the server`() = world {
    val read = HashMap<String, Int>()
    fun list(topic: String) = app.registry.get(topic, setOf(topic), kotlinx.serialization.serializer<String>()) {
      synchronized(read) { read[topic] = (read[topic] ?: 0) + 1 }
      de.opennoodle.gallery.core.api.Page("x")
    }
    val topics = listOf("spaces", "space", "members", "activity").map { if (it == "spaces") it else "$it:${id("space")}" } + "links:${id("album")}"
    val jobs = topics.map { topic -> list(topic).let { rig.scope.async { it.state.collect { } } } }
    while (synchronized(read) { read.size } < 5) delay(5)
    answer = { SyncServerModel.json(JsonObject(emptyMap())) }
    suspend fun reads(change: CollectionChange, vararg expected: Int) {
      synchronized(read) { read.clear() }
      start(change)
      withTimeout(LONG) { while (synchronized(read) { topics.map { read[it] ?: 0 } } != expected.toList()) delay(5) }
      delay(50)
      assertEquals("$change", expected.toList(), synchronized(read) { topics.map { read[it] ?: 0 } })
    }
    reads(CollectionChange.EditAlbum(id("album"), name = "x"), 0, 0, 0, 0, 0)
    reads(CollectionChange.EditSpace(id("space"), name = "x"), 1, 1, 0, 1, 0)
    reads(CollectionChange.SetSpaceRole(id("space"), id("ben"), SpaceRole.Editor), 1, 1, 1, 1, 0)
    reads(CollectionChange.SetMemberPermission(id("space"), MemberPermission.EditorsAddMembers, null), 1, 1, 0, 0, 0)
    reads(CollectionChange.UnlinkAlbum(id("space"), id("album")), 1, 1, 0, 1, 1)
    reads(CollectionChange.LeaveSpace(id("space")), 1, 0, 0, 0, 0)
    jobs.forEach { it.cancel() }
  }

  @Test
  fun `a space shows what the server said of it, and one that is not synced only until all is`() = world {
    val list = app.lists.spaces.current
    list.value = ServerListState(
      listOf(
        ServerSpace(id("space"), "old name", id("viewer"), newPhotos = 12, lastContributor = "Anna"),
        ServerSpace(id("new"), "New", id("ben"), members = listOf(ServerMember(id("viewer"), "Me", role = "editor"))),
      ),
      1,
    )
    val both = collections.spaces.first().associateBy { it.name }
    assertEquals(setOf("space", "New"), both.keys)
    assertEquals(12 to "Anna", both.getValue("space").let { it.newPhotos to it.lastContributor })
    assertEquals(SpaceRole.Editor, both.getValue("New").role)
    assertEquals("New", collections.space(id("new")).first()?.name)
    app.lists.space(id("space")).current.value = ServerListState(ServerSpace(id("space"), "x", id("viewer"), management = ServerManagement(canAddMembers = true)), 1)
    app.lists.members(id("space")).current.value = ServerListState(listOf(ServerMember(id("viewer"), "Me", contributions = 4)), 1)
    val one = collections.space(id("space")).first()!!
    assertTrue(one.management!!.canAddMembers)
    assertEquals(listOf(4), one.members.map { it.contributions })
    assertEquals(12, one.newPhotos)
    app.sync.status.value = SyncStatus(completedAt = 1)
    assertEquals(listOf("space"), collections.spaces.first().map { it.name })
    assertNull(collections.space(id("new")).first())
  }

  // Without the server, and without a session

  @Test
  fun `without the server everything is there to look at, and a change fails without being kept`() = world {
    model.web.close()
    assertEquals("album", albumName())
    assertEquals(listOf("space"), collections.spaces.first().map { it.name })
    assertEquals("album", collections.album(id("album")).first()!!.album.name)
    for (change in listOf(CollectionChange.EditAlbum(id("album"), name = "x"), CollectionChange.CreateAlbum("x"), CollectionChange.LeaveSpace(id("space")))) {
      assertEquals(AppError.Unreachable, start(change).error)
    }
    val photos = listOf(photo("a"), deviceOnly("x"))
    val result = collections.add(CollectionTarget.Album(id("album")), photos).await()
    assertEquals(photos, result.left)
    assertEquals("album", albumName())
    assertEquals(0L, count("patch"))
    assertEquals(0, app.sync.asked.get())
    assertNull(collections.hidePreview(id("space")))
  }

  @Test
  fun `nobody signed in has nothing and changes nothing`() = world {
    rig.sessions.signOut()
    assertEquals(0, albums().size)
    assertEquals(0, collections.spaces.first().size)
    assertNull(collections.album(id("album")).first())
    assertEquals(0, collections.rowsOf(id("album")).size)
    assertEquals(AppError.Unauthorized, start(CollectionChange.CreateAlbum("x")).error)
    assertEquals(AppError.Unauthorized, collections.add(CollectionTarget.Space(id("space")), listOf(photo("a"))).await().error)
    val refused = runCatching { collections.removeFromSpace(id("space"), listOf(id("a"))) }.exceptionOrNull()
    assertEquals(AppError.Unauthorized, (refused as AppException).error)
    assertEquals(0, calls.size)
  }

  @Test
  fun `an answer of a session that is over changes nothing`() = world {
    val gate = CountDownLatch(1)
    answer = {
      gate.await(LONG, TimeUnit.MILLISECONDS)
      SyncServerModel.json(JsonObject(emptyMap()))
    }
    val change = collections.start(CollectionChange.EditAlbum(id("album"), name = "late"))
    while (calls.isEmpty()) delay(5)
    val other = rig.scope.async {
      rig.sessions.signIn(AccountKey(id("ben"), "there"), SessionSecret("${model.address}", "token", SignedInUser("Ben", "b@test.local")))
    }
    delay(50)
    gate.countDown()
    val session: Session = other.await()
    rig.db.write {
      startSession(session)
      upsert(RemoteTable.RemoteAlbum, id("album"), "ben's", "", 1L, 1L, null, true, false, "desc")
    }
    runCatching { change.await() }
    assertEquals("ben's", rig.db.read { single("SELECT name FROM remote_album") { it.text(0) } })
  }

  // While a sync is under way

  private fun World.stream() = model.streams as SyncServerModel.Model

  private fun World.serves(name: String = "album") = stream().put(
    "AlbumV2", data(
      "id" to "${id("album")}", "name" to name, "description" to "", "createdAt" to "2026-01-01T00:00:00.000Z", "updatedAt" to "2026-01-01T00:00:00.000Z",
      "thumbnailAssetId" to null, "isActivityEnabled" to true, "order" to "desc",
    ),
  )

  /** Opens a stream, changes something, and lets the stream speak: what it says is from before. */
  private suspend fun World.duringSync(change: suspend () -> Unit) {
    val latch = model.holdStreams()
    val sync = rig.scope.async { rig.sync() }
    while (model.held == 0) delay(5)
    change()
    model.holdStreams(null)
    latch.countDown()
    sync.await()
  }

  @Test
  fun `a sync that was under way does not take back a name, and the next one brings the server's`() = world {
    serves("album")
    stream().put("AlbumUserV1", data("albumId" to "${id("album")}", "userId" to "${id("viewer")}", "role" to "owner"), "albumId", "userId")
    duringSync { start(CollectionChange.EditAlbum(id("album"), name = "mine")) }
    assertEquals("mine", albumName())
    serves("mine")
    rig.sync()
    assertEquals("mine", albumName())
    serves("theirs")
    rig.sync()
    collections.albums.first { it.single().name == "theirs" }
    assertEquals(0L, count("patch"))
  }

  @Test
  fun `nor a deletion, nor a photo, nor a leaving`() = world {
    serves()
    val owner = data("albumId" to "${id("album")}", "userId" to "${id("viewer")}", "role" to "owner")
    stream().put("AlbumUserV1", owner, "albumId", "userId")
    rig.sync()
    val link = data("albumId" to "${id("album")}", "assetId" to "${id("a")}")
    answer = adds()
    stream().remove("AlbumToAssetDeleteV1", link) { _, row -> row == link }
    duringSync { collections.add(CollectionTarget.Album(id("album")), listOf(photo("a"))).await() }
    assertEquals("an old removal", setOf(id("a")), inAlbum())
    stream().put("AlbumToAssetV1", link, "albumId", "assetId")
    rig.sync()
    assertEquals(setOf(id("a")), inAlbum())
    assertEquals(0L, count("patch"))

    answer = { MockResponse.Builder().code(204).build() }
    serves("renamed elsewhere")
    duringSync { start(CollectionChange.DeleteAlbum(id("album"))) }
    assertEquals(0, albums().size)
    stream().remove("AlbumDeleteV1", data("albumId" to "${id("album")}")) { _, row -> row["id"]?.jsonPrimitive?.content == "${id("album")}" || row["albumId"]?.jsonPrimitive?.content == "${id("album")}" }
    rig.sync()
    assertEquals(0, albums().size)
    assertEquals(0L, count("patch"))
    assertEquals(0L, count("remote_album_asset"))
  }

  @Test
  fun `tagging an album makes the new tags first, and sends only what there is`() = world {
    val (album, trips, new) = Triple(id("album"), id("trips"), id("new"))
    answer = { call -> SyncServerModel.json(if (call.startsWith("PUT /tags {")) JsonArray(listOf(data("id" to "$new", "value" to "New"))) else JsonObject(emptyMap())) }
    assertTrue(start(CollectionChange.TagAlbum(album, setOf(trips), setOf("New"))).isSuccess)
    assertEquals(listOf("""PUT /tags {"tags":["New"]}""", """PUT /tags/albums {"albumIds":["$album"],"tagIds":["$trips","$new"]}"""), calls.toList())
    calls.clear()
    assertTrue(start(CollectionChange.TagAlbum(album, remove = setOf(trips))).isSuccess)
    assertEquals(listOf("""DELETE /tags/albums {"albumIds":["$album"],"tagIds":["$trips"]}"""), calls.toList())
    assertEquals("no photo of it is touched", 0L, count("remote_album_asset"))
  }
}
