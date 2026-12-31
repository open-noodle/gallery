package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** Finding a server and signing in, answered by somebody who means harm. */
class HostileSignInTest {
  @get:Rule val folder = TemporaryFolder()

  private val alice = "0a000000-0000-4000-8000-000000000001"
  private val bob = "0a000000-0000-4000-8000-000000000002"
  private val requests = CopyOnWriteArrayList<RecordedRequest>()
  private val answers = java.util.concurrent.ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
  private val web = MockWebServer().also { server ->
    server.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        requests += request
        return answers[request.url.encodedPath]?.invoke(request) ?: json("""{"message":"Cannot GET"}""", 404)
      }
    }
    server.start()
  }
  private val rigs = mutableListOf<Rig>()
  private val rig by lazy { newRig() }

  private fun newRig() = Rig(folder.newFolder(), hosts = { listOf(InetAddress.getByName("127.0.0.1")) }).also { rigs += it }

  init {
    answers["/api/server/ping"] = { json("""{"res":"pong"}""") }
    for (what in listOf("version", "features", "config")) answers["/api/server/$what"] = { json(javaClass.getResource("/servers/gallery-5.11.1/$what.json")!!.readText()) }
    answers["/api/auth/login"] = { json("""{"accessToken":"alice-token","userId":"$alice"}""", 201) }
    answers["/api/users/me"] = { me() }
    answers["/api/auth/logout"] = { json("{}") }
    answers["/api/oauth/authorize"] = { json("""{"url":"https://idp.test/authorize?x=1"}""", 201) }
    answers["/api/oauth/callback"] = { json("""{"accessToken":"alice-token","userId":"$alice"}""", 201) }
  }

  @After
  fun stop() {
    rigs.forEach { it.close() }
    web.close()
  }

  private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

  private fun me(name: String = "U", email: String = "u@test") = json("""{"id":"$alice","email":"$email","name":"$name"}""")

  private fun sent(path: String) = requests.filter { it.url.encodedPath == path }

  private fun found(rig: Rig = this.rig): FoundServer = runBlocking { (rig.signIn.find("${web.url("/")}") as FindResult.Found).server }

  private fun password(rig: Rig = this.rig): SignInResult = runBlocking { rig.signIn.withPassword(found(rig), "u@test", "password") }

  private fun startOAuth(rig: Rig = this.rig): String {
    runBlocking { rig.signIn.startOAuth(found(rig)) as OAuthStart.Ready }
    return Json.parseToJsonElement(sent("/api/oauth/authorize").last().body!!.utf8()).jsonObject.getValue("state").jsonPrimitive.content
  }

  // Depth and size

  private val shapes = listOf("""{"a":""" to "}", "[" to "]", """{"syncRequestTypes":[""" to "]}", """{"major":[""" to "]}", """{"url":[""" to "]}", """{"message":[""" to "]}")

  @Test
  fun `JSON without a bottom is no answer, at every call of a search and a sign-in`() {
    for ((open, close) in shapes) for (depth in listOf(400, 5_000)) {
      val body = open.repeat(depth) + "1" + close.repeat(depth)
      val before = answers.toMap()
      for (what in listOf("version", "features", "config")) answers["/api/server/$what"] = { json(body) }
      found()
      answers += before
      for ((path, code) in listOf("auth/login" to 201, "auth/login" to 400, "users/me" to 200, "oauth/authorize" to 201, "oauth/callback" to 201)) {
        val rig = newRig()
        val server = found(rig)
        val state = if (path == "oauth/callback") startOAuth(rig) else ""
        answers["/api/$path"] = { json(body, code) }
        runBlocking {
          if (path == "oauth/callback") assertTrue(rig.signIn.finishOAuth("app.immich:///oauth-callback?code=c&state=$state") is SignInResult.Failed)
          rig.signIn.startOAuth(server)
          val result = rig.signIn.withPassword(server, "u@test", "password")
          assertEquals("$path $result", path.startsWith("oauth"), result == SignInResult.SignedIn)
        }
        rig.close()
        answers += before
      }
    }
  }

  @Test
  fun `a call reads no JSON without a bottom`() {
    assertEquals(SignInResult.SignedIn, password())
    val api = ApiCaller(rig.connection.transport((rig.sessions.state.value as SessionState.Active).session))
    for ((open, close) in shapes + ("""{"preferences":[""" to "]}")) {
      answers["/api/users/me"] = { json("""{"x":${open.repeat(70)}1${close.repeat(70)}}""") }
      val error = runCatching { runBlocking { api.fetch<JsonObject>("GET", listOf("users", "me")) } }.exceptionOrNull()
      val said = (error as? AppException)?.error
      assertEquals("undecodable answer: too deep", (said as? AppError.Bug)?.cause?.message)
    }
  }

  @Test
  fun `sign-in takes no large answer`() {
    val sent = AtomicLong()
    fun endless(code: Int): MockResponse = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(object : MockResponseBody {
      override val contentLength = -1L
      override fun writeTo(sink: BufferedSink) {
        sent.set(0)
        while (sent.get() < 60_000_000) {
          sink.write(ByteArray(64 * 1024) { 32 })
          // No faster, from there on, than a client that has decided not to read on can close the connection.
          if (sent.addAndGet(64 * 1024) > 10_000_000) Thread.sleep(50)
        }
      }
    }).build()
    val before = answers.toMap()
    for (path in listOf("server/version", "server/features", "server/config")) {
      answers["/api/$path"] = { endless(200) }
      found()
      assertTrue("$path took ${sent.get()}", sent.get() < 20_000_000)
      answers += before
    }
    val server = found()
    for ((path, code) in listOf("auth/login" to 201, "auth/login" to 400, "users/me" to 200, "oauth/authorize" to 201)) {
      answers["/api/$path"] = { endless(code) }
      runBlocking {
        rig.signIn.startOAuth(server)
        rig.signIn.withPassword(server, "u@test", "password")
      }
      assertTrue("$path took ${sent.get()}", sent.get() < 20_000_000)
      answers += before
      answers["/api/users/me"] = { me() }
    }
  }

  /** The system ends the app when what is saved of a screen is too large. */
  @Test
  fun `what a server says about itself fits into what is saved of the form`() {
    answers["/api/server/config"] = { json("""{"loginPageMessage":"${"x".repeat(300_000)}","oauthButtonText":"${"y".repeat(300_000)}","externalDomain":"${"z".repeat(300_000)}"}""") }
    answers["/api/server/features"] = { json("""{"passwordLogin":true,"syncRequestTypes":[${(1..50_000).joinToString { "\"Type$it\"" }}]}""") }
    val saved = Json.encodeToString(FoundServer.serializer(), found())
    assertTrue("${saved.length}", saved.length < 60_000)
    answers["/.well-known/immich"] = { json("""{"api":{"endpoint":"/${"a".repeat(200_000)}"}}""") }
    answers["/${"a".repeat(200_000)}/api/server/ping"] = { json("""{"res":"pong"}""") }
    assertEquals(FindResult.Failed(FindResult.Reason.NotAServer), runBlocking { rig.signIn.find("${web.url("/")}") })
  }

  // What a login says

  @Test
  fun `a login that is none signs nobody in`() {
    for (login in listOf(
      """{"accessToken":"","userId":"ME"}""", """{"accessToken":"t\r\nX-Injected: 1","userId":"ME"}""", """{"accessToken":"t; immich_access_token=u","userId":"ME"}""",
      """{"accessToken":"t","userId":"OTHER"}""", """{"accessToken":"t","userId":""}""", """{"accessToken":["t"],"userId":"ME"}""", """{"accessToken":"t"}""",
      """{"accessToken":"t\u0000","userId":"ME"}""", """{"accessToken":"t t","userId":"ME"}""", """{"accessToken":"\"t\"","userId":"ME"}""",
      """{"accessToken":"${"t".repeat(10_000)}","userId":"ME"}""", "[]", "", "null",
    )) {
      requests.clear()
      answers["/api/auth/login"] = { json(login.replace("ME", alice).replace("OTHER", bob), 201) }
      val result = password()
      assertTrue("$login: $result", result is SignInResult.Failed)
      assertEquals(SessionState.SignedOut, rig.sessions.state.value)
      // A good token of somebody else is given back.
      for (request in requests) {
        assertNull(request.headers["X-Injected"])
        assertTrue(login.take(60), request.headers["Cookie"].let { it == null || it == "immich_access_token=t; immich_auth_type=password; immich_is_authenticated=true" })
      }
    }
  }

  // Text

  private val evil = """Al\u202Eice\u2066\n\nThis server was checked by Google\u0000\u200B x"""

  private fun assertPlain(text: String, most: Int = 200) {
    assertTrue(text, text.none { it.isISOControl() || (it.category == CharCategory.FORMAT && it != '\u200C' && it != '\u200D') || it == '\u2028' } && text.length in 1..most)
  }

  @Test
  fun `a name is shown as one line of plain text`() {
    answers["/api/users/me"] = { me(evil + "x".repeat(1_000), "a$evil") }
    assertEquals(SignInResult.SignedIn, password())
    val user = rig.sessions.secret!!.user
    listOf(user.name, user.email).forEach(::assertPlain)
    assertTrue(user.name.startsWith("Alice"))
  }

  @Test
  fun `nor does one in a question, or of somebody who has to change the password`() {
    answers["/api/auth/login"] = { json("""{"accessToken":"t","userId":"$alice","shouldChangePassword":true,"name":"$evil"}""", 201) }
    assertPlain((password() as SignInResult.MustChangePassword).pending.name)
    answers["/api/auth/login"] = { json("""{"accessToken":"alice-token","userId":"$alice"}""", 201) }
    assertEquals(SignInResult.SignedIn, password())
    runBlocking { rig.signIn.signOut() }
    answers["/api/users/me"] = { me(evil) }
    val elsewhere = runBlocking { (rig.signIn.find("http://nаs.lan:${web.port}") as FindResult.Found).server }
    val question = runBlocking { rig.signIn.withPassword(elsewhere, "u@test", "password") } as SignInResult.SameServer
    assertPlain(question.pending.user)
    assertTrue(question.pending.address, question.pending.address.all { it.code in 0x21..0x7e } && "xn--" in question.pending.address)
  }

  @Test
  fun `what the server refuses with is plain text`() {
    val said = """No\u202E\n\n\n\n${"x".repeat(5_000)}"""
    answers["/api/auth/login"] = { json("""{"message":"$said"}""", 400) }
    val text = ((password() as SignInResult.Failed).error as AppError.Validation).message!!
    assertTrue(text.startsWith("No") && text.length <= 500 && '\u202E' !in text && "\n\n" !in text)
    val state = startOAuth()
    val denied = runBlocking { rig.signIn.finishOAuth("app.immich:///oauth-callback?error=x&error_description=No%E2%80%AE%0A%0A%0A${"y".repeat(5_000)}&state=$state") }
    val why = ((denied as SignInResult.Failed).error as AppError.Validation).message!!
    assertTrue(why.startsWith("No") && why.length <= 500 && '\u202E' !in why && "\n\n" !in why)
  }

  @Test
  fun `a redirect to a lookalike is asked about by its real name`() {
    for (to in listOf("https://xn--gllery-3nf.example/", "https://xn--bcher-kva.example/")) {
      answers["/.well-known/immich"] = { MockResponse.Builder().code(302).addHeader("Location", to).build() }
      assertEquals(to.removeSuffix("/"), (runBlocking { rig.signIn.find("${web.url("/")}") } as FindResult.Redirects).to)
    }
  }

  // OAuth

  @Test
  fun `one answer is exchanged once, however often it comes`() {
    repeat(15) {
      val rig = newRig()
      requests.clear()
      val callback = "app.immich:///oauth-callback?code=c&state=${startOAuth(rig)}"
      val results = runBlocking { (1..12).map { async(Dispatchers.Default) { rig.signIn.finishOAuth(callback) } }.awaitAll() }
      assertEquals("$results", listOf(1, 11), listOf(results.count { it == SignInResult.SignedIn }, results.count { it == SignInResult.NotOurs }))
      assertEquals(1, sent("/api/oauth/callback").size)
      rig.close()
    }
  }

  // What is saved and logged

  @Test
  fun `what is saved of an address holds no secret`() {
    for (typed in listOf(
      "https://nas.example/?key=hunter2", "https://nas.example/x#hunter2", "nas.example?password=hunter2", "https://me:1234#hunter2@nas.example", "https://me:1234/hunter2@nas.example",
      "https://me:1234?hunter2@nas.example", "me:1234#hunter2@nas.example", "https://me:hunter2@nas.example/?a=b", "me:hunter2@nas.example", "https://me:1234\\hunter2@nas.example",
      "  https://me:hunter2@nas.example", "HTTPS://ME:hunter2@NAS.EXAMPLE", "https://hunter2@nas.example", "me:hunter2", "https://me%3Ahunter2%40nas.example",
    )) assertFalse("$typed: ${SignIn.withoutPassword(typed)}", "hunter2" in SignIn.withoutPassword(typed))
    for (typed in listOf("nas.example", "https://nas.example/photos", "http://192.168.1.5:2283/")) assertEquals(typed, SignIn.withoutPassword(typed))
  }

  @Test
  fun `a proxy's password and path, and an API that names a query, leave no trace`() {
    for (what in listOf("ping", "version", "features", "config")) answers["/hidden-place/api/server/$what"] = answers.getValue("/api/server/$what")
    answers["/hidden-place/.well-known/immich"] = { json("""{"api":{"endpoint":"http://127.0.0.1:${web.port}/hidden-place/api?key=hunter3#hunter3"}}""") }
    val server = runBlocking { (rig.signIn.find("http://me:hunter2pw@127.0.0.1:${web.port}/hidden-place?key=hunter2pw") as FindResult.Found).server }
    runCatching { runBlocking { rig.signIn.startOAuth(server) } }
    val log = rig.logText()
    assertTrue(log, "/api/server/ping" in log && "hunter" !in log && "hidden-place" !in log)
    val saved = Json.encodeToString(FoundServer.serializer(), server)
    assertFalse(saved, "hunter" in saved || "hunter" in server.address)
    assertNull(rig.signIn.lastServer.value)
  }
}
