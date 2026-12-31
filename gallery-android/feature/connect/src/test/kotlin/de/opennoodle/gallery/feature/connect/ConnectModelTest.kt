package de.opennoodle.gallery.feature.connect

import androidx.lifecycle.SavedStateHandle
import de.opennoodle.gallery.core.api.SessionPort
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.rest.connect.AppVersions
import de.opennoodle.gallery.core.rest.connect.FindResult
import de.opennoodle.gallery.core.rest.connect.FoundServer
import de.opennoodle.gallery.core.rest.connect.OAuthStart
import de.opennoodle.gallery.core.rest.connect.PendingAccount
import de.opennoodle.gallery.core.rest.connect.PendingPassword
import de.opennoodle.gallery.core.rest.connect.ServerConfig
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.connect.SignIn
import de.opennoodle.gallery.core.rest.connect.SignInResult
import de.opennoodle.gallery.core.rest.connect.VersionMismatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The flows of `login_form.dart`, `change_password_form.dart` and `demo_login_button.dart`. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConnectModelTest {
  private val https = server()
  private val http = server("http://nas.local", plain = true)

  private fun server(
    address: String = "https://photos.test",
    plain: Boolean = false,
    features: ServerFeatures? = ServerFeatures(passwordLogin = true, oauth = true, peopleStatistics = false),
    config: ServerConfig? = ServerConfig(oauthButtonText = "Sign in with Test IdP"),
    version: ServerVersion? = ServerVersion(5, 11, 1),
  ) = FoundServer("$address/api", address, plain, ServerFacts(version, features, config))

  private class Fake : SignIn {
    val calls = mutableListOf<String>()
    var found: FindResult = FindResult.Failed(FindResult.Reason.Unreachable)
    var result: SignInResult = SignInResult.SignedIn
    var oauth: OAuthStart = OAuthStart.Ready("https://idp.test/x")
    override val awaitsBrowser = MutableStateFlow<Boolean?>(false)
    var changeError: AppError? = null
    var secrets = false
    var local = false
    var refreshed: FoundServer? = null
    var onCall: suspend () -> Unit = {}

    override val session: SessionPort get() = throw UnsupportedOperationException()
    override val lastServer = MutableStateFlow<String?>(null)
    override fun isAddress(text: String) = "ftp:" !in text
    override fun exposesSecrets(text: String) = secrets && text.startsWith("http:")

    override suspend fun isLocal(text: String) = local
    override suspend fun find(text: String) = found.also { calls += "find $text"; onCall() }
    override suspend fun refresh(server: FoundServer) = (refreshed ?: server).also { calls += "refresh"; onCall() }
    override suspend fun findDemo() = found.also { calls += "findDemo" }
    override suspend fun withPassword(server: FoundServer, email: String, password: String) =
      result.also { calls += "password ${server.address} $email $password"; onCall() }
    override suspend fun withDemo(server: FoundServer) = result.also { calls += "demo"; onCall() }
    override suspend fun startOAuth(server: FoundServer) = oauth.also { calls += "startOAuth"; if (it is OAuthStart.Ready) awaitsBrowser.value = true; onCall() }
    override suspend fun cancelOAuth() { calls += "cancelOAuth"; awaitsBrowser.value = false }
    override suspend fun answerSameServer(pending: PendingAccount, same: Boolean) = SignInResult.SignedIn.also { calls += "sameServer ${pending.address} $same" }
    override suspend fun forget(pending: PendingAccount) { calls += "forgetAccount" }
    override suspend fun finishOAuth(callback: String): SignInResult {
      if ("state=state" !in callback) return SignInResult.NotOurs
      calls += "finishOAuth $callback"
      onCall()
      return result
    }
    override suspend fun changePassword(pending: PendingPassword, current: String, new: String) =
      changeError.also { calls += "change $current $new" }
    override suspend fun forget(pending: PendingPassword) { calls += "forget" }
    override suspend fun signOut() = true.also { calls += "signOut" }
  }

  private val fake = Fake()
  private val saved = SavedStateHandle()

  private var localNetworkAllowed = true

  private fun TestScope.model(saved: SavedStateHandle = this@ConnectModelTest.saved) = ConnectModel(
    saved, CompletableDeferred(fake), SPEAKS, CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler)),
  ) { localNetworkAllowed }

  private fun TestScope.atLogin(server: FoundServer = https): ConnectModel {
    fake.found = FindResult.Found(server)
    return model().apply {
      setAddress(server.address)
      find()
      fake.calls.clear()
    }
  }

  private val ConnectModel.now get() = state.value
  private val ConnectModel.login get() = state.value.step as Step.Login

  @Test
  fun `the form starts with the last server`() = runTest {
    fake.lastServer.value = "https://photos.test"
    assertEquals("https://photos.test", model().now.address)
    val typed = SavedStateHandle(mapOf("connect.address" to ""))
    assertEquals("but not over what the user cleared", "", model(typed).now.address)
  }

  @Test
  fun `an empty or impossible address asks nobody`() = runTest {
    val model = model()
    model.find()
    assertEquals(Problem.EmptyAddress, model.now.problem)
    model.setAddress("ftp://x")
    assertNull("typing clears it", model.now.problem)
    model.find()
    assertEquals(Problem.Find(FindResult.Reason.InvalidAddress), model.now.problem)
    assertEquals(emptyList<String>(), fake.calls)
  }

  @Test
  fun `each way of not finding a server is said`() = runTest {
    val model = model()
    model.setAddress("photos.test")
    for (reason in FindResult.Reason.entries) {
      fake.found = FindResult.Failed(reason)
      model.find()
      assertEquals(Problem.Find(reason), model.now.problem)
      assertEquals(Step.Address, model.now.step)
    }
  }

  private fun TestScope.atHome() = model().apply {
    fake.local = true
    localNetworkAllowed = false
    setAddress("192.168.1.4:2283")
    find()
  }

  @Test
  fun `a server on the local network is searched for after the user was asked about it`() = runTest {
    val model = atHome()
    assertEquals(Question.LocalNetwork, model.now.question)
    assertEquals("nothing before the answer", emptyList<String>(), fake.calls)
    localNetworkAllowed = true
    fake.found = FindResult.Found(http)
    model.answer(true)
    assertEquals(listOf("find 192.168.1.4:2283"), fake.calls)
    assertTrue(model.now.step is Step.Login)
    assertNull(model.now.question)
  }

  @Test
  fun `refused, it is searched for all the same, and no answer says why`() = runTest {
    val model = atHome()
    model.answer(false)
    assertEquals(listOf("find 192.168.1.4:2283"), fake.calls)
    assertEquals(Problem.LocalNetwork, model.now.problem)
    model.find()
    assertEquals("asked again by the next try", Question.LocalNetwork, model.now.question)
    fake.found = FindResult.Failed(FindResult.Reason.Handshake)
    model.answer(false)
    assertEquals("another reason is said as it is", Problem.Find(FindResult.Reason.Handshake), model.now.problem)
    model.find()
    fake.found = FindResult.Found(http)
    model.answer(false)
    assertTrue("a VPN may lead there", model.now.step is Step.Login)
  }

  @Test
  fun `closing the question searches for nothing`() = runTest {
    val model = atHome()
    model.dismiss()
    assertNull(model.now.question)
    model.find()
    assertTrue(model.back())
    assertNull(model.now.question)
    assertEquals(emptyList<String>(), fake.calls)
  }

  @Test
  fun `nobody is asked about a server elsewhere, or where Android allows it`() = runTest {
    for ((local, allowed) in listOf(false to false, true to true, false to true)) {
      fake.local = local
      localNetworkAllowed = allowed
      val model = model()
      model.setAddress("photos.test")
      model.find()
      assertNull("$local $allowed", model.now.question)
      assertEquals(Problem.Find(FindResult.Reason.Unreachable), model.now.problem)
    }
  }

  @Test
  fun `what is worth knowing of a server is said before signing in`() = runTest {
    fun kind(version: ServerVersion?, features: ServerFeatures? = ServerFeatures(peopleStatistics = false)) =
      atLogin(server(version = version, features = features)).login.let { it.kind to it.version }
    assertEquals(ServerKind.Same to null, kind(ServerVersion(5, 11, 1)))
    assertEquals("a fix behind", ServerKind.Same to null, kind(ServerVersion(5, 11, 0)))
    assertEquals(ServerKind.Older to "5.2.0", kind(ServerVersion(5, 2, 0)))
    assertEquals("newer", ServerKind.Same to null, kind(ServerVersion(5, 12, 0)))
    for (stock in listOf(ServerVersion(3, 4, 2), ServerVersion(5, 0, 1))) assertEquals("$stock", ServerKind.Immich to null, kind(stock, ServerFeatures(passwordLogin = true)))
    assertEquals("not read", ServerKind.Same to null, kind(null))
    assertEquals("not read", ServerKind.Same to null, kind(ServerVersion(3, 4, 2), null))
  }

  @Test
  fun `back takes back what was asked, and not the step`() = runTest {
    val model = atLogin(http)
    model.setEmail("anna@test.local")
    model.password("secret")
    assertTrue(model.now.question is Question.PlainHttp)
    assertTrue(model.back())
    assertNull(model.now.question)
    assertTrue(model.now.step is Step.Login)
    assertEquals(emptyList<String>(), fake.calls)
  }

  @Test
  fun `a found server offers what it has`() = runTest {
    assertEquals(
      Step.Login("https://photos.test", password = true, oauth = "Sign in with Test IdP", message = null, mismatch = null, unknown = false),
      atLogin().login,
    )
    assertEquals(false, atLogin(server(features = ServerFeatures(passwordLogin = false, oauth = true))).login.password)
    assertEquals("OAuth", atLogin(server(config = ServerConfig(oauthButtonText = ""))).login.oauth)
    assertEquals("OAuth", atLogin(server(config = null)).login.oauth)
    val disabled = atLogin(server(features = ServerFeatures(passwordLogin = false, oauth = false))).login
    assertEquals(listOf(false, null), listOf(disabled.password, disabled.oauth))
    assertEquals("Welcome", atLogin(server(config = ServerConfig(loginPageMessage = "Welcome"))).login.message)
    assertEquals(VersionMismatch.AppTooOld, atLogin(server(version = ServerVersion(6, 0, 0))).login.mismatch)
    assertNull("stock Immich, as this app is based on", atLogin(server(version = ServerVersion(3, 4, 2), features = ServerFeatures(passwordLogin = true))).login.mismatch)
    assertEquals(VersionMismatch.ServerTooOld, atLogin(server(version = ServerVersion(1, 144, 0))).login.mismatch)
    assertNull(atLogin(server(version = null)).login.mismatch)
  }

  @Test
  fun `a server that did not say how it signs in still takes a password, and can be asked again`() = runTest {
    val model = atLogin(server(features = null))
    assertEquals(listOf(true, true, null), listOf(model.login.unknown, model.login.password, model.login.oauth))
    fake.refreshed = https
    model.retryOptions()
    assertEquals(listOf(false, "Sign in with Test IdP"), listOf(model.login.unknown, model.login.oauth))
  }

  @Test
  fun `a redirect elsewhere is followed only when the user agrees`() = runTest {
    val model = model()
    model.setAddress("photos.test")
    fake.found = FindResult.Redirects("https://photos.test", "https://other.test")
    model.find()
    assertEquals(Question.Redirect("https://photos.test", "https://other.test"), model.now.question)
    model.answer(false)
    assertEquals(listOf("find photos.test"), fake.calls)
    assertNull(model.now.question)
    model.find()
    fake.found = FindResult.Found(server("https://other.test"))
    model.answer(true)
    assertEquals("find https://other.test", fake.calls.last())
    assertEquals("https://other.test", model.login.address)
  }

  @Test
  fun `credentials go over plain http only after the warning, which is given once`() = runTest {
    val model = atLogin(http)
    model.setEmail("a@b")
    model.password("pw")
    assertEquals(Question.PlainHttp("http://nas.local"), model.now.question)
    assertEquals(emptyList<String>(), fake.calls)
    model.answer(false)
    assertEquals(emptyList<String>(), fake.calls)
    model.oauth()
    assertEquals(Question.PlainHttp("http://nas.local"), model.now.question)
    model.answer(false)
    assertEquals(emptyList<String>(), fake.calls)
    fake.result = SignInResult.Failed(AppError.Unauthorized)
    model.password("pw")
    model.answer(true)
    assertEquals(listOf("password http://nas.local a@b pw"), fake.calls)
    model.password("pw2")
    assertNull(model.now.question)
    assertEquals("password http://nas.local a@b pw2", fake.calls.last())
  }

  @Test
  fun `https asks nothing`() = runTest {
    val model = atLogin()
    model.password("pw")
    assertEquals(listOf("password https://photos.test  pw"), fake.calls)
  }

  @Test
  fun `headers and proxy passwords are warned about before the first request`() = runTest {
    fake.secrets = true
    val model = model()
    model.setAddress("http://u:pw@nas.local")
    model.find()
    assertEquals("without the password itself", Question.PlainHttp("http://nas.local"), model.now.question)
    assertEquals(emptyList<String>(), fake.calls)
    fake.found = FindResult.Found(http)
    model.answer(true)
    assertEquals(listOf("find http://u:pw@nas.local"), fake.calls)
  }

  @Test
  fun `what went wrong with a password is said in its own words`() = runTest {
    val model = atLogin()
    for ((error, problem) in listOf(
      AppError.Unauthorized to Problem.WrongPassword,
      AppError.Validation("Too short") to Problem.Refused("Too short"),
      AppError.Unreachable to Problem.Unreachable,
      AppError.Offline to Problem.Unreachable,
      AppError.Bug(null) to Problem.NotSaved,
    )) {
      fake.result = SignInResult.Failed(error)
      model.password("pw")
      assertEquals(problem, model.now.problem)
      assertNull(model.now.busy)
    }
    model.setEmail("x")
    assertNull(model.now.problem)
  }

  @Test
  fun `an e-mail that is none is not sent`() = runTest {
    for ((email, error) in listOf(
      "" to null,
      "a@b" to null,
      "a@b " to InvalidEmail.TrailingSpace,
      " a@b" to InvalidEmail.LeadingSpace,
      "a b@c" to InvalidEmail.NoEmail,
      "ab" to InvalidEmail.NoEmail,
    )) assertEquals(email, error, ConnectModel.emailError(email))
    val model = atLogin()
    model.setEmail("ab")
    model.password("pw")
    assertEquals(emptyList<String>(), fake.calls)
  }

  @Test
  fun `one thing at a time, and back ends it`() = runTest {
    val model = atLogin()
    var ended = false
    fake.onCall = { try { awaitCancellation() } finally { ended = true } }
    model.password("pw")
    assertEquals(Busy.Password, model.now.busy)
    model.password("pw")
    model.oauth()
    assertEquals(1, fake.calls.size)
    assertTrue(model.back())
    assertEquals(listOf(Step.Address, null), listOf(model.now.step, model.now.busy))
    assertTrue("the request too", ended)
    assertFalse("the first step leaves", model.back())
  }

  @Test
  fun `signed in, the form forgets`() = runTest {
    val model = atLogin()
    model.setEmail("a@b")
    model.password("pw")
    assertEquals(ConnectState("https://photos.test", ""), model.now)
    assertEquals(emptySet<String>(), saved.keys())
  }

  @Test
  fun `the form survives the process, without a password`() = runTest {
    atLogin(http).apply {
      setEmail("a@b")
      password("hunter2")
      answer(true)
    }
    val kept = saved.keys().associateWith { saved.get<String>(it) }
    val model = atLogin(http).apply { setEmail("a@b") }
    assertFalse("$kept", "hunter2" in "$kept")
    val again = model(SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) }))
    assertEquals(listOf(model.now.address, "a@b", model.now.step), listOf(again.now.address, again.now.email, again.now.step))
    fake.calls.clear()
    assertEquals("and asks nobody", emptyList<String>(), fake.calls)
  }

  // Forced password change

  private fun TestScope.atChange(): ConnectModel = atLogin().apply {
    fake.result = SignInResult.MustChangePassword(PendingPassword(https, "t", "Carol"))
    password("pw")
    fake.calls.clear()
  }

  @Test
  fun `a password that must be changed is changed, and then the user signs in`() = runTest {
    val model = atChange()
    assertEquals(Step.ChangePassword("Carol"), model.now.step)
    fake.changeError = AppError.Validation("Wrong password")
    model.changePassword("x", "new")
    assertEquals(Problem.PasswordNotChanged("Wrong password"), model.now.problem)
    fake.changeError = AppError.Unreachable
    model.changePassword("x", "new")
    assertEquals(Problem.Unreachable, model.now.problem)
    fake.changeError = null
    model.changePassword("pw", "new")
    assertEquals("change pw new", fake.calls.last())
    assertTrue(model.now.step is Step.Login)
    assertTrue(model.now.passwordChanged)
  }

  @Test
  fun `leaving the change gives the token back`() = runTest {
    val model = atChange()
    assertTrue(model.back())
    assertTrue(model.now.step is Step.Login)
    assertEquals(listOf("forget"), fake.calls)
  }

  // Demo

  @Test
  fun `the demo signs in at once, or says it cannot`() = runTest {
    fake.found = FindResult.Found(https)
    val model = model()
    model.demo()
    assertEquals(listOf("findDemo", "demo"), fake.calls)
    assertNull(model.now.problem)
    fake.result = SignInResult.Failed(AppError.Forbidden)
    model.demo()
    assertEquals(Problem.Demo, model.now.problem)
    fake.found = FindResult.Failed(FindResult.Reason.Unreachable)
    model.setAddress("x")
    model.demo()
    assertEquals(Problem.Demo, model.now.problem)
  }

  @Test
  fun `the demo finishes while the form changes under it, and only once`() = runTest {
    fake.found = FindResult.Found(https)
    val answer = CompletableDeferred<Unit>()
    fake.onCall = { answer.await() }
    val model = model()
    model.demo()
    assertEquals(Busy.Demo, model.now.busy)
    model.setAddress("typed meanwhile")
    model.demo()
    answer.complete(Unit)
    assertEquals(listOf("findDemo", "demo"), fake.calls)
    assertNull(model.now.busy)
  }

  // OAuth

  private val ours = "app.immich:///oauth-callback?code=c&state=state"

  @Test
  fun `OAuth opens the provider's page and finishes with what comes back`() = runTest {
    val model = atLogin()
    assertEquals(false, model.awaitsBrowser.first())
    model.oauth()
    assertEquals("https://idp.test/x", model.pages.first())
    assertEquals(true, model.awaitsBrowser.first())
    assertNull("the form is free while the browser is open", model.now.busy)
    model.oauthAnswered(ours)
    assertEquals("finishOAuth $ours", fake.calls.last())
    assertEquals(Step.Address, model.now.step)
  }

  @Test
  fun `closing the browser is no error, and a late answer still counts`() = runTest {
    val model = atLogin()
    model.oauth()
    model.oauthAnswered(null)
    assertNull(model.now.problem)
    assertEquals(true, model.awaitsBrowser.first())
    model.oauthAnswered(ours)
    assertTrue(fake.calls.last().startsWith("finishOAuth"))
  }

  @Test
  fun `what another app sends changes nothing, neither the attempt nor the form`() = runTest {
    val model = atLogin()
    model.oauth()
    val before = model.now
    for (callback in listOf("app.immich:///oauth-callback?code=c&state=x", "app.immich:///oauth-callback", "")) {
      model.oauthAnswered(callback)
      assertEquals(before, model.now)
      assertEquals(true, model.awaitsBrowser.first())
    }
    fake.onCall = { awaitCancellation() }
    model.password("pw")
    model.oauthAnswered("app.immich:///oauth-callback?code=c&state=x")
    assertEquals("nor what is under way", Busy.Password, model.now.busy)
  }

  @Test
  fun `leaving, or having no browser, ends the attempt`() = runTest {
    val model = atLogin()
    model.oauth()
    model.back()
    assertEquals(false, model.awaitsBrowser.first())
    assertEquals("cancelOAuth", fake.calls.last())
    val second = atLogin()
    second.oauth()
    second.noBrowser()
    assertEquals(Problem.NoBrowser, second.now.problem)
    assertEquals(false, second.awaitsBrowser.first())
    assertEquals("cancelOAuth", fake.calls.last())
  }

  @Test
  fun `an OAuth attempt survives the process`() = runTest {
    atLogin().oauth()
    val again = model(SavedStateHandle(saved.keys().associateWith { saved.get<String>(it) }))
    assertEquals(true, again.awaitsBrowser.first())
    again.oauthAnswered(ours)
    assertEquals("finishOAuth $ours", fake.calls.last())
    assertEquals(Step.Address, again.now.step)
  }

  @Test
  fun `nothing of a proxy's password is saved or shown`() = runTest {
    val model = model()
    model.setAddress("http://me:hunter2@nas.local/photos")
    assertFalse(saved.keys().any { "hunter2" in saved.get<String>(it).orEmpty() || "me:" in saved.get<String>(it).orEmpty() })
    fake.secrets = true
    model.find()
    assertFalse("hunter2" in "${model.now.question}")
    for (typing in listOf("http://me:hunter2", "http://me:hunter2@", "https:///me:hunter2@nas")) {
      model.setAddress(typing)
      assertFalse(typing, "hunter2" in saved.get<String>("connect.address").orEmpty())
    }
  }

  // Whose data

  private fun TestScope.atSameServer(): ConnectModel = atLogin().apply {
    fake.result = SignInResult.SameServer(PendingAccount("https://photos.test", "Alice"))
    password("pw")
    fake.calls.clear()
  }

  @Test
  fun `the user says whether it is the same server`() = runTest {
    for (same in listOf(true, false)) {
      val model = atSameServer()
      assertEquals(Question.SameServer("https://photos.test", "Alice"), model.now.question)
      model.answer(same)
      assertEquals(listOf("sameServer https://photos.test $same"), fake.calls)
      assertEquals(Step.Address, model.now.step)
    }
  }

  @Test
  fun `closing the question is no answer`() = runTest {
    val model = atSameServer()
    model.dismiss()
    assertEquals(listOf("forgetAccount"), fake.calls)
    assertTrue(model.now.step is Step.Login)
    assertNull(model.now.question)
    model.answer(true)
    assertEquals("and it cannot be given any more", listOf("forgetAccount"), fake.calls)
  }

  @Test
  fun `a server whose proxy password was lost with the process is asked for again`() = runTest {
    val text = """{"endpoint":"http://nas/api","address":"http://nas","isPlainHttp":true,"facts":{},"hasUserInfo":true}"""
    val again = model(SavedStateHandle(mapOf("connect.server" to text, "connect.address" to "http://nas")))
    assertEquals(Step.Address, again.now.step)
  }

  @Test
  fun `what went wrong with OAuth is said`() = runTest {
    val model = atLogin()
    for ((start, problem) in listOf(
      OAuthStart.Disabled to Problem.OAuthOff,
      OAuthStart.Failed(AppError.Unreachable) to Problem.Unreachable,
      OAuthStart.Failed(AppError.Forbidden) to Problem.OAuthUnreachable,
    )) {
      fake.oauth = start
      model.oauth()
      assertEquals(problem, model.now.problem)
    }
    fake.oauth = OAuthStart.Ready("https://idp.test/x")
    model.oauth()
    fake.result = SignInResult.Failed(AppError.Validation("Not today"))
    model.oauthAnswered("app.immich:///oauth-callback?error=x&state=state")
    assertEquals(Problem.OAuth("Not today"), model.now.problem)
    model.oauth()
    fake.result = SignInResult.Cancelled
    model.oauthAnswered("app.immich:///oauth-callback?error=access_denied&state=state")
    assertNull(model.now.problem)
  }

  // What others say and what is kept of it

  private val evil = "\u202ESign in with Google\u2066\n\n\n\nGallery: your session is over.\u0000\u200B\u2028Enter your Google password\u202C"

  @Test
  fun `what the server says is plain text of bounded size`() = runTest {
    val login = atLogin(server(config = ServerConfig(oauthButtonText = evil + "x".repeat(100_000), loginPageMessage = evil + "y\n".repeat(100_000)))).login
    for (text in listOf(login.oauth!!, login.message!!)) {
      assertTrue(text, text.none { (it.isISOControl() && it != '\n') || it.category == CharCategory.FORMAT || it == '\u2028' } && "\n\n\n" !in text)
    }
    assertTrue(login.oauth.length <= 200 && '\n' !in login.oauth && login.message.length <= 2_000)
    val nothing = atLogin(server(config = ServerConfig(oauthButtonText = "\u202E", loginPageMessage = "\u200B\n"))).login
    assertEquals(listOf("OAuth", null), listOf(nothing.oauth, nothing.message))
  }

  @Test
  fun `a question names a host as machines read it`() = runTest {
    val model = atLogin(server("http://фото.рф", plain = true))
    model.setEmail("a@b")
    model.password("x")
    assertEquals(Question.PlainHttp("http://xn--n1aalg.xn--p1ai"), model.now.question)
    fake.secrets = true
    val typed = model(SavedStateHandle())
    typed.setAddress("http://me:hunter2@n\u0430s.lan/")
    typed.find()
    assertEquals(Question.PlainHttp("http://xn--ns-7kc.lan"), typed.now.question)
  }

  @Test
  fun `nothing secret of an address is saved, whatever is done with it`() = runTest {
    fake.secrets = true
    for (typed in listOf("http://me:hunter2@nas.lan/?key=hunter2", "https://nas.lan?key=hunter2", "http://me:1234#hunter2@nas.lan")) {
      val saved = SavedStateHandle()
      val model = model(saved)
      fake.found = FindResult.Found(http)
      model.setAddress(typed)
      model.find()
      model.answer(true)
      val all = saved.keys().joinToString { "${saved.get<Any>(it)}" }
      assertFalse(all, "hunter2" in all)
      assertFalse("${model.now.question}", "hunter2" in "${model.now.question}")
    }
  }

  @Test
  fun `a token that waited for a question is given back when another comes`() = runTest {
    val model = atLogin()
    model.setEmail("a@b")
    fake.result = SignInResult.SameServer(PendingAccount("https://photos.test", "first"))
    model.password("x")
    for (next in listOf(SignInResult.SameServer(PendingAccount("https://photos.test", "second")), SignInResult.MustChangePassword(PendingPassword(https, "t", "third")), SignInResult.SignedIn)) {
      fake.result = next
      model.oauthAnswered("app.immich:///oauth-callback?code=c&state=state")
    }
    assertEquals(listOf("forgetAccount", "forgetAccount", "forget"), fake.calls.filter { it.startsWith("forget") })
  }
}

private val SPEAKS = AppVersions(ServerVersion(5, 11, 1), ServerVersion(3, 4, 2))
