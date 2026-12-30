package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.AlbumTag
import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** The server's lists against what three real servers answered (`tools/record_collections.py`), and against answers they do not give. */
class LiveCollectionListsTest {
  private class Cache : ServerCache {
    val kept = HashMap<Pair<AccountKey, String>, String>()
    override suspend fun read(account: AccountKey, key: String) = kept[account to key]
    override suspend fun write(account: AccountKey, key: String, value: String) {
      kept[account to key] = value
    }

    override suspend fun clear(account: AccountKey) = kept.clear()
  }

  private class Sessions(session: Session) : SessionPort {
    override val state = MutableStateFlow<SessionState>(SessionState.Active(session))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
    override suspend fun signOut() = error("")
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      commit(work())
      return Outcome.Committed
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val web = MockWebServer()
  private val cache = Cache()
  private var everything = Capabilities(Capability.entries.toSet(), true)
  private val calls = CopyOnWriteArrayList<String>()

  @After
  fun close() {
    scope.cancel()
    web.close()
  }

  private fun lists(me: RemoteId, server: Dispatcher): LiveCollectionLists {
    web.dispatcher = server
    web.start()
    val sessions = Sessions(Session(AccountKey(me, "here"), 1))
    val registry = ServerLists(scope, sessions, MutableStateFlow(ServerLink("x", ServerState.Reachable)), cache)
    return LiveCollectionLists(registry, { everything }) { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) }
  }

  private fun answering(answer: (String) -> Pair<Int, String>): LiveCollectionLists = lists(RemoteId(1, 1), object : Dispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
      val call = request.url.encodedPath.removePrefix("/api") + (request.url.encodedQuery?.let { "?$it" } ?: "")
      calls += call
      val (code, body) = answer(call)
      return MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
    }
  })

  private class Recorded(val server: String) {
    val folder = File(System.getProperty("gallery.contracts"), "collections/$server")
    private val world = Json.parseToJsonElement(File(folder, "world.json").readText()).jsonObject.mapValues { RemoteId.parse(it.value.jsonPrimitive.content)!! }
    fun id(name: String) = world.getValue(name)
    val contract = ContractDispatcher(ContractFixtures.load(folder) { it != "world" }, once = false)
  }

  private fun <T> recorded(server: String, block: suspend Recorded.(LiveCollectionLists) -> T): T = runBlocking {
    val recorded = Recorded(server)
    val lists = lists(recorded.id("me"), recorded.contract)
    withTimeout(LONG) { recorded.block(lists) }.also { assertEquals(emptyList<String>(), recorded.contract.unmatched) }
  }

  private suspend fun <T> ServerList<T>.read(): T {
    assertNull(refresh())
    return state.value.value!!
  }

  private fun gallery(server: String) = recorded(server) { lists ->
    val spaces = lists.spaces.read()
    assertEquals(setOf("Short", "The family"), spaces.map { it.name }.toSet())
    val family = spaces.single { it.name == "The family" }
    assertEquals(id("space"), family.id)
    assertEquals(id("me"), family.createdBy)
    assertEquals(listOf("", "green", 2, 2, 1, "Ben", true, true), family.run { listOf(description, color, photos, albums, newPhotos, lastContributor, hasPeople, hasPets) })
    assertEquals(listOf(id("bens"), id("a")), family.recent)
    assertEquals(listOf(id("me") to SpaceRole.Owner, id("ben") to SpaceRole.Editor), family.members.map { it.user to it.spaceRole })
    assertEquals(listOf(false, true), family.members.map { it.showsInTimeline })
    assertEquals("lived", spaces.single { it.name == "Short" }.description)

    val space = lists.space(id("space")).read()
    assertEquals(id("space") to 2, space.id to space.photos)
    val management = space.management
    if (server == "gallery") {
      assertEquals(listOf(true, null, false, false, true, true), management!!.run {
        listOf(editorsCanAddMembers, editorsCanChangeRoles, serverEditorsCanAddMembers, serverEditorsCanChangeRoles, canAddMembers, canChangeRoles)
      })
    } else {
      assertNull("an older server has none", management)
    }

    val members = lists.members(id("space")).read()
    assertEquals(listOf("Me" to 1, "Ben" to 1), members.map { it.name to it.contributions })
    assertNull(members[0].lastActiveAt)
    assertTrue(members[1].lastActiveAt!! > Instant.parse("2026-01-01T00:00:00Z").toEpochMilli())
    assertFalse(members[0].hasPicture)

    val activity = lists.activity(id("space")).read()
    assertEquals(listOf("asset_add", "asset_remove", "album_link"), activity.take(3).map { it.type })
    assertEquals(id("ben") to "Ben", activity[0].user to activity[0].userName)
    assertEquals("Empty", activity[2].data["albumName"])
    assertEquals("a list is not said", null, activity[0].data["assetIds"])
    assertFalse(lists.activity(id("space")).state.value.hasMore)

    assertEquals(0, lists.people(id("space")).read().size)
    assertEquals(0, lists.people(id("space"), PeopleFilter.Pets).read().size)

    val links = lists.albumLinks(id("album")).read()
    assertEquals(listOf(id("space") to "The family"), links.map { it.space to it.spaceName })
    assertEquals(id("me") to true, links[0].linkedBy to links[0].showsInSpace)

    val users = lists.users.read()
    assertTrue(users.any { it.id == id("ben") } && users.none { it.id == id("me") })
    assertEquals(AppError.Forbidden, lists.space(id("bensSpace")).refresh())
    assertTrue(lists.space(id("bensSpace")).state.value.isMissing)
  }

  @Test
  fun `the current Gallery`() = gallery("gallery")

  @Test
  fun `a Gallery from before`() = gallery("old")

  @Test
  fun `stock Immich has users, and is never asked for the rest`() {
    everything = Capabilities(setOf(Capability.Trash), true)
    recorded("immich") { lists ->
      assertTrue(lists.users.read().any { it.name == "Ben" })
      val requests = contract.requests.size
      for (list in listOf(lists.spaces, lists.space(id("space")), lists.members(id("space")), lists.activity(id("space")), lists.people(id("space")), lists.albumLinks(id("album")))) {
        assertEquals(AppError.Unsupported, list.refresh())
        assertTrue(list.state.value.isMissing)
      }
      assertEquals(requests, contract.requests.size)
    }
  }

  @Test
  fun `asked all the same it says so, and an album of it has no links`() = recorded("immich") { lists ->
    assertEquals(AppError.Unsupported, lists.spaces.refresh())
    assertEquals(0, lists.albumLinks(id("album")).read().size)
  }

  @Test
  fun `what is kept is what was read`() = recorded("gallery") { lists ->
    val spaces = lists.spaces.read()
    val links = lists.albumLinks(id("album")).read()
    val activity = lists.activity(id("space")).read()
    val kept = cache.kept.mapKeys { it.key.second }
    assertEquals(setOf("list:spaces", "list:links:${id("album")}", "list:activity:${id("space")}"), kept.keys)
    val again = ServerLists(scope, Sessions(Session(AccountKey(id("me"), "here"), 2)), MutableStateFlow(ServerLink("x", ServerState.Unreachable)), cache)
    val offline = LiveCollectionLists(again, { everything }) { error("not without the server") }
    for ((list, value) in listOf(offline.spaces to spaces, offline.albumLinks(id("album")) to links, offline.activity(id("space")) to activity)) {
      list.refresh()
      assertEquals(value, list.state.value.value)
      assertTrue(list.state.value.readAt!! > 0)
    }
  }

  // Answers no server here gives

  @Test
  fun `a row without its id is left out, and every other field may be missing or of another form`() = runBlocking {
    val id = "00000000-0000-4000-8000-000000000001"
    val lists = answering { call ->
      200 to when {
        "members" in call -> """[{"userId":"$id"},{"name":"x"},{"userId":"$id","role":"archivist","joinedAt":"then","contributionCount":"many","showInTimeline":"yes","avatarColor":null,"shareFavorites":true,"sharePersonMetadata":"no"},7,null]"""
        "activities" in call -> """[{"id":"$id"},{"type":"x"},{"id":"$id","type":"later_kind","createdAt":"2026-01-01T00:00:00.000Z","data":[1]}]"""
        "people" in call -> """[{"id":"00000000-0000-4000-8000-0000000000aa"},{"name":"x"},{"id":"$id","name":"Rex","type":"pet","birthDate":"2020-02-03","assetCount":4,"isFavorite":true,"updatedAt":"2026-01-01T00:00:00.000Z"}]"""
        "albums" in call -> """{"sharedSpaceLinks":[{"spaceId":"$id"},{"spaceName":"x"}]}"""
        "users" in call -> """[{"id":"$id"},{"name":"x"}]"""
        call.endsWith("shared-spaces") -> """[{"id":"$id","createdById":"$id"},{"id":"$id"},{"createdById":"$id"},{"id":"$id","createdById":"$id","name":null,"members":"none","recentAssetIds":["x",1],"memberManagement":{},"lastContributor":{"id":"x"},"later":{"a":1}}]"""
        else -> """{"id":"$id","createdById":"$id"}"""
      }
    }
    val of = RemoteId.parse(id)!!
    val spaces = lists.spaces.read()
    assertEquals(2, spaces.size)
    assertNull(spaces[0].newPhotos)
    assertNull(spaces[0].management)
    assertEquals("a permission that is not there is none", false, spaces[1].management!!.canAddMembers)
    assertEquals(emptyList<Any>(), spaces[1].members + spaces[1].recent)
    assertNull(spaces[1].lastContributor)
    assertEquals("", lists.space(of).read().name)
    val members = lists.members(of).read()
    assertEquals(2, members.size)
    assertEquals("a role of a later server grants nothing", null, members[1].spaceRole)
    assertEquals("a choice the server does not say is one it does not have", listOf(emptyMap(), mapOf("shareFavorites" to true)), members.map { it.preferences })
    assertEquals(listOf(0L, null, true), members[1].run { listOf(joinedAt, contributions, showsInTimeline) })
    assertEquals(listOf("", "later_kind"), lists.activity(of).read().map { it.type })
    val people = lists.people(of).read()
    assertEquals(listOf(false, true), people.map { it.isPet })
    assertEquals(Instant.parse("2020-02-03T00:00:00Z").toEpochMilli(), people[1].birthDate)
    assertEquals(listOf(4, true, of), people[1].run { listOf(photos, isFavorite, space) })
    assertEquals(listOf(""), lists.albumLinks(of).read().map { it.spaceName })
    assertEquals(1, lists.users.read().size)
  }

  @Test
  fun `what is no list is no answer`() = runBlocking {
    for (body in listOf("", "{}", "null", "[", "\"x\"")) {
      val lists = LiveCollectionListsTest().apply { }.answering { 200 to body }
      for (list in listOf(lists.spaces, lists.members(RemoteId(1, 2)), lists.activity(RemoteId(1, 2)), lists.people(RemoteId(1, 2)), lists.users)) {
        assertEquals(body, AppError.Unreachable, list.refresh())
      }
      if (body != "{}") assertEquals(body, AppError.Unreachable, lists.albumLinks(RemoteId(1, 2)).refresh())
      assertEquals(body, AppError.Unreachable, lists.space(RemoteId(1, 2)).refresh())
    }
  }

  // Pages (`getSpacePeople paging`)

  private fun person(number: Int) = """{"id":"00000000-0000-4000-8000-%012d","name":"p$number"}""".format(number)
  private fun offset(call: String) = call.substringAfter("offset=").substringBefore("&").toInt()

  @Test
  fun `people come in pages of a hundred, which is the most the server gives, until a short one`() = runBlocking {
    for ((total, pages) in listOf(0 to 1, 99 to 1, 100 to 2, 250 to 3)) {
      val test = LiveCollectionListsTest()
      val lists = test.answering { call -> 200 to (offset(call) until minOf(offset(call) + 100, total)).joinToString(",", "[", "]") { person(it) } }
      val list = lists.people(RemoteId(1, 2), PeopleFilter.People)
      list.read()
      assertEquals(total, list.state.value.value!!.size)
      assertFalse(list.state.value.hasMore)
      assertEquals("$total", pages, test.calls.size)
      for (call in test.calls) assertTrue(call, "limit=100" in call && "withHidden=false" in call && "type=person" in call)
      test.close()
    }
  }

  @Test
  fun `without a filter no type is asked for, and each filter is a list of its own`() = runBlocking {
    val lists = answering { 200 to "[]" }
    lists.people(RemoteId(1, 2)).read()
    lists.people(RemoteId(1, 2), PeopleFilter.Pets).read()
    assertEquals(listOf(false, true), calls.map { "type=pet" in it })
    assertFalse("type" in calls[0])
  }

  @Test
  fun `a server that never ends its pages is left after a hundred, and one that repeats itself lists nobody twice`() = runBlocking {
    val lists = answering { call -> 200 to (0 until 100).joinToString(",", "[", "]") { person(offset(call) / 200 * 200 + it) } }
    val people = lists.people(RemoteId(1, 2)).read()
    assertEquals(100, calls.size)
    assertEquals(people.map { it.id }.distinct(), people.map { it.id })
    assertEquals(5_000, people.size)
  }

  // Everybody (`person_api_repository_test.dart`)

  private fun everybody(vararg people: String, more: Boolean? = false) = """{"people":${people.joinToString(",", "[", "]")},"total":1,"hidden":0${if (more == null) "" else ",\"hasNextPage\":$more"}}"""
  private fun page(call: String) = call.substringAfter("page=").substringBefore("&").toInt()
  private val rex = "00000000-0000-4000-8000-0000000000aa"
  private val space = "00000000-0000-4000-8000-0000000000bb"

  @Test
  fun `everybody is asked for with the people of spaces and without the hidden, a thousand at a time, until there are no more`() = runBlocking {
    val lists = answering { call -> 200 to everybody(person(page(call)), more = page(call) < 3) }
    assertEquals(listOf("p1", "p2", "p3"), lists.people(null).read().map { it.name })
    assertEquals((1..3).map { "/people?withSharedSpaces=true&withHidden=false&page=$it&size=1000" }, calls.toList())
  }

  @Test
  fun `the filter is on every page, and what an older server lists all the same is left out`() = runBlocking {
    for ((filter, names) in listOf(PeopleFilter.Pets to listOf("Rex"), PeopleFilter.People to listOf("p1", "p2"))) {
      val test = LiveCollectionListsTest()
      val lists = test.answering { call -> 200 to everybody(person(page(call)), """{"id":"$rex","name":"Rex","type":"pet"}""", more = page(call) < 2) }
      assertEquals(names, lists.people(null, filter).read().map { it.name })
      assertEquals(listOf(true, true), test.calls.map { "type=${if (filter == PeopleFilter.Pets) "pet" else "person"}" in it })
      test.close()
      val ofSpace = LiveCollectionListsTest()
      val rows = ofSpace.answering { 200 to """[${person(1)},{"id":"$rex","name":"Rex","type":"pet"}]""" }.people(RemoteId(1, 2), filter).read()
      assertEquals(names.take(1), rows.map { it.name })
      ofSpace.close()
    }
  }

  @Test
  fun `an empty page ends it, whatever it says, and so does one that does not say`() = runBlocking {
    for ((body, count) in listOf(everybody(more = true) to 1, everybody(person(1), more = null) to 1, everybody(person(1), more = true) to 100)) {
      val test = LiveCollectionListsTest()
      test.answering { 200 to body }.people(null).read()
      assertEquals(body, count, test.calls.size)
      test.close()
    }
  }

  @Test
  fun `in a space the viewer's own nickname for somebody is the name they see`() = runBlocking {
    val lists = answering {
      200 to """[{"id":"$rex","name":"Carl","alias":"Uncle"},{"id":"00000000-0000-4000-8000-000000000001","name":"Bella","alias":null}]"""
    }
    assertEquals(listOf("Uncle", "Bella"), lists.people(RemoteId.parse(space)).read().map { it.name })
    val test = LiveCollectionListsTest()
    assertEquals("Uncle", test.answering { 200 to """{"id":"$rex","name":"Carl","alias":"Uncle"}""" }.person(RemoteId.parse(space)!!, RemoteId.parse(rex)!!).read().name)
    test.close()
  }

  @Test
  fun `a profile of a space says so, anything else is the viewer's own, nobody hidden is listed, and a name is words`() = runBlocking {
    val lists = answering {
      200 to everybody(
        """{"id":"$rex","name":"Rex","type":"pet","isFavorite":true,"numberOfAssets":7,"birthDate":"2020-02-03","updatedAt":"2026-01-01T00:00:00.000Z","primaryProfile":{"type":"space-person","id":"$rex","spaceId":"$space"}}""",
        """{"id":"00000000-0000-4000-8000-000000000001","name":"o\u202Ewn","primaryProfile":{"type":"user-person","id":"00000000-0000-4000-8000-000000000001"}}""",
        """{"id":"00000000-0000-4000-8000-000000000002","name":null,"primaryProfile":null,"isHidden":false}""",
        """{"id":"00000000-0000-4000-8000-000000000003","name":"hidden","isHidden":true}""",
        """{"name":"nobody"}""",
      )
    }
    val people = lists.people(null).read()
    assertEquals(listOf("Rex", "own", ""), people.map { it.name })
    assertEquals(listOf(RemoteId.parse(space), null, null), people.map { it.space })
    assertEquals(listOf(7, null, null), people.map { it.photos })
    assertEquals(listOf(true, false, false), people.map { it.isFavorite })
    assertEquals(listOf(Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(), null, null), people.map { it.updatedAt })
    assertEquals("2020-02-03", people[0].toPerson().birthDate.toString())
  }

  // One of a space

  @Test
  fun `one of a space is read by both its ids, and is gone where the server has no such person`() = runBlocking {
    val lists = answering { call -> if ("assets" in call) 200 to """["$rex",1,"x"]""" else 200 to """{"id":"$rex","name":"Rex","assetCount":2}""" }
    val id = RemoteId.parse(rex)!!
    val of = RemoteId.parse(space)!!
    assertEquals(listOf("Rex", of, 2), lists.person(of, id).read().run { listOf(name, this.space, photos) })
    assertEquals(listOf(id), lists.photosOf(of, id).read())
    assertEquals(listOf("/shared-spaces/$space/people/$rex", "/shared-spaces/$space/people/$rex/assets"), calls.toList())

    for ((code, error) in listOf(400 to AppError.Gone, 404 to AppError.Gone, 403 to AppError.Forbidden, 500 to AppError.Unreachable)) {
      val test = LiveCollectionListsTest()
      val refusing = test.answering { code to """{"message":"Person not found"}""" }
      assertEquals("$code", error, refusing.person(of, id).refresh())
      assertEquals("$code", error, refusing.photosOf(of, id).refresh())
      test.close()
    }
    val test = LiveCollectionListsTest()
    assertEquals("hidden since", AppError.Gone, test.answering { 200 to """{"id":"$rex","isHidden":true}""" }.person(of, id).refresh())
    test.close()
  }

  @Test
  fun `a server without spaces has people, and none of a space`() = runBlocking {
    everything = Capabilities(Capability.entries.toSet() - Capability.SharedSpaces, true)
    val lists = answering { 200 to everybody(person(1)) }
    assertEquals(1, lists.people(null).read().size)
    for (list in listOf(lists.people(RemoteId(1, 2)), lists.person(RemoteId(1, 2), RemoteId(1, 3)), lists.photosOf(RemoteId(1, 2), RemoteId(1, 3)))) {
      assertEquals(AppError.Unsupported, list.refresh())
    }
    assertEquals(1, calls.size)
  }

  @Test
  fun `what comes again because something new pushed it down is there once`() = runBlocking {
    var shift = 0
    val lists = answering { call ->
      val from = (offset(call) - shift).coerceAtLeast(0)
      200 to (from until minOf(from + 50, 80)).joinToString(",", "[", "]") { """{"id":"00000000-0000-4000-8000-%012d","type":"asset_add"}""".format(it) }
    }
    val list = lists.activity(RemoteId(1, 2))
    list.read()
    shift = 3
    list.loadMore()
    val ids = list.state.value.value!!.map { it.id }
    assertEquals(ids.distinct(), ids)
    assertEquals(80, ids.size)
  }

  @Test
  fun `the viewer's tags come with their albums, and nobody else's`() = runBlocking {
    val (mine, theirs, album) = Triple(RemoteId(2, 1), RemoteId(2, 2), RemoteId(3, 1))
    val lists = answering { call ->
      200 to if (call == "/tags/albums") """[{"tagId":"$mine","albumIds":["$album"]}]"""
      else """[{"id":"$mine","value":"Trips/Ski","ownerId":"${RemoteId(1, 1)}"},{"id":"$theirs","value":"Ben's","ownerId":"${RemoteId(1, 9)}"}]"""
    }
    assertEquals(listOf(AlbumTag(mine, "Trips/Ski", setOf(album))), lists.albumTags.read())
  }

  @Test
  fun `a server that knows no tags on albums has none to show`() = runBlocking {
    for (code in listOf(400, 404)) {
      val test = LiveCollectionListsTest()
      val list = test.answering { call -> if (call == "/tags/albums") code to """{"message":"id must be a UUID"}""" else 200 to "[]" }.albumTags
      assertTrue("$code", list.refresh() != null)
      assertNull("$code", list.state.value.value)
      test.close()
    }
  }
}
