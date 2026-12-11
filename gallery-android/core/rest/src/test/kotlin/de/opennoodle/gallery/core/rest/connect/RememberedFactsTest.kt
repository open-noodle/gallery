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
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** What the server can do is known before it answers, also after a restart, and only to its own account. */
class RememberedFactsTest {
  private class Cache : ServerCache {
    val kept = ConcurrentHashMap<Pair<AccountKey, String>, String>()
    var reading: suspend () -> Unit = {}
    var writing: suspend () -> Unit = {}
    override suspend fun read(account: AccountKey, key: String): String? {
      reading()
      return kept[account to key]
    }
    override suspend fun write(account: AccountKey, key: String, value: String) {
      writing()
      kept[account to key] = value
    }
    override suspend fun clear(account: AccountKey) {
      kept.keys.removeAll { it.first == account }
    }
  }

  private class Sessions(session: Session) : SessionPort {
    /** Runs when what the server said is about to be committed. */
    var committing: () -> Unit = {}
    override val state = MutableStateFlow<SessionState>(SessionState.Active(session))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
    override suspend fun signOut() = error("")
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      val result = work()
      committing()
      commit(result)
      return Outcome.Committed
    }
  }

  private val account = AccountKey(RemoteId(1, 1), "here")

  private fun facts(
    cache: Cache,
    account: AccountKey,
    link: MutableStateFlow<ServerLink?>,
    web: MockWebServer,
    sessions: Sessions = Sessions(Session(account, 1)),
    block: suspend (LiveServerFacts) -> Unit,
  ) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    try {
      val facts = LiveServerFacts(scope, sessions, link, { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) }, cache)
      runBlocking { withTimeout(LONG) { block(facts) } }
    } finally {
      scope.cancel()
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  /** Without a server, on a clock of the test's own: once nothing more runs, what it shows is all it will. */
  private fun offline(cache: Cache, account: AccountKey, block: suspend TestScope.(LiveServerFacts) -> Unit) = runTest {
    val away = MutableStateFlow<ServerLink?>(ServerLink("x", ServerState.Unreachable))
    val facts = LiveServerFacts(backgroundScope, Sessions(Session(account, 1)), away, { error("no server is asked") }, cache)
    runCurrent()
    block(facts)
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
  }

  @Test
  fun `what one account's server said is not another's`() {
    val cache = Cache()
    cache.kept[account to "facts"] = """{"config":{"trashDays":30}}"""
    offline(cache, account) { assertEquals("its own", 30, it.state.value.config?.trashDays) }
    offline(cache, account.copy(local = "another")) { assertEquals(ServerFacts(), it.state.value) }
  }

  private fun web(answer: (String) -> MockResponse) = MockWebServer().apply {
    dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest) = answer(request.url.encodedPath.substringAfterLast('/'))
    }
    start()
  }

  private fun said(what: String) = MockResponse(
    body = when (what) {
      "version" -> """{"major":5,"minor":12,"patch":0}"""
      "features" -> """{"trash":true}"""
      else -> """{"trashDays":30}"""
    },
  )

  /** Whoever saw it may have made something of it when the process ends. */
  @Test
  fun `nothing is shown that a restart would not know`() = web(::said).use { web ->
    val cache = Cache()
    val writing = CompletableDeferred<Unit>()
    val disk = CompletableDeferred<Unit>()
    cache.writing = {
      writing.complete(Unit)
      disk.await()
    }
    facts(cache, account, MutableStateFlow(ServerLink("x", ServerState.Reachable)), web) {
      writing.await()
      assertEquals(ServerFacts(), it.state.value)
      disk.complete(Unit)
      it.state.first { f -> f.isComplete }
      assertEquals(1, cache.kept.size)
    }
  }

  @Test
  fun `what cannot be kept is shown all the same`() = web(::said).use { web ->
    val cache = Cache().apply { writing = { throw IllegalStateException("disk full") } }
    facts(cache, account, MutableStateFlow(null), web) {
      assertEquals("disk full", runCatching { it.refresh() }.exceptionOrNull()?.message)
      assertTrue(it.state.value.isComplete)
    }
  }

  /** The user asks before the first read of the disk is over, and the server says nothing. */
  @Test
  fun `an early question that is not answered takes nothing of what was known away`() = web { MockResponse(code = 503) }.use { web ->
    val cache = Cache()
    web(::said).use { good -> facts(cache, account, MutableStateFlow(ServerLink("x", ServerState.Reachable)), good) { it.state.first { f -> f.isComplete } } }
    val kept = cache.kept.toMap()
    val disk = CompletableDeferred<Unit>()
    cache.reading = { disk.await() }
    // The server has said all it will, and waits for the disk to be read before it is written down.
    val answered = CompletableDeferred<Unit>()
    val sessions = Sessions(Session(account, 1)).apply { committing = { answered.complete(Unit) } }
    facts(cache, account, MutableStateFlow(null), web, sessions) {
      coroutineScope {
        val asked = async(start = CoroutineStart.UNDISPATCHED) { it.refresh() }
        answered.await()
        disk.complete(Unit)
        asked.await()
      }
      it.state.first { f -> f.isComplete }
      assertEquals(kept, cache.kept.toMap())
    }
  }

  @Test
  fun `what a later version left in the cache is not an error`() {
    val cache = Cache()
    cache.kept[account to "facts"] = "[1]"
    offline(cache, account) { assertEquals(ServerFacts(), it.state.value) }
  }
}
