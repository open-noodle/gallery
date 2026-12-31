package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.AddressCheck
import de.opennoodle.gallery.core.api.AddressSettings
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.KnownAddress
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SessionStore
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.api.StoredSession
import de.opennoodle.gallery.core.http.FakeServer.Companion.json
import de.opennoodle.gallery.core.http.FakeServer.Companion.page
import de.opennoodle.gallery.core.http.FakeServer.Companion.redirect
import de.opennoodle.gallery.core.http.FakeServer.Companion.refusal
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * `auth.service_test.dart` (setOpenApiServiceEndpoint), `external_endpoints_test.dart`, `external_network_preference_test.dart`, with
 * the rules for what may be sent where.
 */
class AddressSwitcherTest {
  @get:Rule val folder = TemporaryFolder()

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val alice = AccountKey(RemoteId(0, 1), "a")
  private val bob = AccountKey(RemoteId(0, 2), "b")

  /** Where the sign-in was; [lan] is at home, [first] and [second] elsewhere. */
  private val signedInAt = FakeServer().start()
  private val lan = FakeServer().start()
  private val first = FakeServer().start()
  private val second = FakeServer().start()
  private val servers = listOf(signedInAt, lan, first, second)
  private val network = FakeNetwork()
  private val foreground = MutableStateFlow(false)
  private val redactor = Redactor()
  private val log by lazy { FileLog({ folder.root.resolve("log") }, redactor) }
  private val store = object : SessionStore {
    @Volatile var value = StoredSession()
    override suspend fun load() = value
    override suspend fun save(stored: StoredSession) {
      value = stored
    }

    override suspend fun destroySecret(reason: SessionEnd) {
      value = value.copy(secret = null)
    }
  }
  private val cipher = MemoryCipher()
  private fun settingsFile() = SealedFile(File(folder.root, "settings"), cipher, StoredNetwork.serializer()) { throw it }
  private val settings by lazy { NetworkSettings(settingsFile()) }
  private val sessions by lazy { runBlocking { SessionManager.restore(scope, store, listOf(clearAddresses(settings))) { throw it } } }
  private var wifi: String? = "Home"
  private val asked = AtomicInteger()
  private val tls = HeldCertificate.Builder().addSubjectAlternativeName("photos.test").build()
  private val trusts = HandshakeCertificates.Builder().addTrustedCertificate(tls.certificate).build()
  /** Whose a request is: each test's client says so, and what it sent where, from which code. */
  private val run = java.util.UUID.randomUUID().toString().take(8)
  private val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
  private val base by lazy {
    patientClient(log).newBuilder().dns { listOf(InetAddress.getByName("127.0.0.1")) }
      .addNetworkInterceptor { chain ->
        val request = chain.request()
        sent += "${request.url.encodedPath} ${request.headers.names()} from " +
          Throwable().stackTrace.filter { "opennoodle" in it.className }.take(6).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        // After the app's own guard, which is the interceptor before: the network it let the request go out on.
        chain.proceed(request.newBuilder().header(RUN, run).header(SENT_ON, java.net.URLEncoder.encode(network.place ?: "none", "UTF-8")).build())
      }
      .sslSocketFactory(trusts.sslSocketFactory(), trusts.trustManager).build()
  }
  private var process = SupervisorJob()
  private lateinit var connection: ServerConnection
  private lateinit var switcher: AddressSwitcher
  private lateinit var session: Session

  init {
    servers.forEach { it.me(alice) }
  }

  @After
  fun stop() {
    scope.cancel()
    servers.forEach { it.web.close() }
  }

  private companion object {
    const val RUN = "X-Test-Run"
    const val SENT_ON = "X-Test-Network"
  }

  private fun FakeServer.me(account: AccountKey?) {
    answers["/api/users/me"] = { request ->
      if (account != null && "immich_access_token=a-token" in request.headers["Cookie"].orEmpty()) json("""{"id":"${account.userId}"}""") else refusal()
    }
  }

  private val FakeServer.url: HttpUrl get() = web.url("/")
  private val FakeServer.endpoint: String get() = "${web.url("/api")}"

  /** An address that is not this machine itself. */
  private fun FakeServer.named(host: String = "nas.lan"): HttpUrl = url.newBuilder().host(host).build()

  private val FakeServer.secrets get() = requests.filter { it.headers["Cookie"] != null || it.headers["X-Proxy"] != null || it.headers["Authorization"] != null }

  private fun start(endpoint: HttpUrl = signedInAt.web.url("/api"), verified: Set<String> = setOf(endpoint.origin)) = runBlocking {
    session = sessions.signIn(alice, SessionSecret("$endpoint", "a-token", SignedInUser("", ""), setOf(endpoint.origin), verified))
    open()
  }

  /** As a new process: the one before is gone, and what it was still asking changes nothing. */
  private fun open() {
    runBlocking { process.cancelAndJoin() }
    process = SupervisorJob(scope.coroutineContext.job)
    val scope = scope + process
    val before = network.listeners
    connection = ServerConnection(scope, sessions, base, { settings.state.value.headersFor(it) }, network, foreground, log, waits = patient)
    switcher = AddressSwitcher(
      scope, sessions, connection, settings, network, foreground,
      { asked.incrementAndGet(); wifi }, redactor, log,
    )
    eventually("both listen to the network") { network.listeners == before + 2 }
  }

  private fun on() = runBlocking {
    switcher.disclose()
    switcher.setEnabled(true)
  }

  private fun add(server: FakeServer): Int = runBlocking { switcher.addExternal("${server.url}")!!.also { switcher.check(it) } }

  private fun local(address: String, yes: Boolean = true): Int = runBlocking {
    switcher.setWifi("Home")
    switcher.setLocal(address)!!.also { id ->
      switcher.check(id)
      if (yes) (check(id) as? AddressCheck.Question)?.let { switcher.check(id, it) }
    }
  }

  /** Once the screen has it. */
  private fun shown(): AddressSettings {
    val stored = settings.state.value.addresses
    fun shown(of: StoredAddress) = KnownAddress(of.id, AddressSwitcher.parse(of.address)!!.forDisplay())
    val wanted = AddressSettings(stored.enabled, stored.disclosed, stored.wifi, stored.local?.let(::shown), stored.external.map(::shown))
    eventually("shown") { switcher.settings.value == wanted }
    return switcher.settings.value
  }

  private fun check(id: Int) = switcher.checks.value[id] ?: AddressCheck.Unchecked

  private val endpoint get() = sessions.secret?.endpoint

  private fun choose() = runBlocking { switcher.choose() }

  // What Flutter's tests say

  @Test
  fun `off, nothing is asked, not even the name of the Wi-Fi`() {
    start()
    local("${lan.url}")
    runBlocking { switcher.disclose() }
    asked.set(0)
    assertFalse(choose())
    assertEquals(0, asked.get())
    assertEquals(signedInAt.endpoint, endpoint)
  }

  @Test
  fun `the name of the Wi-Fi is not read before the user agreed to it`() {
    start()
    local("${lan.url}")
    runBlocking { switcher.setEnabled(true) }
    asked.set(0)
    assertFalse(choose())
    assertFalse(runBlocking { switcher.useCurrent() })
    assertEquals(0, asked.get())
    assertEquals(signedInAt.endpoint, endpoint)
  }

  @Test
  fun `on the Wi-Fi with that name the local address is used`() {
    start()
    local("${lan.url}")
    add(first)
    on()
    assertTrue(choose())
    assertEquals(lan.endpoint, endpoint)
    assertEquals("${lan.url}".removeSuffix("/"), connection.link.value?.address)
  }

  @Test
  fun `on another Wi-Fi, or none, the first of the others is used`() {
    start()
    local("${lan.url}")
    add(first)
    add(second)
    on()
    for (name in listOf("Café", null)) {
      wifi = name
      assertTrue(choose())
      assertEquals(first.endpoint, endpoint)
    }
  }

  @Test
  fun `one that fails, however, is passed over`() {
    start()
    val ids = listOf(first, second).map(::add)
    wifi = "Café"
    on()
    val failures = mapOf(
      "an error" to { first.answers["/api/users/me"] = { json("{}", 503) } },
      "a page" to { first.answers["/api/users/me"] = { page() } },
      "another's" to { first.me(bob) },
      "gone" to { first.web.close() },
    )
    for ((what, fail) in failures) {
      fail()
      assertTrue(what, choose())
      assertEquals(what, second.endpoint, endpoint)
      assertEquals(what, if (what == "another's") AddressCheck.AnotherServer else AddressCheck.Unreachable, check(ids[0]))
    }
  }

  @Test
  fun `where the local address does not answer, one of the others does`() {
    start()
    local("${lan.url}")
    add(first)
    on()
    lan.web.close()
    assertTrue(choose())
    assertEquals(first.endpoint, endpoint)
  }

  @Test
  fun `where none answers it stays where it is`() {
    start()
    local("${lan.url}")
    add(first)
    on()
    assertTrue(choose())
    servers.forEach { it.answers["/api/users/me"] = { json("{}", 503) } }
    assertFalse(choose())
    assertEquals(lan.endpoint, endpoint)
  }

  @Test
  fun `no name that was set is not the name of no Wi-Fi`() {
    start()
    runBlocking { switcher.setLocal("${lan.url}")!!.let { switcher.check(it) } }
    add(first)
    on()
    wifi = null
    assertTrue(choose())
    assertEquals(first.endpoint, endpoint)
  }

  @Test
  fun `what an address is`() {
    for ((text, shown) in listOf(
      "https://photos.example.com" to "https://photos.example.com",
      "http://192.168.1.2:2283" to "http://192.168.1.2:2283",
      "https://photos.example.com/gallery/api" to "https://photos.example.com/gallery",
      "http://[::1]:2283" to "http://[::1]:2283",
      "  https://photos.example.com  " to "https://photos.example.com",
      "https://me:secret@photos.example.com" to "https://photos.example.com",
      // As at sign-in, a host alone is meant as https.
      "photos.example.com" to "https://photos.example.com",
      "photos.example.com:2283/x" to "https://photos.example.com:2283/x",
      "" to null, "  " to null, "https://" to null, "/gallery" to null, "https:///gallery" to null, "ftp://photos.example.com" to null,
      "mailto:a@b" to null, "a b" to null, "me:secret@photos.example.com" to null, "https://x/${"y".repeat(2_000)}" to null,
    )) assertEquals(text, shown, AddressSwitcher.parse(text)?.forDisplay())
  }

  @Test
  fun `an address is kept whether it answers or not, in its order, across a restart`() = runBlocking {
    start()
    val gone = switcher.addExternal("https://gone.test:${second.web.port}")!!
    val there = add(first)
    val third = switcher.addExternal(" https://photos.example.com/x ")!!
    second.web.close()
    switcher.check(gone)
    assertNull(switcher.addExternal("ftp://x"))
    assertEquals(AddressCheck.Works, check(there))
    assertNotNull(switcher.setLocal("http://nas.lan"))
    switcher.moveExternal(third, 0)
    switcher.moveExternal(there, 9)
    val kept = shown()
    assertEquals(listOf("https://photos.example.com/x", "https://gone.test:${second.web.port}", "${first.url}".removeSuffix("/")), kept.external.map { it.address })
    val again = NetworkSettings(settingsFile()).state.value.addresses
    assertEquals(kept.external.map { it.id }, again.external.map { it.id })
    open()
    assertEquals(kept, shown())
    assertEquals("nothing is known of them after a restart", emptyMap<Int, AddressCheck>(), switcher.checks.value)
    switcher.removeExternal(gone)
    assertEquals(listOf(third, there), shown().external.map { it.id })
  }

  @Test
  fun `it is kept before its check ends`() = runBlocking {
    start()
    val answer = CountDownLatch(1)
    first.answers["/api/server/ping"] = { answer.awaitLong(); json("""{"res":"pong"}""") }
    val id = switcher.addExternal("${first.url}")!!
    val checking = launch(Dispatchers.Default) { switcher.check(id) }
    eventually("asked") { check(id) == AddressCheck.Checking && first.requests.isNotEmpty() }
    assertEquals(listOf(id), settings.state.value.addresses.external.map { it.id })
    answer.countDown()
    checking.join()
    assertEquals(AddressCheck.Works, check(id))
  }

  @Test
  fun `a late answer says nothing about another address, nor about one that is gone`() = runBlocking {
    start()
    val answer = CountDownLatch(1)
    first.answers["/api/server/ping"] = { answer.awaitLong(); json("{}", 500) }
    val id = switcher.addExternal("${first.url}")!!
    val removed = switcher.addExternal("http://127.0.0.1:${first.web.port}")!!
    val checking = listOf(id, removed).map { launch(Dispatchers.Default) { switcher.check(it) } }
    eventually("asked") { first.paths.count { it == "/api/server/ping" } == 2 }
    assertTrue(switcher.changeExternal(id, "${second.url}"))
    assertEquals(AddressCheck.Unchecked, check(id))
    switcher.check(id)
    assertEquals(AddressCheck.Works, check(id))
    switcher.removeExternal(removed)
    answer.countDown()
    checking.forEach { it.join() }
    assertEquals(mapOf<Int, AddressCheck>(id to AddressCheck.Works), switcher.checks.value)
    assertFalse("no address", switcher.changeExternal(id, "nonsense here"))
    assertFalse("gone", switcher.changeExternal(removed, "${second.url}"))
  }

  @Test
  fun `of two checks the newer one counts`() = runBlocking {
    start()
    val answer = CountDownLatch(1)
    val asked = AtomicInteger()
    first.answers["/api/server/ping"] = {
      if (asked.incrementAndGet() == 1) {
        answer.awaitLong()
        json("{}", 500)
      } else {
        json("""{"res":"pong"}""")
      }
    }
    val id = switcher.addExternal("${first.url}")!!
    val older = launch(Dispatchers.Default) { switcher.check(id) }
    eventually("asked") { asked.get() == 1 }
    switcher.check(id)
    answer.countDown()
    older.join()
    assertEquals(AddressCheck.Works, check(id))
  }

  // What may be sent where

  @Test
  fun `a Wi-Fi with the right name proves nothing, and nothing is sent to a plain address on a network that is new`() {
    runBlocking { settings.setHeaders(lan.named().origin, listOf(CustomHeader("X-Proxy", "secret"))) }
    start()
    val id = local("${lan.named()}")
    assertEquals(AddressCheck.Works, check(id))
    add(first)
    on()
    assertTrue(choose())
    assertEquals("${lan.named()}api", endpoint)
    // What the switcher began at home ends there, before the network changes.
    eventually("nothing under way") { base.dispatcher.runningCallsCount() == 0 }
    network.place = "somebody else's"
    lan.requests.clear()
    assertTrue(choose())
    assertEquals(first.endpoint, endpoint)
    // A check under way when the network changed may still ask whether anything answers there, with nothing of the account
    // (ServerConnectionTest): that is all it may get.
    assertEquals(
      lan.requests.joinToString("\n") { "${it.url} run ${it.headers[RUN]} (this $run) on ${it.headers[SENT_ON]} ${it.headers.names()}" } + "\nsent:\n" + sent.joinToString("\n"),
      emptyList<String>(), lan.secrets.filter { it.headers[SENT_ON] != "home" }.map { it.url.encodedPath },
    )
    assertEquals(
      lan.requests.joinToString("\n") { "${it.url} run ${it.headers[RUN]} (this $run) on ${it.headers[SENT_ON]} ${it.headers.names()}" } + "\nsent:\n" + sent.joinToString("\n"),
      emptyList<String>(), lan.paths.filter { it != "/api/server/ping" },
    )
    assertEquals(AddressCheck.NewNetwork, check(id))
    // Back home, and where the user checks it.
    network.place = "home"
    assertTrue(choose())
    assertEquals("${lan.named()}api", endpoint)
  }

  @Test
  fun `on a new network the user's check makes it usable there`() = runBlocking {
    start()
    val id = local("${lan.named()}")
    network.moveTo("work")
    eventually("connections of the old network are gone") { base.connectionPool.connectionCount() == 0 }
    assertEquals(listOf(lan.named().inAscii()), listOf(ask(id)).map { (it as AddressCheck.PlainHttp).server })
    lan.requests.clear()
    switcher.check(id, check(id) as AddressCheck.Question)
    assertEquals(AddressCheck.Works, check(id))
    on()
    assertTrue(choose())
    assertEquals("${lan.named()}api", endpoint)
  }

  private suspend fun ask(id: Int): AddressCheck {
    switcher.check(id)
    return check(id)
  }

  @Test
  fun `before plain http is used the user is warned, and nothing at all was sent`() = runBlocking {
    settings.setHeaders(lan.named().origin, listOf(CustomHeader("X-Proxy", "secret")))
    start()
    val id = switcher.addExternal("${lan.named()}")!!
    assertEquals(AddressCheck.PlainHttp(lan.named().inAscii()), ask(id))
    assertEquals(emptyList<String>(), lan.paths)
    on()
    choose()
    assertEquals("nor by itself", emptyList<String>(), lan.paths)
    switcher.check(id, AddressCheck.PlainHttp(""))
    assertEquals(AddressCheck.Works, check(id))
  }

  @Test
  fun `one that was only typed is asked by itself over https, which proves who answers`() = runBlocking {
    second.web.close()
    val secure = FakeServer().apply {
      web.useHttps(HandshakeCertificates.Builder().heldCertificate(tls).build().sslSocketFactory())
      me(alice)
      start()
    }
    try {
      start()
      val address = "https://photos.test:${secure.web.port}"
      val id = switcher.addExternal(address)!!
      on()
      wifi = "Café"
      eventually("moved") { endpoint == "$address/api" }
      assertTrue(secure.paths.contains("/.well-known/immich"))
      // What came of it is told just after the move.
      eventually("told") { check(id) == AddressCheck.Works }
      assertEquals("$address/api", settings.state.value.addresses.external.single().endpoint)
      // Another's server: nothing becomes of it.
      secure.me(bob)
      val mistaken = switcher.addExternal("$address/other")!!
      assertEquals(AddressCheck.NotAServer, ask(mistaken))
    } finally {
      secure.web.close()
    }
  }

  @Test
  fun `another account's server is never used`() = runBlocking {
    start()
    first.me(bob)
    val id = add(first)
    assertEquals(AddressCheck.AnotherServer, check(id))
    on()
    choose()
    assertEquals(signedInAt.endpoint, endpoint)
    first.me(null)
    assertEquals(AddressCheck.AnotherServer, ask(id))
  }

  @Test
  fun `where an address sends is asked first, and gets nothing of anybody's`() = runBlocking {
    start()
    for (path in listOf("/.well-known/immich", "/api/server/ping")) first.answers[path] = { redirect("${second.url}login?x=1") }
    val id = switcher.addExternal("${first.url}")!!
    val question = ask(id) as AddressCheck.Redirect
    assertEquals(AddressCheck.Redirect(first.url.inAscii(), second.url.inAscii()), question)
    assertEquals(0, second.secrets.size)
    switcher.check(id, AddressCheck.Redirect(first.url.inAscii(), lan.url.inAscii()))
    assertEquals("a question nobody asked", question, check(id))
    switcher.changeExternal(id, "${lan.url}")
    switcher.check(id, question)
    assertEquals("an answer about what was there before", "${lan.url}".removeSuffix("/"), shown().external.single().address)
    switcher.changeExternal(id, "${first.url}")
    assertEquals(question, ask(id))
    switcher.check(id, question)
    assertEquals(AddressCheck.Works, check(id))
    assertEquals("${second.url}".removeSuffix("/"), shown().external.single().address)
  }

  @Test
  fun `the headers of one address are not another's`() = runBlocking {
    settings.setHeaders(first.url.origin, listOf(CustomHeader("X-Proxy", "secret")))
    start()
    val ids = listOf(first, second).map(::add)
    assertTrue(first.requests.all { it.headers["X-Proxy"] == "secret" })
    assertTrue(second.requests.none { it.headers["X-Proxy"] != null })
    assertEquals(listOf(first.url.origin, second.url.origin), ids.map(switcher::originOf))
  }

  @Test
  fun `a password in an address is kept, and neither shown nor logged`() = runBlocking {
    start()
    val text = "${first.url.newBuilder().username("me").password("hunter2").build()}"
    val id = switcher.addExternal(text)!!
    assertEquals(AddressCheck.Works, ask(id))
    assertEquals(setOf("Basic bWU6aHVudGVyMg=="), first.requests.map { it.headers["Authorization"] }.toSet())
    val shown = shown().external.single().address
    assertFalse(shown, "hunter2" in shown)
    assertTrue("what is shown, saved again, changes nothing", switcher.changeExternal(id, shown))
    assertEquals(text, settings.state.value.addresses.external.single().address)
    assertFalse("hunter2" in switcher.savable(text))
    assertEquals("photos.exam", switcher.savable("photos.exam"))
    assertEquals("", switcher.savable("https:/me:hunter2@x"))
    on()
    wifi = "Café with a name"
    assertTrue(choose())
    log.write(de.opennoodle.gallery.core.api.LogLevel.Error, "x", "failed at $text and ${first.endpoint}")
    val logged = log.tail(1_000).joinToString("\n")
    for (secret in listOf("hunter2", "Café with a name", "Home", "a-token")) assertFalse(secret, secret in logged)
    assertTrue(logged, "number 1 of the others" in logged)
    assertFalse("hunter2" in File(folder.root, "settings").readBytes().decodeToString())
  }

  // The session's

  @Test
  fun `signing out forgets it all, the server's end of the session does not`() = runBlocking {
    start()
    local("${lan.url}")
    val id = add(first)
    on()
    sessions.onUnauthorized(session, fromVerifiedServer = true)
    assertEquals(listOf(id), settings.state.value.addresses.external.map { it.id })
    assertTrue(settings.state.value.addresses.disclosed)
    val again = sessions.signIn(alice, SessionSecret(second.endpoint, "a-token", SignedInUser("", ""), setOf(second.url.origin), setOf(second.url.origin)))
    choose()
    assertEquals("not confirmed in this session, and not https", second.endpoint, endpoint)
    switcher.check(id)
    assertTrue(choose())
    assertEquals(first.endpoint, endpoint)
    assertTrue(sessions.active?.session == again)
    sessions.signOut()
    assertEquals(StoredAddresses(), settings.state.value.addresses)
    assertEquals(AddressSettings(), shown())
  }

  @Test
  fun `another account gets none of it`() = runBlocking {
    start()
    add(first)
    on()
    sessions.signIn(bob, SessionSecret(second.endpoint, "b-token", SignedInUser("", "")))
    assertEquals(emptyList<StoredAddress>(), settings.state.value.addresses.external)
    assertFalse(settings.state.value.addresses.disclosed)
  }

  @Test
  fun `where the sign-in was is the last to be tried, and where turning it off leads back to`() = runBlocking {
    start()
    local("${lan.url}")
    add(first)
    on()
    assertTrue(choose())
    assertEquals(lan.endpoint, endpoint)
    wifi = "Café"
    first.web.close()
    assertTrue(choose())
    assertEquals(signedInAt.endpoint, endpoint)
    wifi = "Home"
    assertTrue(choose())
    assertEquals(lan.endpoint, endpoint)
    switcher.setEnabled(false)
    assertEquals(signedInAt.endpoint, endpoint)
    // Turned on at another address, it still knows.
    switcher.setEnabled(true)
    eventually("local") { endpoint == lan.endpoint }
    switcher.setEnabled(false)
    switcher.setEnabled(true)
    eventually("local") { endpoint == lan.endpoint }
    assertEquals(signedInAt.endpoint, settings.state.value.addresses.home)
  }

  @Test
  fun `the Wi-Fi and the address in use become the local ones`() = runBlocking {
    start()
    switcher.disclose()
    wifi = "Cabin"
    assertTrue(switcher.useCurrent())
    val local = shown().local
    assertEquals("Cabin" to "${signedInAt.url}".removeSuffix("/"), shown().wifi to local?.address)
    wifi = null
    assertFalse("the name cannot be read", switcher.useCurrent())
    assertEquals("Cabin" to local, shown().wifi to shown().local)
    switcher.setEnabled(true)
    wifi = "Cabin"
    assertTrue(choose())
    assertEquals(signedInAt.endpoint, endpoint)
    assertNull(switcher.setLocal(null))
    assertNull(shown().local)
    switcher.setWifi("  ")
    assertNull(shown().wifi)
  }

  // When

  @Test
  fun `it looks when the process starts without a screen, when the network changes, and when a screen comes up`() {
    start()
    local("${lan.url}")
    add(first)
    on()
    eventually("turned on") { endpoint == lan.endpoint }
    wifi = "Café"
    network.moveTo("café")
    eventually("another network") { endpoint == first.endpoint }
    wifi = "Home"
    foreground.value = true
    eventually("in front") { endpoint == lan.endpoint }
    foreground.value = false
    wifi = "Café"
    // Another process.
    open()
    eventually("a new process") { endpoint == first.endpoint }
  }

  @Test
  fun `it looks when the address in use stops answering, and the rest of the app goes on there`() {
    start()
    val ids = listOf(first, second).map(::add)
    wifi = "Café"
    foreground.value = true
    on()
    eventually("first") { endpoint == first.endpoint && connection.link.value?.state == ServerState.Reachable }
    first.web.close()
    runBlocking { connection.check() }
    eventually("second") { endpoint == second.endpoint && connection.link.value?.state == ServerState.Reachable }
    assertEquals(AddressCheck.Unreachable, check(ids[0]))
    assertEquals("${second.url}".removeSuffix("/"), connection.link.value?.address)
  }

  @Test
  fun `without a network nobody is asked`() {
    start()
    add(first)
    on()
    // Once the server was asked how it is after the move, nothing is on its way any more.
    eventually("first") { endpoint == first.endpoint && connection.link.value?.state == ServerState.Reachable }
    network.place = null
    first.requests.clear()
    assertFalse(choose())
    assertEquals(emptyList<String>(), first.paths)
  }

  @Test
  fun `a session that ends while it is looking is not moved`() = runBlocking {
    start()
    add(first)
    val reached = CompletableDeferred<Unit>()
    val answer = CountDownLatch(1)
    first.answers["/api/users/me"] = {
      reached.complete(Unit)
      answer.awaitLong()
      json("""{"id":"${alice.userId}"}""")
    }
    on()
    reached.await()
    val next = sessions.signIn(alice, SessionSecret(second.endpoint, "a-token", SignedInUser("", ""), setOf(second.url.origin), setOf(second.url.origin)))
    answer.countDown()
    Thread.sleep(300)
    assertEquals(second.endpoint, endpoint)
    assertTrue(sessions.active?.session == next)
  }

  @Test
  fun `what was said of an address is not said of the next session's address`() = runBlocking {
    start()
    val id = add(first)
    assertEquals(AddressCheck.Works, check(id))
    sessions.signOut()
    val at = signedInAt.web.url("/api")
    session = sessions.signIn(alice, SessionSecret("$at", "a-token", SignedInUser("", ""), setOf(at.origin), setOf(at.origin)))
    switcher.disclose()
    assertTrue(switcher.useCurrent())
    val local = settings.state.value.addresses.local!!
    assertEquals("the same number again", id, local.id)
    eventually("forgotten") { check(local.id) == AddressCheck.Unchecked }
  }

  @Test
  fun `a new password for a proxy is kept, the same address retyped keeps the old`() = runBlocking {
    start()
    val at = lan.named()
    val old = "${at.newBuilder().username("me").password("old").build()}"
    val id = switcher.setLocal(old)!!
    assertEquals(id, switcher.setLocal(at.forDisplay()))
    assertTrue("shown without it, saved as shown", "old" in settings.state.value.addresses.local!!.address)
    val new = "${at.newBuilder().username("me").password("new").build()}"
    assertNotNull(switcher.setLocal(new))
    assertTrue("new" in settings.state.value.addresses.local!!.address)
    val other = switcher.addExternal(old)!!
    assertTrue(switcher.changeExternal(other, new))
    assertTrue("new" in settings.state.value.addresses.external.single().address)
  }

  @Test
  fun `settings of before say nothing of addresses`() {
    File(folder.root, "settings").writeBytes(cipher.seal("""{"lastServer":"https://x","logLevel":"Debug"}""".encodeToByteArray()))
    assertEquals(StoredAddresses(), settings.state.value.addresses)
    assertEquals("https://x", settings.state.value.lastServer)
  }

  @Test
  fun `a local address that had no answer is asked again once the user has let the app to the network`() {
    start()
    on()
    lan.answers["/.well-known/immich"] = { page(503) }
    lan.answers["/api/server/ping"] = { page(503) }
    val id = local("${lan.url}")
    assertEquals(AddressCheck.Unreachable, check(id))
    lan.answers.remove("/.well-known/immich")
    lan.answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
    runBlocking { switcher.lookAgain() }
    assertEquals(AddressCheck.Works, check(id))
    eventually("at home") { endpoint == lan.endpoint }
  }
}
