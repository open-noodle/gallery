package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.PeopleFilter
import de.opennoodle.gallery.core.api.PeopleQuery
import de.opennoodle.gallery.core.api.Person
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerPerson
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.peopleList
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.time.LocalDate

/**
 * The lists of people against what three real servers answered (`tools/record_people.py`): the current one, one from before lists
 * could be asked for pets, and stock Immich, which knows neither pets nor spaces.
 */
@RunWith(Parameterized::class)
class PeopleContractTest(private val server: String) {
  private class Cache : ServerCache {
    private val kept = HashMap<String, String>()
    override suspend fun read(account: AccountKey, key: String) = kept[key]
    override suspend fun write(account: AccountKey, key: String, value: String) {
      kept[key] = value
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

  private val fixtures = File(System.getProperty("gallery.contracts"), "people/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject.mapValues { RemoteId.parse(it.value.jsonPrimitive.content)!! }
  private fun id(name: String) = world.getValue(name)
  private val hasSpaces get() = server != "immich"

  private fun asking(user: String = "me", without: Set<String> = emptySet(), block: suspend (LiveCollectionLists) -> Unit) = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val web = MockWebServer()
    val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it != "world" && it.drop(4) !in without + "everybody-after" }, once = false)
    web.dispatcher = contract
    web.start()
    val capabilities = Capabilities(if (hasSpaces) Capability.entries.toSet() else emptySet(), loaded = true)
    val registry = ServerLists(scope, Sessions(Session(AccountKey(id(user), "here"), 1)), MutableStateFlow(ServerLink("x", ServerState.Reachable)), Cache())
    try {
      block(LiveCollectionLists(registry, { capabilities }) { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) })
      assertEquals(emptyList<String>(), contract.unmatched)
    } finally {
      scope.cancel()
      web.close()
    }
  }

  private suspend fun <T> ServerList<T>.read(): T {
    assertNull(refresh())
    return state.value.value!!
  }

  private fun shown(list: ServerList<List<ServerPerson>>, filter: PeopleFilter = PeopleFilter.All): List<Person> =
    peopleList(null, PeopleQuery(filter = filter), list.state.value, null, null).people

  @Test
  fun `everybody is listed with whose profile it is, favorites first, and nobody hidden or on too few`() = asking { lists ->
    val list = lists.people(null)
    list.read()
    val people = shown(list)
    if (!hasSpaces) {
      assertEquals(listOf("fay", "ann", "rex", "unnamed"), people.map { one -> world.entries.first { it.value == one.ref.id }.key })
      assertEquals("no count, no pets, no spaces", listOf(null, false, null), people[1].run { listOf(photos, isPet, ref.space) })
    } else {
      assertEquals(
        listOf("fay" to null, "bella" to "family", "ann" to null, "carl" to "watched", "rex" to null, "spaniel" to "family", "unnamed" to null, "blank" to "family").toSet(),
        people.map { one -> world.entries.first { it.value == one.ref.id }.key to one.ref.space?.let { if (it == id("family")) "family" else "watched" } }.toSet(),
      )
      assertEquals(listOf("Fay", "Bella"), people.take(2).map { it.name })
      assertEquals("those without a name are last", listOf("", ""), people.takeLast(2).map { it.name })
      assertEquals(listOf(1, 2), people.take(2).map { it.photos })
      assertEquals(setOf("Rex", "Spaniel"), people.filter { it.isPet }.map { it.name }.toSet())
    }
    assertEquals(LocalDate.of(1990, 1, 2), people.single { it.name == "Ann" }.birthDate)
    assertEquals(true, people.all { it.updatedAt != null })
  }

  @Test
  fun `the filter leaves pets or people, also where the server does not know it`() {
    // Stock Immich has no pets to ask for: the app never does.
    if (!hasSpaces) return
    asking { lists ->
      assertEquals(setOf("Rex", "Spaniel"), lists.people(null, PeopleFilter.Pets).read().map { it.name }.toSet())
      assertEquals(setOf("Fay", "Ann", "Bella", "Carl", ""), lists.people(null, PeopleFilter.People).read().map { it.name }.toSet())
      assertEquals(listOf("Spaniel"), lists.people(id("family"), PeopleFilter.Pets).read().map { it.name })
      assertEquals(listOf("Bella", ""), lists.people(id("family"), PeopleFilter.People).read().map { it.name })
    }
  }

  @Test
  fun `a space lists its own, by its own ids, and nobody else may ask`() = asking(without = setOf("photos-of-a-stranger", "person-of-a-stranger")) { lists ->
    if (!hasSpaces) {
      assertEquals(AppError.Unsupported, lists.people(id("family")).refresh())
      return@asking
    }
    val people = lists.people(id("family")).read()
    assertEquals(listOf(id("bella") to "Bella", id("spaniel") to "Spaniel", id("blank") to ""), people.map { it.id to it.name })
    assertEquals(setOf(id("family")), people.map { it.space }.toSet())
    assertEquals("as everybody's list has it", listOf(2, 1, 3), people.map { it.photos })
    assertEquals(AppError.Forbidden, lists.people(id("stranger")).refresh())
    assertEquals("Bella", lists.person(id("family"), id("bella")).read().name)
    assertEquals(setOf(id("bens"), id("bens2")), lists.photosOf(id("family"), id("bella")).read().toSet())
  }

  @Test
  fun `somebody who is no member sees none of it`() {
    if (hasSpaces) asking(without = setOf("photos", "person")) { lists ->
      assertEquals(AppError.Forbidden, lists.person(id("family"), id("bella")).refresh())
      assertEquals(AppError.Forbidden, lists.photosOf(id("family"), id("bella")).refresh())
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
