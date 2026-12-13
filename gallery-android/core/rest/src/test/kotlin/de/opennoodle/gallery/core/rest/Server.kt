package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerLists
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** A signed-in account and a server that answers as a test says, or as a real one was recorded (`tools/record_sharing.py`). */
class Server(me: RemoteId) : AutoCloseable {
  val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  val web = MockWebServer()
  val kept = ConcurrentHashMap<Pair<AccountKey, String>, String>()
  val link = MutableStateFlow(ServerLink("https://photos.test", ServerState.Reachable))
  val calls = CopyOnWriteArrayList<String>()

  private val cache = object : ServerCache {
    override suspend fun read(account: AccountKey, key: String) = kept[account to key]
    override suspend fun write(account: AccountKey, key: String, value: String) {
      kept[account to key] = value
    }

    override suspend fun clear(account: AccountKey) = kept.clear()
  }

  inner class Sessions(session: Session) : SessionPort {
    override val state = MutableStateFlow<SessionState>(SessionState.Active(session))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
    override suspend fun signOut() {
      state.value = SessionState.SignedOut
    }

    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      val result = work()
      if ((state.value as? SessionState.Active)?.session != session) return Outcome.Dropped
      commit(result)
      return Outcome.Committed
    }
  }

  val sessions = Sessions(Session(AccountKey(me, "here"), 1))
  val lists = ServerLists(scope, sessions, link, cache)
  val transport: (Session) -> HttpTransport = { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) }

  /** [answer] of "METHOD /path?query body". */
  fun answering(answer: (String) -> Pair<Int, String>) = apply {
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val query = request.url.encodedQuery?.let { "?$it" }.orEmpty()
        val call = "${request.method} ${request.url.encodedPath.removePrefix("/api")}$query ${request.body?.utf8().orEmpty()}".trim()
        calls += call
        val (code, body) = answer(call)
        return MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()
      }
    }
    web.start()
  }

  fun with(contract: Dispatcher) = apply {
    web.dispatcher = contract
    web.start()
  }

  override fun close() {
    scope.cancel()
    web.close()
  }
}

class Recorded(val server: String, set: String = "sharing") {
  private val folder = File(System.getProperty("gallery.contracts"), "$set/$server")
  private val world = Json.parseToJsonElement(File(folder, "world.json").readText()).jsonObject.mapValues { it.value.jsonPrimitive.content }
  fun text(name: String) = world.getValue(name)
  fun id(name: String) = RemoteId.parse(text(name))!!
  val names: List<String> get() = ContractFixtures.load(folder) { it != "world" }.map { it.name.drop(4) }
  fun contract(vararg only: String) = ContractDispatcher(ContractFixtures.load(folder) { it != "world" && it.drop(4) in only }, once = true)
}
