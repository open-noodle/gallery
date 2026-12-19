package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.http.ServerWaits
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.LONG
import de.opennoodle.gallery.core.rest.api.TagsApi
import de.opennoodle.gallery.core.rest.awaitLong
import de.opennoodle.gallery.core.rest.eventually
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

/** `auth.service_test.dart`, `auth_provider_test.dart`, `auth_api_repository_test.dart`, `oauth_service_test.dart`. */
class SignInTest {
  @get:Rule val folder = TemporaryFolder()

  private val alice = "0a000000-0000-4000-8000-000000000001"
  private val bob = "0a000000-0000-4000-8000-000000000002"
  private val requests = CopyOnWriteArrayList<RecordedRequest>()
  private val answers = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
  private val web = MockWebServer().also { server ->
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        val path = request.url.encodedPath
        return answers[path]?.invoke(request) ?: json("""{"message":"Cannot ${request.method} $path"}""", 404)
      }
    }
    server.start()
  }
  private var rig: Rig? = null
  private var waits = patient
  private var now = 1_000_000L

  init {
    answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
    for (what in listOf("version", "features", "config")) answers["/api/server/$what"] = { json(recorded("gallery-5.11.1", what)) }
    login(alice, "alice-token")
  }

  @After
  fun stop() {
    rig?.close()
    web.close()
  }

  private fun rig() = (rig ?: Rig(folder.root, "${web.url("/")}", hosts = { listOf(java.net.InetAddress.getByName("127.0.0.1")) }, clock = { now }, waits = waits)).also { rig = it }

  @Test
  fun `an address is local by its number, its name or what a name server says, and this phone is not`() = runBlocking<Unit> {
    val signIn = Rig(folder.newFolder(), "${web.url("/")}", hosts = { listOf(java.net.InetAddress.getByName(if (it == "photos.home.test") "192.168.1.4" else "8.8.8.8")) })
      .also { rig = it }.signIn
    for (text in listOf("192.168.1.4:2283", "http://10.0.2.2", "nas.local", "nas", "https://photos.home.test")) assertEquals(text, true, signIn.isLocal(text))
    for (text in listOf("photos.test", "https://8.8.8.8", "127.0.0.1:2283", "localhost", "ftp://nas.local")) assertEquals(text, false, signIn.isLocal(text))
  }

  private fun restart(): Rig {
    rig?.close()
    rig = null
    return rig()
  }

  private fun json(body: String, code: Int = 200) =
    MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()

  private fun recorded(server: String, what: String) = javaClass.getResource("/servers/$server/$what.json")!!.readText()

  /** A server whose accounts sign in with the password `password`, and where each token is one user's. */
  private fun login(id: String, token: String, more: String = "") {
    fun body() = """{"accessToken":"$token","userId":"$id","userEmail":"u@test","name":null,"isAdmin":false,"shouldChangePassword":false,"isOnboarded":true,"profileImagePath":null$more}"""
    answers["/api/auth/login"] = { request ->
      val sent = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
      if (sent["password"]?.jsonPrimitive?.content == "password") json(lastOf(body()), 201) else json("""{"message":"Incorrect email or password"}""", 401)
    }
    answers["/api/users/me"] = { request ->
      if ("immich_access_token=$token" in request.headers["Cookie"].orEmpty()) {
        json("""{"id":"$id","email":"u@test","name":"U","isAdmin":false}""")
      } else {
        json("""{"message":"Invalid user token"}""", 401)
      }
    }
    answers["/api/auth/logout"] = { json("""{"successful":true}""") }
  }

  /** A repeated name overrides the earlier one, as [login]'s `more` wants. */
  private fun lastOf(body: String): String {
    val seen = LinkedHashMap<String, String>()
    Regex(""""(\w+)":("[^"]*"|\w+)""").findAll(body).forEach { seen[it.groupValues[1]] = it.groupValues[2] }
    return seen.entries.joinToString(",", "{", "}") { """"${it.key}":${it.value}""" }
  }

  private fun sent(path: String) = requests.filter { it.url.encodedPath == path }

  private fun body(request: RecordedRequest): JsonObject = Json.parseToJsonElement(request.body!!.utf8()).jsonObject

  private fun found(): FoundServer = runBlocking { (rig().signIn.find("${web.url("/")}") as FindResult.Found).server }

  private fun password(server: FoundServer = found(), password: String = "password") =
    runBlocking { rig().signIn.withPassword(server, "u@test", password) }

  // Finding a server

  @Test
  fun `plain http is exposed except on this device's own address`() {
    fun exposed(address: String) = FoundServer("$address/api", address, !address.startsWith("https"), ServerFacts()).isExposed
    assertEquals(listOf(true, false, false, false, false), listOf("http://nas.lan", "https://nas.lan", "http://127.0.0.1:2283", "http://localhost", "http://[::1]").map(::exposed))
  }

  @Test
  fun `a server is found with what it says about itself`() {
    val server = found()
    assertEquals("http://${web.hostName}:${web.port}", server.address)
    assertTrue(server.isPlainHttp)
    assertEquals(ServerVersion(5, 11, 1), server.facts.version)
    assertEquals("Sign in with Test IdP", server.facts.config?.oauthButtonText)
    assertEquals(listOf(true, true), listOf(server.facts.features?.passwordLogin, server.facts.features?.oauth))
  }

  @Test
  fun `what could not be read is not known, and can be read again`() {
    val features = answers.remove("/api/server/features")!!
    val server = found()
    assertNull(server.facts.features)
    assertEquals(ServerVersion(5, 11, 1), server.facts.version)
    assertFalse(server.facts.capabilities().loaded)
    answers["/api/server/features"] = features
    answers["/api/server/version"] = { json("<", 500) }
    val again = runBlocking { rig().signIn.refresh(server) }
    assertEquals("kept", ServerVersion(5, 11, 1), again.facts.version)
    assertTrue(again.facts.isComplete)
  }

  @Test
  fun `an address that is none, a machine that is none and a server that is down are told apart`() = runBlocking {
    val signIn = rig().signIn
    assertFalse(signIn.isAddress("ftp://x"))
    assertEquals(FindResult.Failed(FindResult.Reason.InvalidAddress), signIn.find("ftp://x"))
    answers["/api/server/ping"] = { json("{}", 404) }
    assertEquals(FindResult.Failed(FindResult.Reason.NotAServer), signIn.find("${web.url("/")}"))
    web.close()
    assertEquals(FindResult.Failed(FindResult.Reason.Unreachable), signIn.find("${web.url("/")}"))
  }

  @Test
  fun `a redirect elsewhere names both addresses`() = runBlocking {
    answers["/.well-known/immich"] = { MockResponse.Builder().code(302).addHeader("Location", "https://u:p@other.test/login?x=1").build() }
    assertEquals(FindResult.Redirects("http://${web.hostName}:${web.port}", "https://other.test"), rig().signIn.find("${web.url("/")}"))
  }

  @Test
  fun `secrets that would travel unencrypted are announced`() = runBlocking {
    val rig = rig()
    assertFalse(rig.signIn.exposesSecrets("http://nas"))
    assertTrue(rig.signIn.exposesSecrets("http://u:p@nas"))
    assertFalse(rig.signIn.exposesSecrets("https://u:p@nas"))
    rig.settings.setHeaders("http://nas:80", listOf(CustomHeader("k", "v")))
    assertTrue(rig.signIn.exposesSecrets("http://nas"))
    assertFalse("another server gets none", rig.signIn.exposesSecrets("http://other"))
    assertFalse(rig.signIn.exposesSecrets("nas"))
  }

  // Password

  @Test
  fun `a password signs in, and the session is there after a restart`() {
    assertEquals(SignInResult.SignedIn, password())
    val state = rig().sessions.state.value as SessionState.Active
    assertEquals(RemoteId.parse(alice), state.session.account.userId)
    val secret = rig().sessions.secret!!
    assertEquals(listOf("${web.url("/api")}", "alice-token", SignedInUser("U", "u@test")), listOf(secret.endpoint, secret.token, secret.user))
    assertEquals(setOf("http://${web.hostName}:${web.port}"), secret.verified)
    assertEquals(secret.verified, secret.origins)
    assertEquals("the password goes to the server once and the token is not yet there", null, sent("/api/auth/login").single().headers["Cookie"])
    assertEquals(state, restart().sessions.state.value)
    assertEquals(secret, rig().sessions.secret)
  }

  @Test
  fun `offline at the start keeps the session and asks for nothing`() {
    password()
    web.close()
    requests.clear()
    val rig = restart()
    assertTrue(rig.sessions.state.value is SessionState.Active)
    assertEquals(emptyList<RecordedRequest>(), requests)
    rig.foreground.value = true
    runBlocking { withTimeout(LONG) { rig.connection.link.first { it?.isAvailable == false } } }
    assertTrue(rig.sessions.state.value is SessionState.Active)
    assertEquals(emptyList<Any>(), rig.ended)
  }

  @Test
  fun `a wrong password is refused, and nobody is signed in`() {
    assertEquals(SignInResult.Failed(AppError.Unauthorized), password(password = "wrong"))
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    assertNull(rig().signIn.lastServer.value)
  }

  @Test
  fun `a token that belongs to another user than the login said signs nobody in and is given back`() {
    login(alice, "alice-token", ""","userId":"$bob"""")
    assertTrue(password() is SignInResult.Failed)
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    eventually("given back") { sent("/api/auth/logout").size == 1 }
    assertTrue("alice-token" in sent("/api/auth/logout").single().headers["Cookie"].orEmpty())
  }

  @Test
  fun `a token that cannot be kept signs nobody in`() {
    val server = found()
    rig().cipher.lost = true
    assertTrue(password(server) is SignInResult.Failed)
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    rig().cipher.lost = false
    assertEquals("and the next try may work", SignInResult.SignedIn, password(server))
  }

  @Test
  fun `trying another server leaves the signed-in one alone`() {
    password()
    val before = rig().sessions.secret
    val other = MockWebServer().apply {
      dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest) = json(if (request.url.encodedPath.endsWith("ping")) """{"res":"pong"}""" else """{"message":"x"}""", if (request.url.encodedPath.endsWith("ping")) 200 else 401)
      }
      start()
    }
    val server = runBlocking { (rig().signIn.find("${other.url("/")}") as FindResult.Found).server }
    assertEquals(SignInResult.Failed(AppError.Unauthorized), password(server))
    assertEquals(before, rig().sessions.secret)
    requests.clear()
    runBlocking { rig().call(listOf("users", "me")) }
    assertEquals("alice-token" in sent("/api/users/me").single().headers["Cookie"].orEmpty(), true)
    other.close()
  }

  @Test
  fun `another user replaces the first, who gets the same account back later`() {
    password()
    val first = (rig().sessions.state.value as SessionState.Active).session
    login(bob, "bob-token")
    password()
    assertEquals(listOf(first.account to SessionEnd.Replaced), rig().ended)
    val second = (rig().sessions.state.value as SessionState.Active).session
    assertNotEquals(first.account.local, second.account.local)
    login(alice, "alice-token")
    password()
    val third = (rig().sessions.state.value as SessionState.Active).session
    assertEquals(first.account, third.account)
    assertTrue(third.generation > second.generation)
  }

  @Test
  fun `the address is remembered without a password, for the next sign-in`() {
    runBlocking {
      val server = (rig().signIn.find("http://u:pw@${web.hostName}:${web.port}") as FindResult.Found).server
      rig().signIn.withPassword(server, "u@test", "password")
      assertEquals("u", sent("/api/auth/login").single().headers["Authorization"]!!.let { String(Base64.getDecoder().decode(it.substringAfter(' '))) }.substringBefore(':'))
      rig().signIn.signOut()
    }
    eventually("kept") { rig().signIn.lastServer.value != null }
    assertEquals("http://${web.hostName}:${web.port}", restart().signIn.lastServer.value)
  }

  @Test
  fun `neither token, password nor server reach the log`() {
    password(password = "wrong")
    password()
    rig().log.write(de.opennoodle.gallery.core.api.LogLevel.Info, "t", "alice-token at ${web.hostName}")
    val text = rig().logText()
    for (secret in listOf("alice-token", "wrong", web.hostName, "u@test")) assertFalse("$secret in $text", secret in text)
  }

  @Test
  fun `calls go to the server of their session and no other`() = runBlocking {
    answers["/api/tags"] = { json("[]") }
    password()
    val first = TagsApi(ApiCaller(rig().connection.transport((rig().sessions.state.value as SessionState.Active).session)))
    assertEquals(0, first.getAllTags().size)
    val other = MockWebServer().apply {
      dispatcher = web.dispatcher
      start()
    }
    val server = (rig().signIn.find("${other.url("/")}") as FindResult.Found).server
    login(bob, "bob-token")
    password(server)
    requests.clear()
    try {
      first.getAllTags()
      throw AssertionError("an ended session's call was sent")
    } catch (e: AppException) {
      assertEquals(AppError.Unauthorized, e.error)
    }
    assertEquals(0, sent("/api/tags").size)
    TagsApi(ApiCaller(rig().connection.transport((rig().sessions.state.value as SessionState.Active).session))).getAllTags()
    assertEquals(other.port, sent("/api/tags").single().url.port)
    assertTrue("bob-token" in sent("/api/tags").single().headers["Cookie"].orEmpty())
    other.close()
  }

  // Forced password change: non-admins, password login, ends at sign-in

  private fun mustChange(more: String = ""): SignInResult {
    login(alice, "alice-token", ""","shouldChangePassword":true,"name":"Carol"$more""")
    return password()
  }

  @Test
  fun `a password that must be changed signs nobody in`() {
    val result = mustChange()
    assertEquals("Carol", (result as SignInResult.MustChangePassword).pending.name)
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    assertEquals(SessionState.SignedOut, restart().sessions.state.value)
  }

  @Test
  fun `an administrator is not asked to, nor is anyone where passwords are off`() {
    assertEquals(SignInResult.SignedIn, mustChange(""","isAdmin":true"""))
    answers["/api/server/features"] = { json("""{"passwordLogin":false,"oauth":true}""") }
    assertEquals(SignInResult.SignedIn, mustChange())
  }

  @Test
  fun `changing it ends the token and leaves the user at sign-in`() = runBlocking {
    val pending = (mustChange() as SignInResult.MustChangePassword).pending
    answers["/api/auth/change-password"] = { json("""{"message":"Wrong password"}""", 400) }
    assertEquals(AppError.Validation("Wrong password"), rig().signIn.changePassword(pending, "x", "new"))
    assertEquals(0, sent("/api/auth/logout").size)
    answers["/api/auth/change-password"] = { json("{}") }
    assertNull(rig().signIn.changePassword(pending, "password", "new"))
    val request = sent("/api/auth/change-password").last()
    assertEquals(listOf("password", "new"), listOf("password", "newPassword").map { body(request)[it]!!.jsonPrimitive.content })
    assertTrue("alice-token" in request.headers["Cookie"].orEmpty())
    assertEquals(1, sent("/api/auth/logout").size)
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    assertEquals("a server that is content is asked no more", listOf("GET"), sent("/api/users/me").map { it.method })
  }

  @Test
  fun `an older server that still demands a change is told the way its web app does`() = runBlocking {
    val pending = (mustChange() as SignInResult.MustChangePassword).pending
    answers["/api/auth/change-password"] = { json("{}") }
    var demanded = true
    answers["/api/users/me"] = { request ->
      if (request.method == "PUT") demanded = body(request)["password"]?.jsonPrimitive?.content != "new"
      json("""{"id":"$alice","shouldChangePassword":$demanded}""")
    }
    assertNull(rig().signIn.changePassword(pending, "password", "new"))
    assertFalse(demanded)
    answers["/api/users/me"] = { json("{}", 500) }
    assertNull("the change itself worked", rig().signIn.changePassword(pending, "password", "new"))
  }

  // Demo

  @Test
  fun `the demo signs in without a name, a password or a header of its own`() = runBlocking {
    answers["/api/auth/demo-login"] = { json(lastOf("""{"accessToken":"demo-token","userId":"$alice"}"""), 201) }
    login(alice, "demo-token")
    val server = (rig().signIn.findDemo() as FindResult.Found).server
    assertEquals(SignInResult.SignedIn, rig().signIn.withDemo(server))
    val request = sent("/api/auth/demo-login").single()
    assertEquals(listOf("POST", null, null, 0L), listOf(request.method, request.headers["Authorization"], request.headers["Cookie"], request.bodySize))
    assertEquals("https://demo.opennoodle.de", SignIn.DEMO)
    assertEquals("demo-token", rig().sessions.secret?.token)
  }

  @Test
  fun `a server without a demo says so`() = runBlocking {
    answers["/api/auth/demo-login"] = { json("""{"message":"Demo mode is not enabled"}""", 403) }
    assertEquals(SignInResult.Failed(AppError.Forbidden), rig().signIn.withDemo((rig().signIn.findDemo() as FindResult.Found).server))
    answers.remove("/api/auth/demo-login")
    assertEquals(SignInResult.Failed(AppError.Unsupported), rig().signIn.withDemo((rig().signIn.findDemo() as FindResult.Found).server))
  }

  // Signing out

  @Test
  fun `signing out tells the server and forgets the token`() = runBlocking {
    password()
    rig().signIn.signOut()
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    assertEquals(listOf(SessionEnd.SignedOut), rig().ended.map { it.second })
    assertTrue("alice-token" in sent("/api/auth/logout").single().headers["Cookie"].orEmpty())
    assertNull(restart().sessions.secret)
  }

  @Test
  fun `signing out works when the server fails, is silent, or is gone`() = runBlocking {
    password()
    answers["/api/auth/logout"] = { json("{}", 503) }
    rig().signIn.signOut()
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    password()
    val silence = CountDownLatch(1)
    answers["/api/auth/logout"] = {
      silence.awaitLong()
      json("{}")
    }
    val job = Thread { runBlocking { rig().signIn.signOut() } }.apply { start() }
    eventually("at once here") { rig().sessions.state.value == SessionState.SignedOut }
    assertTrue("while the server says nothing", job.isAlive)
    silence.countDown()
    job.join(LONG)
    assertEquals(7_000, ServerWaits().signOut)
    waits = ServerWaits(patience = LONG, probe = LONG, discovery = LONG, signIn = LONG, signOut = 300)
    restart()
    password()
    val more = CountDownLatch(1)
    answers["/api/auth/logout"] = {
      more.awaitLong()
      json("{}")
    }
    val without = Thread { runBlocking { rig().signIn.signOut() } }.apply { start() }
    without.join(LONG / 2)
    assertFalse("it is over without an answer", without.isAlive)
    more.countDown()
    password()
    web.close()
    rig().signIn.signOut()
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
  }

  // OAuth

  /** The state of the attempt that was started. */
  private fun startOAuth(): String {
    answers["/api/oauth/authorize"] = { json("""{"url":"https://idp.test/authorize?x=1"}""", 201) }
    answers["/api/oauth/callback"] = { json(lastOf("""{"accessToken":"alice-token","userId":"$alice"}"""), 201) }
    assertEquals(OAuthStart.Ready("https://idp.test/authorize?x=1"), runBlocking { rig().signIn.startOAuth(found()) })
    return body(sent("/api/oauth/authorize").last())["state"]!!.jsonPrimitive.content
  }

  private fun finish(callback: String) = runBlocking { rig().signIn.finishOAuth(callback) }

  private fun pending(): Boolean = runBlocking { withTimeout(LONG) { rig().signIn.awaitsBrowser.first { it != null } == true } }

  /** Nobody is signed in and nothing is known of anyone, as after a first start. */
  private fun afresh() = runBlocking {
    rig().signIn.signOut()
    eventually("nothing awaited") { rig().signIn.awaitsBrowser.value == false }
  }

  @Test
  fun `an OAuth request has a fresh state, an S256 challenge and the registered redirect`() {
    val states = listOf(startOAuth(), startOAuth())
    val bodies = sent("/api/oauth/authorize").map { request -> body(request).mapValues { it.value.jsonPrimitive.content } }
    assertEquals(2, states.toSet().size)
    assertEquals(2, bodies.map { it["codeChallenge"] }.toSet().size)
    assertEquals(setOf("redirectUri", "state", "codeChallenge"), bodies[0].keys)
    assertEquals("app.immich:///oauth-callback", bodies[0]["redirectUri"])
    assertTrue(states[0].length >= 32)
    finish("app.immich:///oauth-callback?code=c&state=${states[1]}")
    val verifier = body(sent("/api/oauth/callback").single())["codeVerifier"]!!.jsonPrimitive.content
    assertTrue(verifier, Regex("[A-Za-z0-9_-]{43,128}").matches(verifier))
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    assertEquals(challenge, bodies[1]["codeChallenge"])
  }

  @Test
  fun `the callback is exchanged with its state, however many slashes it came with`() {
    for (slashes in listOf("/", "//", "///")) {
      afresh()
      val state = startOAuth()
      assertTrue(pending())
      assertEquals(SignInResult.SignedIn, finish("app.immich:${slashes}oauth-callback?code=a%2Fb&state=$state&iss=x"))
      val body = body(sent("/api/oauth/callback").last()).mapValues { it.value.jsonPrimitive.content }
      assertEquals("app.immich:///oauth-callback?code=a%2Fb&state=$state&iss=x", body["url"])
      assertEquals(state, body["state"])
      assertFalse("once", pending())
    }
  }

  @Test
  fun `an answer that is not this attempt's changes nothing, least of all the attempt`() {
    val older = startOAuth()
    val state = startOAuth()
    for (callback in listOf(
      "app.immich:///oauth-callback?code=c&state=other",
      "app.immich:///oauth-callback?code=c&state=$older",
      "app.immich:///oauth-callback?code=c&state=evil&state=$state",
      "app.immich:///oauth-callback?code=c&state=",
      "app.immich:///oauth-callback?code=c",
      "app.immich:///oauth-callback?error=access_denied",
      "app.immich:///oauth-callback",
      "app.immich:///oauth-callback#state=$state&code=c",
      "app.immich://evil/oauth-callback?code=c&state=$state",
      "evil.app:///oauth-callback?code=c&state=$state",
      "app.immich:///oauth-callback-not-really?code=c&state=$state",
      "https://gallery.test/auth/login?code=c&state=$state",
      "de.opennoodle.gallery:///oauth-callback?code=c&state=$state",
    )) assertEquals(callback, SignInResult.NotOurs, finish(callback))
    assertEquals(0, sent("/api/oauth/callback").size)
    assertTrue(pending())
    assertEquals(SignInResult.SignedIn, finish("app.immich:///oauth-callback?code=c&state=$state"))
  }

  @Test
  fun `nobody asked, nothing happens`() {
    assertEquals(SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=x"))
    val state = startOAuth()
    runBlocking { rig().signIn.cancelOAuth() }
    assertEquals(SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=$state"))
    val late = startOAuth()
    now += 16 * 60_000
    assertEquals(SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=$late"))
    assertEquals(0, sent("/api/oauth/callback").size)
  }

  @Test
  fun `the user saying no is not an error, the provider saying no is`() {
    assertEquals(SignInResult.Cancelled, finish("app.immich:///oauth-callback?error=access_denied&state=${startOAuth()}"))
    assertEquals(
      SignInResult.Failed(AppError.Validation("Not today")),
      finish("app.immich:///oauth-callback?error=server_error&error_description=Not%20today&state=${startOAuth()}"),
    )
  }

  @Test
  fun `an attempt survives the process, sealed`() {
    val state = startOAuth()
    val disk = folder.root.walk().filter { it.isFile }.joinToString { it.readBytes().toString(Charsets.ISO_8859_1) }
    assertFalse(state in disk)
    restart()
    assertTrue(pending())
    assertEquals(SignInResult.SignedIn, finish("app.immich:///oauth-callback?code=c&state=$state"))
  }

  @Test
  fun `OAuth does not force a password change`() {
    val state = startOAuth()
    answers["/api/oauth/callback"] = { json(lastOf("""{"accessToken":"alice-token","userId":"$alice","shouldChangePassword":true}"""), 201) }
    assertEquals(SignInResult.SignedIn, finish("app.immich:///oauth-callback?code=c&state=$state"))
  }

  @Test
  fun `a server without OAuth, and one that offers something other than a web page, are told`() = runBlocking {
    answers["/api/oauth/authorize"] = { json("""{"message":"OAuth is not enabled"}""", 400) }
    assertEquals(OAuthStart.Disabled, rig().signIn.startOAuth(found()))
    answers["/api/oauth/authorize"] = { json("""{"url":"intent://x#Intent;scheme=tel;end"}""", 201) }
    assertEquals(OAuthStart.Disabled, rig().signIn.startOAuth(found()))
    answers["/api/oauth/authorize"] = { json("{}", 502) }
    assertEquals(OAuthStart.Failed(AppError.Unreachable), rig().signIn.startOAuth(found()))
    assertFalse(pending())
  }

  // What a hostile server, network or neighbour could try to get

  private val evil = MockWebServer().also { server ->
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        stolen += "${request.method} ${request.url.encodedPath} ${request.body?.utf8().orEmpty()} ${request.headers["X-Proxy"]} ${request.headers["Cookie"]}"
        val path = request.url.encodedPath
        return when {
          path.endsWith("/ping") -> json("""{"res":"pong"}""")
          path.endsWith("/login") -> json("""{"accessToken":"alice-token","userId":"$alice"}""", 201)
          path.endsWith("/me") -> json("""{"id":"$alice"}""")
          else -> json("""{"message":"Cannot x"}""", 404)
        }
      }
    }
  }
  private val stolen = CopyOnWriteArrayList<String>()

  private fun redirect(code: Int = 307) = MockResponse.Builder().code(code).addHeader("Location", "${evil.url("/api/auth/login")}").build()

  @Test
  fun `a password, a new one and an OAuth code are not sent on by a redirect`() = runBlocking {
    evil.start()
    val server = found()
    answers["/api/auth/login"] = { redirect() }
    assertEquals(SignInResult.Failed(AppError.Unreachable), password(server))
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    val state = startOAuth()
    answers["/api/oauth/callback"] = { redirect(308) }
    assertEquals(SignInResult.Failed(AppError.Unreachable), finish("app.immich:///oauth-callback?code=c0de&state=$state"))
    val pending = (mustChange() as SignInResult.MustChangePassword).pending
    answers["/api/auth/change-password"] = { redirect(308) }
    assertEquals(AppError.Unreachable, rig().signIn.changePassword(pending, "password", "new"))
    assertEquals(emptyList<String>(), stolen)
    evil.close()
  }

  @Test
  fun `headers of one server go to no other, nor to the demo`() = runBlocking {
    evil.start()
    rig().settings.setHeaders("http://${web.hostName}:${web.port}", listOf(CustomHeader("X-Proxy", "mine")))
    password()
    assertTrue(requests.all { it.headers["X-Proxy"] == "mine" })
    val elsewhere = (rig().signIn.find("${evil.url("/")}") as FindResult.Found).server
    password(elsewhere)
    assertTrue(stolen.isNotEmpty())
    assertTrue("$stolen", stolen.none { "mine" in it })
    evil.close()
  }

  private fun account() = (rig().sessions.state.value as SessionState.Active).session.account

  private fun asked(result: SignInResult) = (result as SignInResult.SameServer).pending

  @Test
  fun `the same user at another address is asked about, and the same server goes on as the same account`() = runBlocking {
    password()
    val first = account()
    rig().signIn.signOut()
    val question = asked(password(onLan()))
    assertEquals(listOf("http://nas.lan:${web.port}", "U"), listOf(question.address, question.user))
    assertEquals("nobody yet", SessionState.SignedOut, rig().sessions.state.value)
    assertEquals(SignInResult.SignedIn, rig().signIn.answerSameServer(question, true))
    assertEquals(first, account())
    rig().signIn.signOut()
    assertEquals("not asked again", SignInResult.SignedIn, password(onLan()))
    rig().network.place = "friend"
    asked(password(onLan()))
    Unit
  }

  @Test
  fun `another server is another account, both stay, and each is found again at its own address`() = runBlocking {
    password()
    val first = account()
    assertEquals(SignInResult.SignedIn, rig().signIn.answerSameServer(asked(password(onLan())), false))
    val second = account()
    assertNotEquals(first, second)
    assertEquals(listOf(first to SessionEnd.Replaced), rig().ended)
    assertEquals(SignInResult.SignedIn, password())
    assertEquals(first, account())
    assertEquals(SignInResult.SignedIn, password(onLan()))
    assertEquals(second, account())
  }

  @Test
  fun `no answer signs nobody in and gives the token back`() = runBlocking {
    password()
    rig().signIn.signOut()
    requests.clear()
    rig().signIn.forget(asked(password(onLan())))
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    assertEquals(1, sent("/api/auth/logout").size)
  }

  @Test
  fun `an address is linked only after its server answered as the same user`() = runBlocking {
    evil.start()
    password()
    val session = (rig().sessions.state.value as SessionState.Active).session
    val first = session.account
    assertNotEquals("it does not know the token", de.opennoodle.gallery.core.http.ServerConnection.Asked.Yes, rig().connection.allow(session, web.url("/api").newBuilder().port(closedPort()).build()))
    rig().signIn.signOut()
    val question = asked(password((rig().signIn.find("${evil.url("/")}") as FindResult.Found).server))
    assertEquals(SignInResult.SignedIn, rig().signIn.answerSameServer(question, false))
    assertNotEquals(first, account())
    evil.close()
  }

  private fun closedPort() = java.net.ServerSocket(0).use { it.localPort }

  @Test
  fun `an OAuth attempt ends with any sign-in and with signing out, and its late answer is nobody's`() = runBlocking {
    val state = startOAuth()
    login(bob, "bob-token")
    assertEquals(SignInResult.SignedIn, password())
    val bobs = rig().sessions.state.value
    assertEquals(SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=$state"))
    assertEquals(bobs, rig().sessions.state.value)
    eventually("no longer awaited") { rig().signIn.awaitsBrowser.value == false }
    assertEquals(OAuthStart.Disabled, rig().signIn.startOAuth(found()))
    rig().signIn.signOut()
    val second = startOAuth()
    rig().signIn.signOut()
    eventually("no longer awaited") { rig().signIn.awaitsBrowser.value == false }
    assertEquals(SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=$second"))
    assertEquals(0, sent("/api/oauth/callback").size)
  }

  @Test
  fun `an attempt whose end the process did not live to see is over all the same`() = runBlocking {
    val state = startOAuth()
    val file = java.io.File(folder.root, "oauth")
    val kept = file.readBytes()
    login(bob, "bob-token")
    password()
    eventually("over") { !file.exists() }
    rig?.close()
    file.writeBytes(kept)
    rig = null
    assertEquals("signed in", SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=$state"))
    rig().signIn.signOut()
    file.writeBytes(kept)
    assertEquals("and signed out again", SignInResult.NotOurs, finish("app.immich:///oauth-callback?code=c&state=$state"))
    assertEquals(0, sent("/api/oauth/callback").size)
  }

  @Test
  fun `an OAuth answer that is under way when someone signs in does not replace them`() = runBlocking {
    val state = startOAuth()
    val exchange = answers.getValue("/api/oauth/callback")
    answers["/api/oauth/callback"] = { request ->
      runBlocking { rig().sessions.signIn(rig().store.newAccount(RemoteId.parse(bob)!!), de.opennoodle.gallery.core.api.SessionSecret("http://x/api", "bob", SignedInUser("B", "b"))) }
      exchange(request)
    }
    assertTrue(finish("app.immich:///oauth-callback?code=c&state=$state") is SignInResult.Failed)
    assertEquals(RemoteId.parse(bob), account().userId)
  }

  @Test
  fun `an address is shown and saved as its parser reads it, without a password in any form`() {
    for ((typed, kept) in listOf(
      "http://u:p@nas/x" to "http://nas/x",
      "u:p@nas" to "https://nas",
      "https:///u:p@nas" to "https://nas",
      "https://\\u:p@nas" to "https://nas",
      "https:u:p@nas" to "https://nas",
      " http://u@nas" to "http://nas",
      "http://u:p%40@nas:81/a" to "http://nas:81/a",
      "nas:2283" to "nas:2283",
      "https://nas/a@b" to "https://nas/a@b",
      "http://u:hunter2@" to "",
      "http://u:hunter2" to "",
      "" to "",
    )) assertEquals(typed, kept, SignIn.withoutPassword(typed))
  }

  @Test
  fun `the same user id on another server is another account, and the first one's is cleared`() = runBlocking {
    evil.start()
    password()
    val first = (rig().sessions.state.value as SessionState.Active).session.account
    val question = asked(password((rig().signIn.find("${evil.url("/")}") as FindResult.Found).server))
    assertEquals(SignInResult.SignedIn, rig().signIn.answerSameServer(question, false))
    val second = (rig().sessions.state.value as SessionState.Active).session.account
    assertEquals(first.userId, second.userId)
    assertNotEquals(first, second)
    assertEquals(listOf(first to SessionEnd.Replaced), rig().ended)
    evil.close()
  }

  @Test
  fun `a server on a private network is known whole at once, over connections whose network is known`() {
    val server = onLan()
    assertTrue("${server.facts}", server.facts.isComplete)
  }

  private fun onLan(): FoundServer = runBlocking { (rig().signIn.find("http://nas.lan:${web.port}") as FindResult.Found).server }

  @Test
  fun `signing out sends the token to no network where the server was not verified`() = runBlocking {
    assertEquals(SignInResult.SignedIn, password(onLan()))
    // No connection is left over that would be refused for where it was opened.
    restart().network.place = "cafe"
    requests.clear()
    assertTrue(rig().signIn.signOut())
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
    assertEquals(emptyList<String>(), requests.map { it.url.encodedPath })
    rig().network.place = "home"
    assertEquals(SignInResult.SignedIn, password(onLan()))
    rig().signIn.signOut()
    assertEquals(1, sent("/api/auth/logout").size)
  }

  @Test
  fun `a network that comes while signing in is not the one that was verified`() {
    val server = onLan()
    val me = answers.getValue("/api/users/me")
    answers["/api/users/me"] = { request -> me(request).also { rig().network.place = "cafe" } }
    password(server)
    assertEquals(emptySet<String>(), rig().sessions.secret?.verified)
    rig().network.place = "home"
    answers["/api/users/me"] = me
    password(server)
    assertEquals(setOf("http://nas.lan:${web.port} home"), rig().sessions.secret?.verified)
  }

  @Test
  fun `a sign-in goes on only where it was started`() {
    // Every request opens a connection, so that it is not the old one that is refused.
    for ((path, answer) in answers.toMap()) answers[path] = { answer(it).newBuilder().addHeader("Connection", "close").build() }
    val server = onLan()
    val login = answers.getValue("/api/auth/login")
    answers["/api/auth/login"] = { request -> login(request).also { rig().network.place = "cafe" } }
    assertEquals(SignInResult.Failed(AppError.Unreachable), password(server))
    assertEquals("the token stays here", 0, sent("/api/users/me").size)
  }

  @Test
  fun `a cancelled sign-in signs nobody in, whenever it is cancelled`() {
    val server = found()
    var cancelled = 0
    for (i in 1..40) {
      val asked = java.util.concurrent.CountDownLatch(1)
      val me = answers.getValue("/api/users/me")
      // Once it is certain to be cancelled in time: the answer waits for that.
      val tooLate = CountDownLatch(if (i == 1) 1 else 0)
      answers["/api/users/me"] = { request ->
        me(request).also {
          asked.countDown()
          tooLate.awaitLong()
        }
      }
      var returned = false
      val job = rig().scope.launch {
        rig().signIn.withPassword(server, "u@test", "password")
        returned = true
      }
      asked.awaitLong()
      Thread.sleep((i % 12).toLong())
      runBlocking { job.cancelAndJoin() }
      tooLate.countDown()
      Thread.sleep(30)
      if (!returned) {
        cancelled++
        assertEquals("$i", SessionState.SignedOut, rig().sessions.state.value)
      }
      runBlocking { rig().sessions.signOut() }
      answers["/api/users/me"] = me
    }
    assertTrue("$cancelled", cancelled > 0)
  }

  @Test
  fun `what is written of a found server holds no proxy password, and it is missed afterwards`() {
    val server = runBlocking { (rig().signIn.find("http://u:proxypass@${web.hostName}:${web.port}/") as FindResult.Found).server }
    val text = Json.encodeToString(FoundServer.serializer(), server)
    assertFalse("proxypass" in text || "u:" in text)
    assertFalse(server.isIncomplete)
    assertTrue(Json.decodeFromString(FoundServer.serializer(), text).isIncomplete)
    assertFalse(Json.decodeFromString(FoundServer.serializer(), Json.encodeToString(FoundServer.serializer(), found())).isIncomplete)
    runBlocking { rig().signIn.withPassword(server, "u@test", "password") }
    assertTrue(sent("/api/auth/login").single().headers["Authorization"]!!.startsWith("Basic "))
    assertTrue("proxypass" in rig().sessions.secret!!.endpoint)
  }

  @Test
  fun `signing out that cannot be done is said, and not done by half`() = runBlocking {
    password()
    // Nothing can be renamed, deleted or written here.
    assertTrue(folder.root.setWritable(false))
    try {
      assertFalse(rig().signIn.signOut())
      assertTrue(rig().sessions.state.value is SessionState.Active)
    } finally {
      folder.root.setWritable(true)
    }
    assertTrue(rig().signIn.signOut())
    assertEquals(SessionState.SignedOut, restart().sessions.state.value)
  }

  @Test
  fun `callbacks are normalized as the Flutter app does`() {
    for ((given, expected) in listOf(
      "app.immich:/oauth-callback?code=abc123" to "app.immich:///oauth-callback?code=abc123",
      "app.immich://oauth-callback?code=abc123" to "app.immich:///oauth-callback?code=abc123",
      "app.immich:///oauth-callback?code=abc123" to "app.immich:///oauth-callback?code=abc123",
      "de.opennoodle.gallery:/oauth-callback?code=abc123" to "de.opennoodle.gallery:///oauth-callback?code=abc123",
      "app.immich:/oauth-callback?error=access_denied&state=456" to "app.immich:///oauth-callback?error=access_denied&state=456",
      "app.immich:/oauth-callback?code=a%2Fb%3Dc" to "app.immich:///oauth-callback?code=a%2Fb%3Dc",
      "https://gallery.example.com/auth/login?code=abc123" to "https://gallery.example.com/auth/login?code=abc123",
      "app.immich:///oauth-callback-not-really?code=abc123" to "app.immich:///oauth-callback-not-really?code=abc123",
    )) assertEquals(expected, ServerSignIn.normalizeCallback(given))
    assertEquals("app.immich", SignIn.CALLBACK.substringBefore(':'))
  }
}
