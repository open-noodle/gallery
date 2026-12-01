package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the server can do is known before it answers, also after a restart, and only to its own account. */
class RememberedFactsTest {
  private class Cache : ServerCache {
    val kept = HashMap<Pair<AccountKey, String>, String>()
    override suspend fun read(account: AccountKey, key: String) = kept[account to key]
    override suspend fun write(account: AccountKey, key: String, value: String) {
      kept[account to key] = value
    }
    override suspend fun clear(account: AccountKey) {
      kept.keys.removeAll { it.first == account }
    }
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

  private val account = AccountKey(RemoteId(1, 1), "here")

  private fun facts(cache: Cache, account: AccountKey, link: MutableStateFlow<ServerLink?>, web: MockWebServer, block: suspend (LiveServerFacts) -> Unit) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val facts = LiveServerFacts(scope, Sessions(Session(account, 1)), link, { HttpTransport(OkHttpClient(), { web.url("/api") }) }, cache)
      runBlocking { withTimeout(10_000) { block(facts) } }
    } finally {
      scope.cancel()
    }
  }

  @Test
  fun `a start without the server knows what it knew`() = MockWebServer().use { web ->
    var trash = true
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath.substringAfterLast('/')) {
        "version" -> MockResponse(body = """{"major":5,"minor":12,"patch":0}""")
        "features" -> MockResponse(body = """{"trash":$trash,"syncRequestTypes":["SharedSpacesV1"]}""")
        else -> MockResponse(body = """{"trashDays":30}""")
      }
    }
    web.start()
    val cache = Cache()
    val away = ServerLink("x", ServerState.Unreachable)
    val here = ServerLink("x", ServerState.Reachable)
    facts(cache, account, MutableStateFlow(here), web) { it.state.first { f -> f.isComplete } }
    facts(cache, account, MutableStateFlow(away), web) {
      val known = it.state.first { f -> f.isComplete }
      assertEquals(30, known.config?.trashDays)
      assertEquals(setOf("SharedSpacesV1"), known.features?.syncRequestTypes)
      assertTrue(Capability.Trash in known.capabilities())
    }
    // The server has changed its mind meanwhile: what it says now counts.
    trash = false
    facts(cache, account, MutableStateFlow(here), web) { it.state.first { f -> f.features?.trash == false } }
    facts(cache, account.copy(local = "another"), MutableStateFlow(away), web) {
      delay(300)
      assertEquals(ServerFacts(), it.state.value)
    }
  }

  @Test
  fun `what a later version left in the cache is not an error`() = MockWebServer().use { web ->
    web.start()
    val cache = Cache()
    cache.kept[account to "facts"] = "[1]"
    facts(cache, account, MutableStateFlow(null), web) {
      delay(300)
      assertEquals(ServerFacts(), it.state.value)
    }
  }
}
