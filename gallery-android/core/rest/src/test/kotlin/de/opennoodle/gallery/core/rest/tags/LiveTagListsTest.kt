package de.opennoodle.gallery.core.rest.tags

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerList
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Capabilities
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The Tags page's calls on this server, an older one and stock Immich, and what stays on the phone of their answers (iOS `TagCallsTests`). */
class LiveTagListsTest {
  private class Cache : ServerCache {
    val kept = HashMap<String, String>()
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

  private val a = "11111111-1111-1111-1111-111111111111"
  private val b = "22222222-2222-2222-2222-222222222222"
  private val p = "33333333-3333-3333-3333-333333333333"
  private val q = "44444444-4444-4444-4444-444444444444"
  private fun id(text: String) = RemoteId.parse(text)!!

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val web = MockWebServer()
  private val cache = Cache()
  private val calls = CopyOnWriteArrayList<HttpUrl>()
  @Volatile private var isDown = false
  private val gallery = Capabilities(Capability.entries.toSet(), true)

  @After
  fun close() {
    scope.cancel()
    web.close()
  }

  private fun lists(server: Capabilities = gallery, answer: (HttpUrl) -> String?): LiveTagLists {
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        calls += request.url
        if (isDown) return MockResponse.Builder().code(503).build()
        val body = answer(request.url)
        return MockResponse.Builder().code(if (body == null) 400 else 200).addHeader("Content-Type", "application/json").body(body ?: """{"message":"no"}""").build()
      }
    }
    web.start()
    return again(server)
  }

  /** As after the app was opened again. */
  private fun again(server: Capabilities = gallery) =
    LiveTagLists(ServerLists(scope, Sessions(Session(AccountKey(RemoteId(1, 1), "here"), 1)), MutableStateFlow(ServerLink("x", ServerState.Reachable)), cache), { server }) { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) }

  private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(LONG) { block() } }

  private suspend fun <T> ServerList<T>.read(): T {
    assertNull(refresh())
    return state.value.value!!
  }

  private val HttpUrl.path get() = encodedPath.removePrefix("/api/")

  @Test
  fun `the list comes in one call and stays on the phone`() = test {
    val lists = lists {
      """[{"value":"Trips","tagIds":["$a","$b"],"assetCount":3,"coverAssetId":"$p"},{"value":"Trips/Ski","tagIds":["$b"],"assetCount":0},7]"""
    }
    val all = lists.all.read()
    assertEquals(listOf(TagEntry("Trips", listOf(id(a), id(b)), 3, id(p)), TagEntry("Trips/Ski", listOf(id(b)), 0)), all)
    assertEquals(listOf("tags/overview"), calls.map { it.path })
    isDown = true
    val offline = again().all
    assertNotNull(offline.refresh())
    assertEquals(all, offline.state.value.value)
  }

  /** `overview` is no tag's id there: the names, each once however many people have it, without counts and covers. */
  @Test
  fun `a server without the call lists the names`() = test {
    val lists = lists { if (it.path == "tags") """[{"id":"$a","value":"Trips"},{"id":"$b","value":"Trips"}]""" else null }
    assertEquals(listOf(TagEntry("Trips", listOf(id(a), id(b)))), lists.all.read())
  }

  @Test
  fun `a tag's photos are asked as the web asks them, by year, and kept`() = test {
    val lists = lists {
      when {
        it.path == "timeline/buckets" -> """[{"timeBucket":"2024-01-01","count":1},{"timeBucket":"2020-01-01","count":2}]"""
        it.queryParameter("timeBucket") == "2024-01-01" -> """{"id":["$p"]}"""
        else -> """{"id":["$q","$p"]}"""
      }
    }
    assertEquals(listOf(id(p), id(q)), lists.photos("Trips", listOf(id(a), id(b))).read())
    assertEquals(3, calls.size)
    for (call in calls) {
      assertEquals(listOf(a, b), call.queryParameterValues("tagIds"))
      assertEquals(listOf("true", null, "year"), listOf("withSharedSpaces", "visibility", "bucketSize").map(call::queryParameter))
    }
    isDown = true
    val offline = again()
    assertNotNull(offline.photos("Trips", emptyList()).refresh())
    assertEquals(listOf(id(p), id(q)), offline.photos("Trips", emptyList()).state.value.value)
    assertNotNull(offline.photos("Trips/Ski", emptyList()).refresh())
    assertNull(offline.photos("Trips/Ski", emptyList()).state.value.value)
  }

  /** Opened from a photo, a tag comes with that photo's id of it alone. */
  @Test
  fun `a path the list knows is asked by everybody's id of it`() = test {
    val lists = lists { if (it.path == "tags/overview") """[{"value":"Trips","tagIds":["$a","$b"],"assetCount":3}]""" else "[]" }
    lists.all.read()
    lists.photos("Trips", listOf(id(b))).read()
    assertEquals(listOf(a, b), calls.last().queryParameterValues("tagIds"))
  }

  @Test
  fun `an older server that wants a visibility gets one`() = test {
    val lists = lists {
      if (it.queryParameter("visibility") != "timeline") null
      else if (it.path == "timeline/buckets") """[{"timeBucket":"2024-01-01","count":1}]""" else """{"id":["$p"]}"""
    }
    assertEquals(listOf(id(p)), lists.photos("Trips", listOf(id(a))).read())
  }

  /** It ignores `tagIds`, and would answer with the whole library. */
  @Test
  fun `stock Immich is asked for one tag at a time, and an unknown server not at all`() = test {
    val lists = lists(Capabilities(emptySet(), true)) { if (it.path == "timeline/buckets") """[{"timeBucket":"2024-01-01","count":1}]""" else """{"id":["$p"]}""" }
    assertEquals(listOf(id(p)), lists.photos("Trips", listOf(id(a), id(b))).read())
    assertEquals(4, calls.size)
    for (call in calls) {
      assertEquals(1, call.queryParameterValues("tagId").size)
      assertTrue(call.queryParameterValues("tagIds").isEmpty() && call.queryParameter("withSharedSpaces") == null)
    }
    assertNotNull(again(Capabilities(emptySet(), false)).photos("Trips", listOf(id(a))).refresh())
    assertEquals(4, calls.size)
  }
}
