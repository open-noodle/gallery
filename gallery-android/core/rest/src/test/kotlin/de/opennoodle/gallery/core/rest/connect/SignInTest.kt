package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.api.TagsApi
import de.opennoodle.gallery.core.rest.api.UsersApi
import kotlinx.coroutines.flow.first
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** `auth.service_test.dart`, `auth_provider_test.dart`, `auth_api_repository_test.dart`, `oauth_service_test.dart`. */
class SignInTest {
  @get:Rule val folder = TemporaryFolder()

  private val alice = "0a000000-0000-4000-8000-000000000001"
  private val bob = "0a000000-0000-4000-8000-000000000002"
  private val requests = CopyOnWriteArrayList<RecordedRequest>()
  private val answers = mutableMapOf<String, (RecordedRequest) -> MockResponse>()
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

  private fun rig() = (rig ?: Rig(folder.root, "${web.url("/")}")).also { rig = it }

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

  private fun eventually(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + 5_000_000_000
    while (!condition()) {
      assertTrue(what, System.nanoTime() < deadline)
      Thread.sleep(10)
    }
  }

  // Finding a server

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
    rig.settings.update { it.copy(headers = listOf(CustomHeader("k", "v"))) }
    assertTrue(rig.signIn.exposesSecrets("http://nas"))
    assertFalse(rig.signIn.exposesSecrets("nas"))
  }

  // Password

  @Test
  fun `a password signs in, and the session is there after a restart`() {
    assertEquals(SignInResult.SignedIn, password())
    val state = rig().sessions.state.value as SessionState.Active
    assertEquals(RemoteId.parse(alice), state.session.account.userId)
    val secret = rig().sessions.secret!!
    assertEquals(listOf("${web.url("/api")}", "alice-token", SignedInUser("U", "u@test"), "home"), listOf(secret.endpoint, secret.token, secret.user, secret.verifiedOn))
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
    runBlocking { withTimeout(5_000) { rig.connection.link.first { it?.isAvailable == false } } }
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
    runBlocking { rig().connection.transport.execute(de.opennoodle.gallery.core.http.ApiRequest("GET", listOf("users", "me"))) }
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
  fun `calls made ready before sign-in go to the server of the moment`() = runBlocking {
    val users = UsersApi(ApiCaller(rig().connection.transport))
    val tags = TagsApi(ApiCaller(rig().connection.transport))
    try {
      tags.getAllTags()
      throw AssertionError("signed out")
    } catch (e: AppException) {
      assertEquals(AppError.Unauthorized, e.error)
    }
    answers["/api/tags"] = { json("[]") }
    password()
    assertEquals(0, tags.getAllTags().size)
    assertEquals(1, sent("/api/tags").size)
    val other = MockWebServer().apply {
      dispatcher = web.dispatcher
      start()
    }
    val server = (rig().signIn.find("${other.url("/")}") as FindResult.Found).server
    login(bob, "bob-token")
    password(server)
    requests.clear()
    tags.getAllTags()
    assertEquals(other.port, sent("/api/tags").single().url.port)
    assertTrue("bob-token" in sent("/api/tags").single().headers["Cookie"].orEmpty())
    assertEquals(other.port, runCatching { users.getMyUser() }.let { sent("/api/users/me").last().url.port })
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
    answers["/api/auth/logout"] = { MockResponse.Builder().headersDelay(60, TimeUnit.SECONDS).build() }
    val start = System.nanoTime()
    val job = Thread { runBlocking { rig().signIn.signOut() } }.apply { start() }
    eventually("at once here") { rig().sessions.state.value == SessionState.SignedOut }
    assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
    job.join(9_000)
    assertFalse("and done within seven seconds", job.isAlive)
    password()
    web.close()
    rig().signIn.signOut()
    assertEquals(SessionState.SignedOut, rig().sessions.state.value)
  }

  // OAuth

  private fun startOAuth(): OAuthRequest {
    answers["/api/oauth/authorize"] = { json("""{"url":"https://idp.test/authorize?x=1"}""", 201) }
    return (runBlocking { rig().signIn.startOAuth(found()) } as OAuthStart.Ready).request
  }

  private fun finish(request: OAuthRequest, callback: String) = runBlocking { rig().signIn.finishOAuth(found(), request, callback) }

  @Test
  fun `an OAuth request has a fresh state, an S256 challenge and the registered redirect`() {
    val first = startOAuth()
    val second = startOAuth()
    assertNotEquals(first.state, second.state)
    assertNotEquals(first.verifier, second.verifier)
    val body = body(sent("/api/oauth/authorize").first())
    val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(first.verifier.toByteArray()))
    assertEquals(
      mapOf("redirectUri" to "app.immich:///oauth-callback", "state" to first.state, "codeChallenge" to challenge),
      body.mapValues { it.value.jsonPrimitive.content },
    )
    assertTrue(first.verifier, Regex("[A-Za-z0-9_-]{43,128}").matches(first.verifier))
    assertTrue(first.state.length >= 32)
    assertEquals("https://idp.test/authorize?x=1", first.url)
  }

  @Test
  fun `the callback is exchanged with state and verifier, however many slashes it came with`() {
    for (slashes in listOf("/", "//", "///")) {
      val request = startOAuth()
      answers["/api/oauth/callback"] = { json(lastOf("""{"accessToken":"alice-token","userId":"$alice"}"""), 201) }
      assertEquals(SignInResult.SignedIn, finish(request, "app.immich:${slashes}oauth-callback?code=a%2Fb&state=${request.state}&iss=x"))
      val body = body(sent("/api/oauth/callback").last()).mapValues { it.value.jsonPrimitive.content }
      assertEquals("app.immich:///oauth-callback?code=a%2Fb&state=${request.state}&iss=x", body["url"])
      assertEquals(listOf(request.state, request.verifier), listOf(body["state"], body["codeVerifier"]))
    }
  }

  @Test
  fun `an answer that is not this request's is never sent on`() {
    val request = startOAuth()
    for (callback in listOf(
      "app.immich:///oauth-callback?code=c&state=other",
      "app.immich:///oauth-callback?code=c",
      "app.immich:///oauth-callback",
      "evil.app:///oauth-callback?code=c&state=${request.state}",
      "app.immich:///oauth-callback-not-really?code=c&state=${request.state}",
      "https://gallery.test/auth/login?code=c&state=${request.state}",
      "de.opennoodle.gallery:///oauth-callback?code=c&state=${request.state}",
    )) assertEquals(callback, SignInResult.Failed(AppError.Validation(null)), finish(request, callback))
    assertEquals(0, sent("/api/oauth/callback").size)
  }

  @Test
  fun `the user saying no is not an error, the provider saying no is`() {
    val request = startOAuth()
    assertEquals(SignInResult.Cancelled, finish(request, "app.immich:///oauth-callback?error=access_denied&state=${request.state}"))
    assertEquals(
      SignInResult.Failed(AppError.Validation("Not today")),
      finish(request, "app.immich:///oauth-callback?error=server_error&error_description=Not%20today&state=${request.state}"),
    )
  }

  @Test
  fun `a request survives the process`() {
    val request = startOAuth()
    val text = Json.encodeToString(OAuthRequest.serializer(), request)
    val server = Json.encodeToString(FoundServer.serializer(), found())
    restart()
    answers["/api/oauth/callback"] = { json(lastOf("""{"accessToken":"alice-token","userId":"$alice"}"""), 201) }
    val result = runBlocking {
      rig().signIn.finishOAuth(
        Json.decodeFromString(FoundServer.serializer(), server),
        Json.decodeFromString(OAuthRequest.serializer(), text),
        "app.immich:///oauth-callback?code=c&state=${request.state}",
      )
    }
    assertEquals(SignInResult.SignedIn, result)
  }

  @Test
  fun `OAuth does not force a password change`() {
    val request = startOAuth()
    answers["/api/oauth/callback"] = { json(lastOf("""{"accessToken":"alice-token","userId":"$alice","shouldChangePassword":true}"""), 201) }
    assertEquals(SignInResult.SignedIn, finish(request, "app.immich:///oauth-callback?code=c&state=${request.state}"))
  }

  @Test
  fun `a server without OAuth, and one that offers something other than a web page, are told`() = runBlocking {
    answers["/api/oauth/authorize"] = { json("""{"message":"OAuth is not enabled"}""", 400) }
    assertEquals(OAuthStart.Disabled, rig().signIn.startOAuth(found()))
    answers["/api/oauth/authorize"] = { json("""{"url":"intent://x#Intent;scheme=tel;end"}""", 201) }
    assertEquals(OAuthStart.Disabled, rig().signIn.startOAuth(found()))
    answers["/api/oauth/authorize"] = { json("{}", 502) }
    assertEquals(OAuthStart.Failed(AppError.Unreachable), rig().signIn.startOAuth(found()))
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
