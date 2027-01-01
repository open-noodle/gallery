package de.opennoodle.gallery.testing.conformance

import de.opennoodle.gallery.core.api.AlbumLink
import de.opennoodle.gallery.core.api.AlbumTag
import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionLists
import de.opennoodle.gallery.core.api.CollectionTarget
import de.opennoodle.gallery.core.api.CollectionsPort
import de.opennoodle.gallery.core.api.MapFilter
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerMember
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.ServerSpace
import de.opennoodle.gallery.core.api.ServerUser
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.SpaceActivity
import de.opennoodle.gallery.core.api.SyncStatusPort
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AlbumRole
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AssetRef
import de.opennoodle.gallery.core.model.GeoPoint
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.RowKey
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.id
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.json
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import mockwebserver3.MockResponse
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

interface CollectionCoreUnderTest : AutoCloseable {
  val session: SessionPort
  val sync: SyncStatusPort
  val collections: CollectionsPort
}

/** A server's lists, as a test says them. */
class SaidLists : CollectionLists {
  class Said<T> : ServerList<T> {
    val current = MutableStateFlow(ServerListState<T>())
    override val state: StateFlow<ServerListState<T>> = current
    override suspend fun refresh(): AppError? = null
    override suspend fun loadMore(): AppError? = null
    override suspend fun patch(change: (T) -> T) = Unit
  }

  private val all = HashMap<String, Said<*>>()

  @Suppress("UNCHECKED_CAST")
  private fun <T> of(key: String) = all.getOrPut(key) { Said<T>() } as Said<T>

  override val spaces = Said<List<ServerSpace>>()
  override val users = Said<List<ServerUser>>()
  override val albumTags = Said<List<AlbumTag>>()
  override fun space(id: RemoteId): Said<ServerSpace> = of("space $id")
  override fun members(space: RemoteId): Said<List<ServerMember>> = of("members $space")
  override fun activity(space: RemoteId): Said<List<SpaceActivity>> = of("activity $space")
  override fun people(space: RemoteId?, filter: PeopleFilter): Said<List<ServerPerson>> = of("people $space $filter")
  override fun person(space: RemoteId, id: RemoteId): Said<ServerPerson> = of("person $space $id")
  override fun photosOf(space: RemoteId, person: RemoteId): Said<List<RemoteId>> = of("photos $space $person")
  override fun albumLinks(album: RemoteId): Said<List<AlbumLink>> = of("links $album")
}

/** Albums and spaces: what a stream brings is listed, what the user changes shows once the server has confirmed it, and stays. */
abstract class CollectionConformance {
  @get:Rule val folder = TemporaryFolder()

  protected abstract fun core(folder: File, server: HttpUrl, lists: SaidLists): CollectionCoreUnderTest

  protected class Scene(val server: SyncServerModel, val core: CollectionCoreUnderTest, val lists: SaidLists) {
    private val model get() = server.streams as SyncServerModel.Model
    private val at = "2024-01-01T12:00:00.000Z"
    val collections get() = core.collections
    var answer: (String) -> MockResponse = { json(JsonObject(emptyMap())) }

    init {
      server.other = { request -> answer("${request.method} ${request.url.encodedPath.removePrefix("/api")}") }
    }

    fun ref(name: String) = RemoteId.parse(id(name))!!
    fun photo(name: String) = AssetRef(RowKey(0, name.hashCode().toLong()), ref(name))

    suspend fun signIn() = core.session.signIn(AccountKey(ref("viewer"), "here"), SessionSecret("${server.address}", "token", SignedInUser("viewer", "v@test.local")))

    fun user(name: String) = model.put("UserV1", data("id" to id(name), "name" to name, "email" to "$name@test.local", "hasProfileImage" to false, "profileChangedAt" to at))

    fun photoOf(name: String, owner: String = "viewer", visibility: String = "timeline", type: String = if (owner == "viewer") "AssetV2" else "SharedSpaceAlbumAssetCreateV1") = model.put(
      type,
      data(
        "id" to id(name), "checksum" to java.util.Base64.getEncoder().encodeToString(name.toByteArray()), "originalFileName" to name, "type" to "IMAGE", "visibility" to visibility,
        "ownerId" to id(owner), "isFavorite" to false, "isEdited" to false, "fileCreatedAt" to at, "fileModifiedAt" to at, "localDateTime" to at, "createdAt" to at,
      ),
    )

    fun taken(photo: String, city: String?, latitude: Double?, longitude: Double?, type: String = "AssetExifV1") =
      model.put(type, data("assetId" to id(photo), "city" to city, "latitude" to latitude, "longitude" to longitude), "assetId")

    fun partner(by: String, with: String, shown: Boolean = false) =
      model.put("PartnerV1", data("sharedById" to id(by), "sharedWithId" to id(with), "inTimeline" to shown), "sharedById", "sharedWithId")

    fun album(name: String, title: String = name, owner: String = "viewer", vararg photos: String) {
      model.put("AlbumV2", data("id" to id(name), "name" to title, "description" to "", "createdAt" to at, "updatedAt" to at, "isActivityEnabled" to true, "order" to "desc"))
      model.put("AlbumUserV1", data("albumId" to id(name), "userId" to id(owner), "role" to "owner"), "albumId", "userId")
      for (photo in photos) model.put("AlbumToAssetV1", data("albumId" to id(name), "assetId" to id(photo)), "albumId", "assetId")
    }

    fun person(name: String, title: String = name, hidden: Boolean = false, vararg on: String) {
      model.put("PersonV1", data("id" to id(name), "createdAt" to at, "updatedAt" to at, "ownerId" to id("viewer"), "name" to title, "isHidden" to hidden, "isFavorite" to false))
      for (photo in on) {
        model.put("AssetFaceV1", data("id" to id("$name on $photo"), "assetId" to id(photo), "personId" to id(name), "sourceType" to "machine-learning", "isVisible" to true))
      }
    }

    fun space(name: String, createdBy: String, role: String) {
      model.put(
        "SharedSpaceV1",
        data("id" to id(name), "name" to name, "createdById" to id(createdBy), "faceRecognitionEnabled" to true, "petsEnabled" to true, "createdAt" to at, "updatedAt" to at),
      )
      model.put("SharedSpaceMemberV1", data("spaceId" to id(name), "userId" to id("viewer"), "role" to role, "joinedAt" to at, "showInTimeline" to true), "spaceId", "userId")
    }

    fun inSpace(space: String, photo: String) = model.put("SharedSpaceToAssetV1", data("spaceId" to id(space), "assetId" to id(photo)), "spaceId", "assetId")

    fun linked(space: String, album: String, folder: String? = null) {
      model.put("SharedSpaceAlbumV1", data("id" to id(album), "name" to album, "createdAt" to at, "updatedAt" to at, "isActivityEnabled" to true, "order" to "desc"))
      model.put(
        "SharedSpaceAlbumLinkV1",
        data("spaceId" to id(space), "albumId" to id(album), "showInTimeline" to true, "folderId" to folder?.let { id(it) }, "createdAt" to at, "updatedAt" to at), "spaceId", "albumId",
      )
    }

    fun folder(name: String, space: String, parent: String? = null) = model.put(
      "SharedSpaceAlbumFolderV1", data("id" to id(name), "spaceId" to id(space), "parentId" to parent?.let { id(it) }, "name" to name, "createdAt" to at, "updatedAt" to at),
    )

    fun gone(type: String, data: JsonObject, vararg of: String) = model.remove(type, data) { _, row -> of.all { name -> row.values.any { it == data("x" to id(name)).getValue("x") } } }

    /** Opens a stream, changes something, and lets the stream speak: what it says is from before. */
    suspend fun duringSync(change: suspend () -> Unit) = coroutineScope {
      val latch = server.holdStreams()
      val sync = async { core.sync.sync() }
      while (server.held == 0) delay(5)
      change()
      server.holdStreams(null)
      latch.countDown()
      sync.await()
    }

    suspend fun <T> Flow<T>.until(what: (T) -> Boolean): T = withTimeout(LONG) { first(what) }
  }

  private fun scene(block: suspend Scene.() -> Unit) = runBlocking {
    SyncServerModel().start().use { server ->
      val lists = SaidLists()
      core(folder.newFolder(), server.address, lists).use { withTimeout(LONGEST) { Scene(server, it, lists).block() } }
    }
  }

  @Test
  fun `an album is listed as it was synced, and its locked photos count for nothing`() = scene {
    for (name in listOf("viewer", "ben")) user(name)
    photoOf("a")
    photoOf("secret", visibility = "locked")
    album("mine", "Alps", "viewer", "a", "secret")
    album("theirs", "Ben's", "ben")
    signIn()
    assertTrue(core.sync.sync())
    val albums = collections.albums.until { it.size == 2 }.associateBy { it.name }
    assertEquals(1, albums.getValue("Alps").photos)
    assertEquals(AlbumRole.Owner, albums.getValue("Alps").role)
    assertNull("not a member", albums.getValue("Ben's").role)
    assertEquals("ben", albums.getValue("Ben's").owner?.name)
    assertEquals(ref("a"), albums.getValue("Alps").cover?.ref?.remote)
  }

  @Test
  fun `a confirmed change shows at once, a refused one never`() = scene {
    album("album", "before")
    signIn()
    core.sync.sync()
    answer = { json(JsonObject(emptyMap()), 403) }
    assertEquals(AppError.Forbidden, collections.start(CollectionChange.EditAlbum(ref("album"), name = "no")).await().error)
    assertEquals("before", collections.albums.first().single().name)
    answer = { json(JsonObject(emptyMap())) }
    assertTrue(collections.start(CollectionChange.EditAlbum(ref("album"), name = "after")).await().isSuccess)
    collections.albums.until { it.single().name == "after" }
  }

  @Test
  fun `a sync under way takes nothing back, and the next one says how it is`() = scene {
    album("album", "before")
    signIn()
    core.sync.sync()
    album("album", "from before the change")
    duringSync { collections.start(CollectionChange.EditAlbum(ref("album"), name = "mine")).await() }
    assertEquals("mine", collections.albums.first().single().name)
    album("album", "theirs, later")
    core.sync.sync()
    collections.albums.until { it.single().name == "theirs, later" }
  }

  @Test
  fun `a deleted album does not come back with a sync that began before`() = scene {
    album("album")
    signIn()
    core.sync.sync()
    album("album", "again")
    answer = { MockResponse.Builder().code(204).build() }
    duringSync { assertTrue(collections.start(CollectionChange.DeleteAlbum(ref("album"))).await().isSuccess) }
    assertEquals(0, collections.albums.first().size)
    gone("AlbumDeleteV1", data("albumId" to id("album")), "album")
    core.sync.sync()
    assertEquals(0, collections.albums.first().size)
  }

  @Test
  fun `photos the server adds are in, those it refuses stay selected`() = scene {
    for (name in listOf("a", "b")) photoOf(name)
    album("album")
    signIn()
    core.sync.sync()
    answer = {
      json(JsonArray(listOf(data("id" to id("a"), "success" to true), data("id" to id("b"), "success" to false, "error" to "no_permission"))))
    }
    val result = collections.add(CollectionTarget.Album(ref("album")), listOf(photo("a"), photo("b"))).await()
    assertEquals(listOf(ref("a")), result.added)
    assertEquals(listOf(photo("b")), result.left)
    assertFalse(result.isSuccess)
    collections.albums.until { it.single().photos == 1 }
  }

  @Test
  fun `without the server everything is there to look at, and nothing is changed or kept for later`() = scene {
    album("album")
    signIn()
    core.sync.sync()
    server.web.close()
    assertEquals("album", collections.albums.first().single().name)
    val result = collections.start(CollectionChange.EditAlbum(ref("album"), name = "x")).await()
    assertEquals(AppError.Unreachable, result.error)
    assertEquals("album", collections.albums.first().single().name)
  }

  @Test
  fun `partners are listed each way, and showing one's photos is not undone by a sync that began before`() = scene {
    for (name in listOf("viewer", "ben", "eve")) user(name)
    photoOf("theirs", owner = "ben", type = "PartnerAssetV2")
    partner("viewer", "eve")
    partner("ben", "viewer")
    signIn()
    core.sync.sync()
    val partners = collections.partners.until { it.sharedBy.isNotEmpty() && it.sharedWith.isNotEmpty() }
    assertEquals(listOf("eve") to listOf("ben" to false), partners.sharedWith.map { it.user.name } to partners.sharedBy.map { it.user.name to it.inTimeline })
    partner("ben", "viewer")
    duringSync { assertTrue(collections.start(CollectionChange.ShowPartnerInTimeline(ref("ben"), true)).await().isSuccess) }
    assertEquals(true, collections.partners.first().sharedBy.single().inTimeline)
  }

  @Test
  fun `a partner that is added shows once confirmed, one that is removed does not come back`() = scene {
    for (name in listOf("viewer", "ben", "eve")) user(name)
    partner("viewer", "eve")
    signIn()
    core.sync.sync()
    answer = { json(JsonObject(emptyMap()), 400) }
    assertFalse(collections.start(CollectionChange.AddPartner(ref("ben"))).await().isSuccess)
    assertEquals(listOf("eve"), collections.partners.first().sharedWith.map { it.user.name })
    answer = { json(JsonObject(emptyMap()), 201) }
    assertTrue(collections.start(CollectionChange.AddPartner(ref("ben"))).await().isSuccess)
    collections.partners.until { partners -> partners.sharedWith.map { it.user.name } == listOf("ben", "eve") }
    partner("viewer", "eve")
    answer = { MockResponse.Builder().code(204).build() }
    duringSync { assertTrue(collections.start(CollectionChange.RemovePartner(ref("eve"))).await().isSuccess) }
    assertEquals(listOf("ben"), collections.partners.first().sharedWith.map { it.user.name })
  }

  @Test
  fun `places and markers are there without the server, and markers of partners where they are asked for`() = scene {
    for (name in listOf("viewer", "ben")) user(name)
    for (name in listOf("home", "away", "secret", "unknown")) photoOf(name, visibility = if (name == "secret") "locked" else "timeline")
    photoOf("bens", owner = "ben", type = "PartnerAssetV2")
    partner("ben", "viewer", shown = true)
    taken("home", "Berlin", 52.5, 13.4)
    taken("away", "Suva", -18.1, 178.4)
    taken("secret", "Geheim", 1.0, 1.0)
    taken("unknown", null, null, null)
    taken("bens", "Berlin", 52.6, 13.5, "PartnerAssetExifV1")
    signIn()
    assertTrue(core.sync.sync())
    server.web.close()
    val places = collections.places.list.until { it.size == 2 }
    assertEquals(mapOf("Berlin" to 2, "Suva" to 1), places.associate { it.city to it.photos })
    assertEquals(ref("home"), places.single { it.city == "Berlin" }.cover.ref.remote)
    assertEquals(GeoPoint(-18.1, 178.4), places.single { it.city == "Suva" }.at)
    assertEquals(2, collections.places.markers(MapFilter()).until { it.size > 0 }.size)
    val all = collections.places.markers(MapFilter(partners = true)).until { it.size > 0 }
    assertEquals(listOf("home", "away", "bens").map(::ref).toSet(), collections.places.details(List(all.size, all::row)).map { it.ref.remote }.toSet())
    assertEquals(1, (0 until all.size).count { !all.isOwn(it) })
    assertEquals(GeoPoint(52.5, 13.4), collections.places.locationOf(ref("home")))
    assertNull(collections.places.locationOf(ref("unknown")))
    core.session.signOut()
    collections.places.list.until { it.isEmpty() }
    collections.places.markers(MapFilter(partners = true)).until { it.size == 0 }
  }

  @Test
  fun `nothing is listed after signing out`() = scene {
    album("album")
    signIn()
    core.sync.sync()
    collections.albums.until { it.size == 1 }
    core.session.signOut()
    collections.albums.until { it.isEmpty() }
  }

  @Test
  fun `the viewer's own people are there without the server ever having listed them, and the hidden are not`() = scene {
    for (name in listOf("a", "b", "c")) photoOf(name)
    photoOf("secret", visibility = "locked")
    person("ann", "Ann", false, "a")
    person("often", "", false, "a", "b", "c")
    person("seldom", "", false, "a", "b", "secret")
    person("hidden", "Hidden", true, "a", "b", "c")
    signIn()
    assertTrue(core.sync.sync())
    assertEquals(listOf("ann", "often").map(::ref), collections.people.list(PeopleQuery()).until { it.people.size == 2 }.people.map { it.ref.id })
    lists.people(null).current.value = ServerListState(error = AppError.Unreachable)
    assertEquals(2, collections.people.list(PeopleQuery(filter = PeopleFilter.Pets)).also { lists.people(null, PeopleFilter.Pets).current.value = ServerListState(error = AppError.Unreachable) }
      .until { it.people.isNotEmpty() }.people.size)
  }

  @Test
  fun `a new name shows at once, and a sync under way takes it not back`() = scene {
    photoOf("a")
    person("ann", "Ann", false, "a")
    signIn()
    core.sync.sync()
    person("ann", "from before the change")
    duringSync { assertTrue(collections.start(CollectionChange.EditPerson(PersonRef(ref("ann")), "Anna")).await().isSuccess) }
    assertEquals("Anna", collections.people.person(PersonRef(ref("ann"))).first().person?.name)
    person("ann", "theirs, later")
    core.sync.sync()
    collections.people.person(PersonRef(ref("ann"))).until { it.person?.name == "theirs, later" }
  }

  @Test
  @Category(Fork::class)
  fun `one of a space is changed there, and the viewer's own of the same id is not`() = scene {
    photoOf("a")
    person("ann", "Ann", false, "a")
    space("space", "ben", "editor")
    signIn()
    core.sync.sync()
    val calls = ArrayList<String>()
    answer = { call ->
      synchronized(calls) { calls += call }
      json(JsonObject(emptyMap()))
    }
    lists.people(ref("space")).current.value = ServerListState(listOf(ServerPerson(ref("ann"), ref("space"), "Theirs")), 1)
    assertTrue(collections.start(CollectionChange.EditPerson(PersonRef(ref("ann"), ref("space")), "Anna")).await().isSuccess)
    assertEquals(listOf("PUT /shared-spaces/${ref("space")}/people/${ref("ann")}"), calls.filter { "people" in it })
    assertEquals("Anna", collections.people.list(PeopleQuery(), ref("space")).first().people.single().name)
    assertEquals("Ann", collections.people.person(PersonRef(ref("ann"))).first().person?.name)
  }

  @Test
  @Category(Fork::class)
  fun `a space is listed with its members, photos, albums and folders`() = scene {
    for (name in listOf("viewer", "ben")) user(name)
    photoOf("a")
    space("space", "ben", "editor")
    inSpace("space", "a")
    linked("space", "trip", "italy")
    folder("italy", "space", "2024")
    server.syncRequestTypes = null
    signIn()
    core.sync.sync()
    val space = collections.spaces.until { it.singleOrNull()?.albums == 1 }.single()
    assertEquals(listOf("space", 1, 1, SpaceRole.Editor, true), space.run { listOf(name, photos, albums, role, showsInTimeline) })
    val trip = collections.spaceAlbums(ref("space")).until { it.albums.isNotEmpty() }
    assertEquals("trip" to ref("italy"), trip.albums.single().let { it.name to it.folder })
    lists.spaces.current.value = ServerListState(listOf(ServerSpace(ref("space"), "x", ref("ben"), newPhotos = 2)), 1)
    assertEquals(2, collections.spaces.until { it.single().newPhotos != null }.single().newPhotos)
  }

  @Test
  @Category(Fork::class)
  fun `a space that is left is gone, whatever a sync under way still brings`() = scene {
    space("space", "ben", "viewer")
    signIn()
    core.sync.sync()
    collections.spaces.until { it.size == 1 }
    space("space", "ben", "editor")
    answer = { MockResponse.Builder().code(204).build() }
    duringSync { assertTrue(collections.start(CollectionChange.LeaveSpace(ref("space"))).await().isSuccess) }
    assertEquals(0, collections.spaces.first().size)
    gone("SharedSpaceDeleteV1", data("spaceId" to id("space")), "space")
    core.sync.sync()
    assertEquals(0, collections.spaces.first().size)
  }

  @Test
  @Category(Fork::class)
  fun `hiding a space from the timeline is not undone by a sync that began before`() = scene {
    space("space", "ben", "viewer")
    signIn()
    core.sync.sync()
    space("space", "ben", "viewer")
    duringSync { assertTrue(collections.start(CollectionChange.ShowSpaceInTimeline(ref("space"), false)).await().isSuccess) }
    assertEquals(false, collections.spaces.first().single().showsInTimeline)
  }
}
