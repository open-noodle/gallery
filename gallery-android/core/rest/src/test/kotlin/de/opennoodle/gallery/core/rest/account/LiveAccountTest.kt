package de.opennoodle.gallery.core.rest.account

import de.opennoodle.gallery.core.api.Outcome
import de.opennoodle.gallery.core.api.ServerCache
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** `user_service_test.dart`, `server_info.provider.dart`, `app_bar_dialog.dart`. */
class LiveAccountTest {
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
    override val state = MutableStateFlow<SessionState>(SessionState.Active(session))
    override suspend fun signIn(account: AccountKey, secret: SessionSecret) = error("")
    override suspend fun signOut() = error("")
    override suspend fun onUnauthorized(session: Session, fromVerifiedServer: Boolean) = error("")
    override suspend fun <T> run(session: Session, work: suspend () -> T, commit: suspend (T) -> Unit): Outcome {
      if ((state.value as? SessionState.Active)?.session != session) return Outcome.Dropped
      val result = work()
      if ((state.value as? SessionState.Active)?.session != session) return Outcome.Dropped
      commit(result)
      return Outcome.Committed
    }
  }

  private class Pictures : PictureStore {
    val kept = LinkedHashMap<String, ByteArray>()
    override fun read(version: String) = kept[version]
    override fun newest() = kept.values.lastOrNull()
    override fun write(version: String, bytes: ByteArray) {
      kept.clear()
      kept[version] = bytes
    }
    override fun clear() = kept.clear()
  }

  private val session = Session(AccountKey(RemoteId(1, 1), "here"), 1)
  private val sessions = Sessions(session)
  private val cache = Cache()
  private val stores = HashMap<AccountKey, Pictures>()
  private val link = MutableStateFlow<ServerLink?>(ServerLink("x", ServerState.Reachable))
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val web = MockWebServer()
  private val asked = CopyOnWriteArrayList<String>()
  private var user = """{"name":"Alice","email":"a@b","isAdmin":true,"avatarColor":"pink"}"""
  private var storage = """{"diskUse":"1.0 GiB","diskSize":"4.0 GiB","diskUsagePercentage":25.0,"more":1}"""
  private var upload = 201
  private var downloads = 0
  private var downloadFails = false

  @Before
  fun start() {
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        asked += "${request.method} ${request.url.encodedPath}"
        return when (request.url.encodedPath) {
          "/api/users/me" -> MockResponse(body = user)
          "/api/server/storage" -> MockResponse(body = storage)
          else -> {
            val body = request.body?.utf8().orEmpty()
            if ("name=\"file\"; filename=\"profile-picture.jpg\"" !in body || "image/jpeg" !in body || "JPEG" !in body) MockResponse(code = 400)
            else MockResponse(code = upload, body = if (upload == 400) """{"message":"too large"}""" else "{}")
          }
        }
      }
    }
    web.start()
  }

  @After
  fun stop() {
    scope.cancel()
    web.close()
  }

  private fun account() = LiveAccount(
    scope, sessions, link, { HttpTransport(OkHttpClient().patient(), { web.url("/api") }) },
    { _, path, query ->
      asked += "picture $path $query"
      downloads++
      if (downloadFails) throw AppException(AppError.Unreachable)
      "picture ${query.single().second}".encodeToByteArray()
    },
    cache, { stores.getOrPut(it) { Pictures() } },
  )

  private fun <T> soon(block: suspend () -> T): T = runBlocking { withTimeout(LONG) { block() } }

  private fun withPicture(changed: String) = """{"name":"Alice","profileImagePath":"/p","profileChangedAt":"$changed"}"""

  @Test
  fun `the user and the server's disk are read when the server answers`() {
    val account = account()
    soon { account.facts.first { it.storage != null } }
    assertEquals(AccountUser("Alice", "a@b", true, "pink"), account.facts.value.user)
    assertEquals(Usage("1.0 GiB", "4.0 GiB", .25f), account.facts.value.usage)
    assertNull(account.picture.value)
    assertEquals("no picture is asked for where there is none", 0, downloads)
  }

  @Test
  fun `what the server says is one line of plain text`() {
    user = """{"name":"Al\u202Eice\n\nx","email":"a\u0000@b${"x".repeat(1_000)}"}"""
    storage = """{"diskUse":"1\u2066.0 GiB","diskSize":"4.0\nGiB"}"""
    val account = account()
    soon { account.facts.first { it.storage != null } }
    val known = account.facts.value
    assertEquals(listOf("Alice x", "1.0 GiB", "4.0 GiB"), listOf(known.user?.name, known.storage?.diskUse, known.storage?.diskSize))
    assertEquals(200, known.user?.email?.length)
  }

  @Test
  fun `a quota counts for more than the disk`() {
    user = """{"quotaSizeInBytes":2147483648,"quotaUsageInBytes":3221225472}"""
    val account = account()
    val usage = soon { account.facts.first { it.storage != null } }.usage!!
    assertEquals("3.0 GiB of 2.0 GiB", "${usage.used} of ${usage.total}")
    assertEquals(1f, usage.fraction)
    assertEquals(Usage("1.0 GiB", "4.0 GiB", .25f), AccountFacts(AccountUser(quotaSizeInBytes = 0), ServerStorage("1.0 GiB", "4.0 GiB", 25.0)).usage)
    assertNull(AccountFacts(AccountUser()).usage)
    assertEquals(0f, Usage("", "", Float.NaN).fraction)
  }

  @Test
  fun `sizes are written as the server writes them`() {
    assertEquals(
      listOf("0 B", "1023 B", "1.0 KiB", "1.5 MiB", "100.0 GiB", "8.0 EiB"),
      listOf(0L, 1023, 1024, 1_572_864, 107_374_182_400, Long.MAX_VALUE).map(::formatBytes),
    )
  }

  @Test
  fun `a start without the server shows what was known, picture and all`() {
    user = withPicture("1")
    val first = account()
    soon { first.picture.first { it != null } }
    link.value = ServerLink("x", ServerState.Unreachable)
    web.close()
    val again = account()
    soon { again.picture.first { it != null } }
    assertEquals("Alice", again.facts.value.user?.name)
    assertNotNull(again.facts.value.usage)
    assertEquals("picture 1", again.picture.value!!.decodeToString())
    assertEquals(1, downloads)
  }

  /** Whoever saw it may have made something of it when the process ends. */
  @Test
  fun `nothing is shown that a restart would not know`() {
    val writing = CompletableDeferred<Unit>()
    val disk = CompletableDeferred<Unit>()
    cache.writing = {
      writing.complete(Unit)
      disk.await()
    }
    val account = account()
    soon { writing.await() }
    assertEquals(AccountFacts(), account.facts.value)
    disk.complete(Unit)
    soon { account.facts.first { it.storage != null } }
    assertEquals(1, cache.kept.size)
  }

  /** The user asks before the first read of the disk is over, and the server says nothing. */
  @Test
  fun `an early question that is not answered takes nothing of what was known away`() {
    soon { account().facts.first { it.storage != null } }
    val kept = cache.kept.toMap()
    user = "<html>"
    storage = "<html>"
    asked.clear()
    val disk = CompletableDeferred<Unit>()
    cache.reading = { disk.await() }
    link.value = null
    val again = account()
    soon {
      coroutineScope {
        val question = async(start = CoroutineStart.UNDISPATCHED) { again.refresh() }
        while (asked.size < 2) delay(5)
        delay(100)
        disk.complete(Unit)
        question.await()
      }
    }
    assertEquals("Alice", soon { again.facts.first { it.storage != null } }.user?.name)
    assertEquals(kept, cache.kept.toMap())
  }

  @Test
  fun `the picture is fetched once per change, and goes when the user has none`() {
    user = withPicture("1")
    val account = account()
    soon { account.picture.first { it != null } }
    soon { account.refresh() }
    assertEquals(1, downloads)
    user = withPicture("2")
    soon { account.refresh() }
    assertEquals("picture 2", account.picture.value!!.decodeToString())
    user = withPicture("")
      .replace("/p", "")
    soon { account.refresh() }
    assertNull(account.picture.value)
    assertTrue(stores.getValue(session.account).kept.isEmpty())
  }

  @Test
  fun `a picture that cannot be read now leaves the one there is`() {
    user = withPicture("1")
    val account = account()
    soon { account.picture.first { it != null } }
    user = withPicture("2")
    downloadFails = true
    soon { account.refresh() }
    assertEquals("picture 1", account.picture.value!!.decodeToString())
  }

  @Test
  fun `what cannot be read now stays as it was`() {
    val account = account()
    soon { account.facts.first { it.storage != null } }
    user = "<html>"
    storage = "[]"
    soon { account.refresh() }
    assertEquals("Alice", account.facts.value.user?.name)
    assertEquals("1.0 GiB", account.facts.value.storage?.diskUse)
  }

  @Test
  fun `a new picture is sent, and shown as the server has it`() {
    val account = account()
    soon { account.facts.first { it.storage != null } }
    user = withPicture("3")
    assertNull(soon { account.setPicture("JPEG".encodeToByteArray()) })
    assertEquals("picture 3", account.picture.value!!.decodeToString())
    assertTrue("POST /api/users/profile-image" in asked)
  }

  @Test
  fun `a picture the server refuses changes nothing`() {
    val account = account()
    soon { account.facts.first { it.storage != null } }
    upload = 400
    assertEquals(AppError.Validation("too large"), soon { account.setPicture("JPEG".encodeToByteArray()) })
    assertNull(account.picture.value)
  }

  @Test
  fun `another account sees nothing of the first`() {
    user = withPicture("1")
    val account = account()
    soon { account.picture.first { it != null } }
    link.value = ServerLink("x", ServerState.Unreachable)
    sessions.state.value = SessionState.Active(Session(AccountKey(RemoteId(2, 2), "there"), 2))
    soon { account.facts.first { it == AccountFacts() } }
    soon { account.picture.first { it == null } }
    sessions.state.value = SessionState.SignedOut
    assertEquals(AppError.Unauthorized, soon { account.setPicture("JPEG".encodeToByteArray()) })
  }
}
