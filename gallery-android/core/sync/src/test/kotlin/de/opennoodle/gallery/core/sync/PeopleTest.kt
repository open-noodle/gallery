package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.CollectionChange
import de.opennoodle.gallery.core.api.CollectionTopics
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleOrigin
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.PeopleSort
import de.opennoodle.gallery.core.api.PersonFace
import de.opennoodle.gallery.core.api.PersonRef
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerListState
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.SyncStatus
import de.opennoodle.gallery.core.api.TimelineScope
import de.opennoodle.gallery.core.api.UserPreferences
import de.opennoodle.gallery.core.db.RemoteAssetRow
import de.opennoodle.gallery.core.db.RemoteTable
import de.opennoodle.gallery.core.db.startSession
import de.opennoodle.gallery.core.db.upsert
import de.opennoodle.gallery.core.db.upsertAssets
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SaidLists
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import de.opennoodle.gallery.testing.conformance.SyncServerModel.Companion.data
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** `people_service_test.dart` (which endpoint a change goes to), `person_store_test.dart`, `person_timeline_provider_test.dart`, `person_edit_modals_refresh_test.dart`. */
class PeopleTest {
  @get:Rule val folder = TemporaryFolder()

  private fun id(name: String) = RemoteId.parse(SyncServerModel.id(name))!!

  private inner class World(model: SyncServerModel, val rig: Rig) {
    val app = CollectionRig(rig)
    val collections get() = app.collections
    val people get() = app.collections.people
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
          upsert(RemoteTable.Person, id("ann"), 0L, 7L, id("viewer"), "Ann", null, true, false, null, null)
          upsert(RemoteTable.Person, id("hidden"), 0L, 0L, id("viewer"), "Hidden", null, false, true, null, null)
          upsertAssets(listOf(photo("mine", "viewer"), photo("bens", "ben")), id("viewer"), 0, ZoneId.of("UTC"))
          for ((i, person) in listOf("ann", "hidden").withIndex()) {
            upsert(RemoteTable.AssetFace, id("face $i"), id("mine"), id(person), 1, 1, 0, 0, 1, 1, "machine-learning", true, null)
          }
        }
      }
    }

    private fun photo(name: String, owner: String) = RemoteAssetRow(
      id(name), id(owner), name.toByteArray().copyOf(20), name, "image", "timeline", 0, 0, 0, 0, null, 1, 1, null, false, false, null, null, null, null,
    )

    suspend fun rename(ref: PersonRef, name: String?, birth: LocalDate? = null) = collections.start(CollectionChange.EditPerson(ref, name, birth)).await()
    fun said(space: String? = null, filter: PeopleFilter = PeopleFilter.All): SaidLists.Said<List<ServerPerson>> = app.lists.people(space?.let(::id), filter)
    suspend fun <T> Flow<T>.now() = first()
    suspend fun names(query: PeopleQuery = PeopleQuery(), space: String? = null) = people.list(query, space?.let(::id)).first().people.map { it.name }
  }

  private fun world(block: suspend World.() -> Unit) = runBlocking {
    SyncServerModel().start().use { model ->
      Rig(folder.newFolder(), model.address, RemoteId.parse(model.userId)!!).use { rig -> withTimeout(LONGEST) { World(model, rig).block() } }
    }
  }

  private fun person(name: String, space: String? = null, title: String = name, photos: Int? = null, pet: Boolean = false) =
    ServerPerson(id(name), space?.let(::id), title, photos, isPet = pet)

  private fun <T> SaidLists.Said<T>.says(value: T, readAt: Long = 1) {
    current.value = ServerListState(value, readAt)
  }

  private fun SaidLists.Said<*>.fails(error: AppError = AppError.Unreachable) {
    current.value = ServerListState(error = error)
  }

  private fun refused(code: Int) = SyncServerModel.json(data("message" to "no"), code)

  // Where a change goes

  @Test
  fun `the viewer's own person is changed by its endpoint, and here`() = world {
    val before = rig.db.version.value
    assertTrue(rename(PersonRef(id("ann")), " Anna ", LocalDate.of(1990, 1, 2)).isSuccess)
    assertEquals(listOf("""PATCH /people/${id("ann")} {"name":"Anna","birthDate":"1990-01-02"}"""), calls.toList())
    assertEquals("shown at once, though the user waits for it", true, rig.db.changesSince(before).urgent)
    val ann = people.person(PersonRef(id("ann"))).first().person!!
    assertEquals("Anna" to LocalDate.of(1990, 1, 2), ann.name to ann.birthDate)
  }

  @Test
  fun `one of a space is changed by the space's, and nothing is written here, whoever has the same id`() = world {
    said("space").says(listOf(person("ann", "space", "Theirs")))
    val before = rig.db.version.value
    assertTrue(rename(PersonRef(id("ann"), id("space")), "Anna", LocalDate.of(1990, 1, 2)).isSuccess)
    assertEquals(listOf("""PUT /shared-spaces/${id("space")}/people/${id("ann")} {"name":"Anna","birthDate":"1990-01-02"}"""), calls.toList())
    assertFalse("the viewer's own keeps its name", rig.db.changesSince(before).touch(setOf("person")))
    assertEquals("Ann", people.person(PersonRef(id("ann"))).first().person!!.name)
    assertEquals(listOf("Anna"), names(space = "space"))
  }

  @Test
  fun `what is not changed is not sent, and a name can be taken away`() = world {
    rename(PersonRef(id("ann")), null, LocalDate.of(1990, 1, 2))
    rename(PersonRef(id("ann")), "  ")
    assertEquals(listOf("""PATCH /people/${id("ann")} {"birthDate":"1990-01-02"}""", """PATCH /people/${id("ann")} {"name":""}"""), calls.toList())
    val ann = people.person(PersonRef(id("ann"))).first().person!!
    assertEquals("" to LocalDate.of(1990, 1, 2), ann.name to ann.birthDate)
  }

  @Test
  fun `a refusal changes nothing, here or in a list`() = world {
    said("space").says(listOf(person("ann", "space", "Theirs")))
    answer = { refused(403) }
    for (ref in listOf(PersonRef(id("ann")), PersonRef(id("ann"), id("space")))) assertEquals(AppError.Forbidden, rename(ref, "Anna").error)
    assertEquals("Ann", people.person(PersonRef(id("ann"))).first().person!!.name)
    assertEquals(listOf("Theirs"), names(space = "space"))
  }

  // Read again

  /** Counts how often a list with [topics] is read while somebody looks. */
  private suspend fun World.reads(vararg topics: String, block: suspend (AtomicInteger) -> Unit) {
    val count = AtomicInteger()
    val list: ServerList<List<Int>> = app.registry.get("test", topics.toSet(), ListSerializer(Int.serializer())) {
      count.incrementAndGet()
      de.opennoodle.gallery.core.api.Page(emptyList())
    }
    val look = rig.scope.launch { list.state.collect { } }
    while (count.get() == 0) delay(5)
    block(count)
    look.cancel()
  }

  private suspend fun until(count: AtomicInteger, number: Int) {
    while (count.get() < number) delay(5)
    delay(100)
    assertEquals(number, count.get())
  }

  @Test
  fun `every list of people is read again after a change of either kind, and not after a refusal`() = world {
    reads(CollectionTopics.PEOPLE) { count ->
      rename(PersonRef(id("ann")), "Anna")
      until(count, 2)
      rename(PersonRef(id("ben"), id("space")), null, LocalDate.of(1990, 1, 2))
      until(count, 3)
      answer = { refused(500) }
      rename(PersonRef(id("ann")), "Bea")
      until(count, 3)
      people.again()
      until(count, 4)
    }
  }

  @Test
  fun `a stream that brought people or faces has them read again, once, and one that brought photos does not`() = world {
    reads(CollectionTopics.PEOPLE) { count ->
      rig.db.write { upsert(RemoteTable.Person, id("new"), 0L, 0L, id("viewer"), "New", null, false, false, null, null) }
      rig.db.write { upsert(RemoteTable.SharedSpaceMember, id("space"), id("viewer"), "viewer", 0L, true) }
      delay(100)
      assertEquals("not for every line", 1, count.get())
      app.sync.status.value = SyncStatus(completedAt = 1)
      until(count, 2)
      rig.db.write { upsert(RemoteTable.RemoteAlbum, id("album"), "a", "", 0L, 0L, null, true, false, "desc") }
      app.sync.status.value = SyncStatus(completedAt = 2)
      until(count, 2)
    }
  }

  // Their picture

  @Test
  fun `a face on a photo becomes their picture, each at the endpoint of the profile, and nothing where they are not on it`() = world {
    val space = id("space")
    for (person in listOf(PersonRef(id("ann")), PersonRef(id("ann"), space))) {
      calls.clear()
      val whose = if (person.space == null) "person" to JsonObject(data("id" to "${id("ann")}")) else "spacePersonId" to JsonPrimitive("${id("ann")}")
      answer = { call ->
        if (call.startsWith("GET")) SyncServerModel.json(JsonArray(listOf(JsonObject(data("id" to "${id("other")}")), JsonObject(data("id" to "${id("face")}") + whose))))
        else SyncServerModel.json(data("id" to "${id("ann")}", "updatedAt" to "1970-01-01T00:00:00.007Z"))
      }
      val result = collections.start(CollectionChange.SetPersonPicture(person, asset = id("mine"))).await()
      assertEquals(Triple(null, id("face"), 7L), Triple(result.error, result.created, result.version))
      val base = person.space?.let { "/shared-spaces/$it" }.orEmpty()
      assertTrue("${calls.toList()}", calls.size == 2 && calls[1] == """PUT $base/people/${id("ann")}/representative-face {"assetFaceId":"${id("face")}"}""")
    }
    calls.clear()
    answer = { SyncServerModel.json(JsonArray(emptyList())) }
    assertEquals(AppError.Gone, collections.start(CollectionChange.SetPersonPicture(PersonRef(id("ann")), asset = id("mine"))).await().error)
    assertEquals("nothing is sent", 1, calls.size)
  }

  @Test
  fun `their faces are read a page at a time, the broken ones left out`() = world {
    answer = {
      SyncServerModel.json(JsonObject(mapOf("hasNextPage" to JsonPrimitive(true), "faces" to JsonArray(listOf(
        JsonObject(data("id" to "${id("face")}", "fileCreatedAt" to "2026-01-02T03:04:05.000Z") + ("isRepresentative" to JsonPrimitive(true))), JsonObject(data("id" to "x")),
      )))))
    }
    val page = people.faces(PersonRef(id("ann")), 2)
    assertEquals(listOf(PersonFace(id("face"), LocalDate.of(2026, 1, 2), true)) to true, page.faces to page.hasMore)
    answer = { refused(403) }
    assertEquals(AppError.Forbidden, people.faces(PersonRef(id("ann")), 1).error)
  }

  // Lists

  @Test
  fun `the viewer's own are there before the server was ever asked, as the preference says, and without the hidden`() = world {
    rig.db.write { upsert(RemoteTable.Person, id("unnamed"), 0L, 0L, id("viewer"), "", null, false, false, null, null) }
    rig.db.write { upsert(RemoteTable.AssetFace, id("face"), id("mine"), id("unnamed"), 1, 1, 0, 0, 1, 1, "machine-learning", true, null) }
    val list = people.list(PeopleQuery()).first { it.origin != PeopleOrigin.Nowhere }
    assertEquals(listOf("Ann"), list.people.map { it.name })
    app.sync.preferences.value = UserPreferences(minimumFaces = 1)
    assertEquals(listOf("Ann", ""), people.list(PeopleQuery()).first { it.people.size == 2 }.people.map { it.name })
  }

  @Test
  fun `the server's list takes their place, sorted as asked, each filter a list of its own`() = world {
    said().says(listOf(person("zoe", photos = 9), person("bob", "space", photos = 1), person("rex", pet = true)))
    said(filter = PeopleFilter.Pets).says(listOf(person("rex", pet = true)))
    assertEquals(listOf("zoe", "bob", "rex"), names())
    assertEquals(listOf("bob", "rex", "zoe"), names(PeopleQuery(PeopleSort.Name)))
    assertEquals(listOf("rex"), names(PeopleQuery(filter = PeopleFilter.Pets)))
  }

  @Test
  fun `without the server a list that was never read is the viewer's own, and a space's is missing`() = world {
    for (filter in PeopleFilter.entries) said(filter = filter).fails()
    said("space").fails()
    for (filter in PeopleFilter.entries) assertEquals("$filter", listOf("Ann"), people.list(PeopleQuery(filter = filter)).first { it.origin == PeopleOrigin.Device }.people.map { it.name })
    assertTrue(people.list(PeopleQuery(), id("space")).first().isMissing)
  }

  @Test
  fun `a space's people synced here are there before the server answers, and one whose people are not synced is missing without it`() = world {
    rig.db.write {
      upsert(RemoteTable.SharedSpace, id("space"), "Family", null, null, id("ben"), null, null, true, true, null, 0L, 0L)
      upsert(RemoteTable.SharedSpaceMember, id("space"), id("viewer"), "viewer", 0L, true)
      upsert(RemoteTable.SharedSpaceAsset, id("space"), id("bens"))
      upsert(RemoteTable.AssetFace, id("bens face"), id("bens"), null, 1, 1, 0, 0, 1, 1, "machine-learning", true, null)
      upsert(RemoteTable.SharedSpacePerson, id("bella"), id("space"), "Bella", null, false, "person", null, null, 1, 1, 0L, 0L)
      upsert(RemoteTable.SharedSpacePersonFace, id("bella"), id("bens face"), id("space"))
      execute("UPDATE sync_state SET space_people = 1")
    }
    val list = people.list(PeopleQuery(), id("space")).first { it.origin != PeopleOrigin.Nowhere }
    assertEquals(PeopleOrigin.Device, list.origin)
    assertEquals(listOf(PersonRef(id("bella"), id("space"))), list.people.map { it.ref })
    said("space").says(listOf(person("bella", "space", "Bella")))
    assertEquals(PeopleOrigin.Server, people.list(PeopleQuery(), id("space")).first().origin)

    said("space").fails()
    rig.db.write { execute("UPDATE sync_state SET space_people = 0") }
    assertTrue("an older server", people.list(PeopleQuery(), id("space")).first().isMissing)
  }

  @Test
  fun `an edit shows in every list until it is read after it`() = world {
    rig.now = 100
    said().says(listOf(person("ben", "space")), readAt = 50)
    rename(PersonRef(id("ben"), id("space")), "Benjamin")
    assertEquals(listOf("Benjamin"), names())
    said().says(listOf(person("ben", "space", "Somebody else's word")), readAt = 101)
    assertEquals(listOf("Somebody else's word"), names())
  }

  @Test
  fun `nothing of one account is another's`() = world {
    rig.now = 100
    said("space").says(listOf(person("ben", "space")), readAt = 50)
    rename(PersonRef(id("ben"), id("space")), "Benjamin")
    assertEquals(listOf("Benjamin"), names(space = "space"))
    rig.sessions.signOut()
    people.person(PersonRef(id("ann"))).first { it.error == AppError.Unauthorized }
    rig.sessions.signIn(AccountKey(id("another"), "elsewhere"), SessionSecret("${(rig.connection.link.value?.address ?: "http://x/api")}", "t", SignedInUser("a", "a@test.local")))
    people.list(PeopleQuery(), id("space")).first { it.people.single().name == "ben" }
    assertEquals(emptyList<String>(), people.list(PeopleQuery()).first().people.map { it.name })
  }

  // One

  @Test
  fun `the viewer's own is from what was synced, hidden or not, with the count of a list that is known`() = world {
    assertEquals("Hidden", people.person(PersonRef(id("hidden"))).first().person!!.name)
    assertNull(people.person(PersonRef(id("ann"))).first().person!!.photos)
    said().says(listOf(person("ann", photos = 12)))
    assertEquals(12, people.person(PersonRef(id("ann"))).first().person!!.photos)
  }

  @Test
  fun `one of a space is known from where it was opened, then as the server says, and gone when it says so`() = world {
    val ref = PersonRef(id("ben"), id("space"))
    val one = app.lists.person(id("space"), id("ben"))
    assertTrue(people.person(ref).first().isLoading)
    said().says(listOf(person("ben", title = "another's"), person("ben", "space", "From everybody")))
    assertEquals("From everybody", people.person(ref).first().person!!.name)
    said("space").says(listOf(person("ben", "space", "From the space")))
    assertEquals("From the space", people.person(ref).first().person!!.name)
    one.says(person("ben", "space", "Ben"))
    assertEquals("Ben", people.person(ref).first().person!!.name)
    one.fails()
    assertEquals("From the space" to AppError.Unreachable, people.person(ref).first().run { person!!.name to error })
    for (error in listOf(AppError.Gone, AppError.Forbidden, AppError.Unsupported)) {
      one.fails(error)
      assertEquals(null to error, people.person(ref).first().run { person to this.error })
    }
  }

  @Test
  fun `a link to somebody of a space finds them in the list of everybody`() = world {
    val link = PersonRef(id("ben"))
    assertTrue(people.person(link).first().isLoading)
    said().says(listOf(person("ben", "space")))
    assertEquals(PersonRef(id("ben"), id("space")), people.person(link).first().person!!.ref)
    said().says(emptyList())
    assertEquals(AppError.Gone, people.person(link).first().error)
    said().fails()
    assertEquals(AppError.Unreachable, people.person(link).first().error)
  }

  // Their photos

  @Test
  fun `the viewer's own are on photos of the timeline here, one of a space on those the server names`() = world {
    assertEquals(TimelineScope.Person(id("ann")), people.photos(PersonRef(id("ann"))).first().scope)
    val ref = PersonRef(id("ben"), id("space"))
    val list = app.lists.photosOf(id("space"), id("ben"))
    assertNull("never the viewer's own query", people.photos(ref).first().scope)
    list.says(listOf(id("bens")))
    assertEquals(TimelineScope.RemoteAssets(listOf(id("bens"))), people.photos(ref).first().scope)
    list.current.value = ServerListState(listOf(id("bens")), 1, error = AppError.Unreachable)
    assertEquals("as they were last", TimelineScope.RemoteAssets(listOf(id("bens"))) to AppError.Unreachable, people.photos(ref).first().run { scope to error })
    list.fails()
    assertEquals(null to AppError.Unreachable, people.photos(ref).first().run { scope to error })
  }

  // Who is on a photo

  @Test
  fun `on the viewer's own photo it is who was synced, without asking`() = world {
    assertEquals(listOf("Ann"), people.on(id("mine"), id("viewer")).map { it.name })
    assertEquals(emptyList<String>(), calls)
  }

  @Test
  fun `on another's photo the server says, with the space's ids where it names the space`() = world {
    fun row(name: String, vararg more: Pair<String, Any?>) = data("id" to "${id(name)}", "name" to name, *more)
    var space: String? = "${id("space")}"
    answer = { SyncServerModel.json(JsonObject(data("id" to "${id("bens")}", "resolvedSpaceId" to space) + ("people" to JsonArray(listOf(
      row("ben", "spacePersonId" to "${id("space ben")}", "birthDate" to "1990-01-02", "isHidden" to false), row("ow\u202En", "type" to "pet"), row("secret", "isHidden" to true),
    ))))) }
    val found = people.on(id("bens"), id("ben"))
    assertEquals(listOf("GET /assets/${id("bens")}"), calls.toList())
    assertEquals(listOf(PersonRef(id("space ben"), id("space")), PersonRef(id("ow\u202En"))), found.map { it.ref })
    assertEquals(LocalDate.of(1990, 1, 2), found[0].birthDate)
    assertEquals(listOf(false, true), found.map { it.isPet })
    assertEquals("words, and nothing that turns them", "own", found[1].name)
    space = null
    assertEquals("without both there is no profile of a space", PersonRef(id("ben")), people.on(id("bens"), id("ben"))[0].ref)
  }

  @Test
  fun `where the server cannot be asked nobody is said to be on it`() = world {
    for (bad in listOf(refused(500), refused(404), SyncServerModel.json(JsonArray(emptyList())))) {
      answer = { bad }
      assertEquals(emptyList<Any>(), people.on(id("bens"), id("ben")))
    }
    rig.sessions.signOut()
    assertEquals(emptyList<Any>(), people.on(id("mine"), id("viewer")))
    assertEquals(SessionState.SignedOut, rig.sessions.state.value)
  }
}
