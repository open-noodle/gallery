package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.SessionSecret
import de.opennoodle.gallery.core.api.SignedInUser
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.Discovered
import de.opennoodle.gallery.core.http.Discovery
import de.opennoodle.gallery.core.http.FileSessionStore
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.NetworkSettings
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.RequestScope
import de.opennoodle.gallery.core.http.ServerAddress
import de.opennoodle.gallery.core.http.ServerWaits
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.forDisplay
import de.opennoodle.gallery.core.http.inAscii
import de.opennoodle.gallery.core.http.CookieText
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import de.opennoodle.gallery.core.http.origin
import de.opennoodle.gallery.core.http.SealedFile
import de.opennoodle.gallery.core.http.ProxyCookies
import de.opennoodle.gallery.core.http.Places
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64

class ServerSignIn(
  private val scope: CoroutineScope,
  private val sessions: SessionManager,
  private val store: FileSessionStore,
  base: OkHttpClient,
  private val settings: NetworkSettings,
  network: NetworkState,
  private val redactor: Redactor,
  private val cookies: ProxyCookies,
  private val pendingOAuth: SealedFile<PendingOAuth>,
  private val demoServer: String = SignIn.DEMO,
  private val now: () -> Long = System::currentTimeMillis,
  private val waits: ServerWaits = ServerWaits(),
) : SignIn {
  /** One attempt. Sealed on disk, because the app may be killed while the browser is in front of it. */
  @Serializable
  class PendingOAuth internal constructor(
    internal val endpoint: String,
    internal val state: String,
    internal val verifier: String,
    internal val place: String?,
    internal val startedAt: Long,
    /** Who signed in last when it started. */
    internal val after: Long,
  )

  private val places = Places(network, base.dns)
  private val client = base.newBuilder().socketFactory(places.sockets).callTimeout(Duration.ofMillis(waits.signIn)).build()
  // Its connections are used again for what comes after it, where they have to say which network they are of.
  private val discovery = Discovery(client, cookies, waits, ::headers)
  private val random = SecureRandom()
  private val isOffline = { !network.isConnected() }

  override val session get() = sessions

  override val lastServer = settings.state.map { it.lastServer }.stateIn(scope, SharingStarted.Eagerly, settings.state.value.lastServer)

  override fun isAddress(text: String) = ServerAddress.parse(text) != null

  override fun exposesSecrets(text: String): Boolean {
    val url = ServerAddress.parse(text)?.url ?: return false
    return !url.isHttps && (url.username.isNotEmpty() || headers(url).isNotEmpty())
  }

  override suspend fun isLocal(text: String): Boolean {
    val url = ServerAddress.parse(text)?.url ?: return false
    return runInterruptible(Dispatchers.IO) { places.isLocal(url) }
  }

  override suspend fun find(text: String): FindResult {
    val address = ServerAddress.parse(text) ?: return FindResult.Failed(FindResult.Reason.InvalidAddress)
    redactor.remember(address.url)
    return when (val found = discovery.resolve(address)) {
      is Discovered.Found -> FindResult.Found(refresh(FoundServer.of(found.endpoint)))
      is Discovered.Elsewhere -> {
        redactor.remember(found.to)
        FindResult.Redirects(address.url.inAscii(), elsewhere(found.to).inAscii())
      }
      Discovered.Unreachable -> FindResult.Failed(FindResult.Reason.Unreachable)
      Discovered.Handshake -> FindResult.Failed(FindResult.Reason.Handshake)
      Discovered.NotAServer -> FindResult.Failed(FindResult.Reason.NotAServer)
    }
  }

  /** An API's path is part of where the server is; a page's is not. */
  private fun elsewhere(to: HttpUrl): HttpUrl = to.newBuilder().username("").password("").query(null).fragment(null)
    .apply { if (!to.encodedPath.endsWith("/api")) encodedPath("/") }.build()

  override suspend fun refresh(server: FoundServer) =
    server.with(server.facts.updatedBy(ServerFacts.load(transport(server.url, places.place()))))

  override suspend fun findDemo() = find(demoServer)

  override suspend fun withPassword(server: FoundServer, email: String, password: String): SignInResult = attempt {
    val place = places.place()
    val answer: Login = call(server, place, "auth", "login", body = ApiCaller.json.encodeToString(Credentials(email, password)))
    remember(answer)
    if (answer.shouldChangePassword && !answer.isAdmin && server.facts.features?.passwordLogin != false) {
      SignInResult.MustChangePassword(PendingPassword(server, answer.accessToken, ServerText.line(answer.name), place))
    } else {
      complete(server.url, place, answer)
    }
  }

  override suspend fun withDemo(server: FoundServer): SignInResult = attempt {
    val place = places.place()
    complete(server.url, place, call(server, place, "auth", "demo-login"))
  }

  override suspend fun startOAuth(server: FoundServer): OAuthStart {
    val place = places.place()
    val state = randomText(24)
    val verifier = randomText(42)
    val challenge = base64(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))
    return try {
      val answer: Authorize =
        call(server, place, "oauth", "authorize", body = ApiCaller.json.encodeToString(AuthorizeRequest(SignIn.CALLBACK, state, challenge)))
      // It is opened in a browser, so it must be a page and not a command to another app.
      if (answer.url.toHttpUrlOrNull() == null) return OAuthStart.Disabled
      listOf(state, verifier, challenge).forEach(redactor::remember)
      if (sessions.state.value is SessionState.Active) return OAuthStart.Disabled
      withContext(Dispatchers.IO) { pendingOAuth.write(PendingOAuth("${server.url}", state, verifier, place, now(), sessions.generation)) }
      waiting.value = true
      OAuthStart.Ready(answer.url)
    } catch (e: AppException) {
      if (e.error is AppError.Validation) OAuthStart.Disabled else OAuthStart.Failed(e.error)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      OAuthStart.Failed(AppError.Bug(e))
    }
  }

  private val waiting = MutableStateFlow<Boolean?>(null)
  override val awaitsBrowser: StateFlow<Boolean?> = waiting.asStateFlow()

  init {
    scope.launch {
      val pending = pending() != null
      waiting.compareAndSet(null, pending)
      // Signed in by whatever means, or out: the attempt of before is over.
      var last = sessions.state.value
      sessions.state.collect {
        if (it != last) cancelOAuth()
        last = it
      }
    }
  }

  private suspend fun pending(): PendingOAuth? = withContext(Dispatchers.IO) { pendingOAuth.read() }?.takeIf {
    now() - it.startedAt in 0..OAUTH_MINUTES * 60_000L && it.after == sessions.generation && sessions.state.value !is SessionState.Active
  }

  override suspend fun cancelOAuth() {
    withContext(Dispatchers.IO) { pendingOAuth.delete() }
    waiting.value = false
  }

  private val taking = Mutex()

  override suspend fun finishOAuth(callback: String): SignInResult {
    val url = normalizeCallback(callback)
    val answer = if (url.startsWith("${SignIn.CALLBACK}?")) queryOf(url) else emptyMap()
    // Several may come at once, and one is exchanged.
    val request = taking.withLock {
      // Anyone can send one. Whoever does not know the state changes nothing, least of all the attempt.
      pending()?.takeIf { answer["state"]?.singleOrNull() == it.state }?.also { cancelOAuth() }
    } ?: return SignInResult.NotOurs
    return attempt {
      when {
        answer["error"]?.first() == "access_denied" -> SignInResult.Cancelled
        "error" in answer -> SignInResult.Failed(AppError.Validation(ServerText.lines((answer["error_description"] ?: answer.getValue("error")).first())))
        else -> {
          answer["code"]?.forEach(redactor::remember)
          val endpoint = request.endpoint.toHttpUrl()
          val body = ApiCaller.json.encodeToString(Callback(url, request.state, request.verifier))
          val login: Login = decode(transport(endpoint, request.place).execute(ApiRequest("POST", listOf("oauth", "callback"), body = body)))
          complete(endpoint, request.place, login, request.after)
        }
      }
    }
  }

  override suspend fun changePassword(pending: PendingPassword, current: String, new: String): AppError? = try {
    val transport = transport(pending.server.url, pending.place, pending.token)
    val body = ApiCaller.json.encodeToString(NewPassword(current, new))
    transport.execute(ApiRequest("POST", listOf("auth", "change-password"), body = body))
    clearDemand(transport, new)
    forget(pending)
    null
  } catch (e: AppException) {
    e.error
  }

  /** Servers before immich-31276 keep demanding a change after it was made, except by the call their web app uses. */
  private suspend fun clearDemand(transport: HttpTransport, password: String) {
    try {
      val me: Me = decode(transport.execute(ApiRequest("GET", listOf("users", "me"))))
      if (!me.shouldChangePassword) return
      transport.execute(ApiRequest("PATCH", listOf("users", "me"), body = ApiCaller.json.encodeToString(OwnPassword(password))))
    } catch (_: AppException) {
      // The password is changed; at worst it is asked for once more.
    }
  }

  override suspend fun forget(pending: PendingPassword) = logOut(pending.server.url, pending.place, pending.token)

  override suspend fun signOut(): Boolean {
    cancelOAuth()
    val secret = sessions.secret
    val told = secret?.let {
      scope.launch {
        // Where the address was never verified it is told nothing, and the server keeps a session no one has a token for.
        val url = it.endpoint.toHttpUrl()
        val place = places.place()
        if (places.entry(url, place) in it.verified) logOut(url, place, it.token)
      }
    }
    val done = try {
      sessions.signOut()
      true
    } catch (_: IllegalStateException) {
      false
    }
    told?.join()
    return done
  }

  /** It becomes a cookie, and nothing but its value. */
  private fun remember(login: Login) {
    if (!CookieText.isValue(login.accessToken)) throw AppException(AppError.Bug(IllegalStateException("not a token")))
    redactor.remember(login.accessToken)
  }

  private suspend fun complete(endpoint: HttpUrl, place: String?, login: Login, after: Long? = null): SignInResult {
    remember(login)
    return orLogOut(endpoint, place, login.accessToken) {
      val me: Me = decode(transport(endpoint, place, login.accessToken).execute(ApiRequest("GET", listOf("users", "me"))))
      val id = RemoteId.parse(me.id)
      if (id == null || !me.id.equals(login.userId, ignoreCase = true)) throw AppException(AppError.Bug(IllegalStateException("another user")))
      // A private address says which server it is only on this network, if it still is this network.
      val key = if (isStill(endpoint, place)) onDisk { places.accountKey(endpoint, place) } else null
      val known = store.lookUp(id, key ?: "", if (key == null) emptyList() else onDisk { places.accountKeysBefore(endpoint, place) })
      val account = known.account
      val last = known.last
      when {
        account != null -> activate(endpoint, place, login, me, account, key, after)
        last == null -> activate(endpoint, place, login, me, store.newAccount(id), key, after)
        else -> SignInResult.SameServer(
          PendingAccount(
            endpoint.inAscii(), ServerText.line(me.name).ifEmpty { ServerText.line(me.email) },
            complete = { same ->
              orLogOut(endpoint, place, login.accessToken) {
                activate(endpoint, place, login, me, if (same) last else store.newAccount(id), key.takeIf { isStill(endpoint, place) }, after)
              }
            },
            forget = { logOut(endpoint, place, login.accessToken) },
          ),
        )
      }
    }
  }

  private fun isStill(endpoint: HttpUrl, place: String?) = places.isSafe(endpoint) || places.place() == place

  private suspend fun <T> onDisk(block: () -> T): T = runInterruptible(Dispatchers.IO) {
    try {
      block()
    } catch (e: IOException) {
      throw AppException(AppError.Unreachable, e)
    }
  }

  private suspend fun orLogOut(endpoint: HttpUrl, place: String?, token: String, block: suspend () -> SignInResult): SignInResult = try {
    block()
  } catch (e: Exception) {
    scope.launch { logOut(endpoint, place, token) }
    throw e
  }

  private suspend fun activate(
    endpoint: HttpUrl,
    place: String?,
    login: Login,
    me: Me,
    account: AccountKey,
    key: String?,
    after: Long?,
  ): SignInResult {
    key?.let { store.link(account, it) }
    val entry = places.entry(endpoint, place)?.takeIf { isStill(endpoint, place) }
    val user = SignedInUser(ServerText.line(me.name), ServerText.line(me.email), me.isAdmin)
    sessions.signIn(account, SessionSecret("$endpoint", login.accessToken, user, setOf(endpoint.origin), setOfNotNull(entry)), after)
    // It only saves typing the address next time.
    scope.launch {
      try {
        settings.update { it.copy(lastServer = endpoint.forDisplay()) }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
      }
    }
    return SignInResult.SignedIn
  }

  override suspend fun answerSameServer(pending: PendingAccount, same: Boolean): SignInResult = attempt { pending.complete(same) }

  override suspend fun forget(pending: PendingAccount) = pending.forget()

  /** Best effort. The session ends here whatever the server says. */
  private suspend fun logOut(endpoint: HttpUrl, place: String?, token: String) {
    withTimeoutOrNull(waits.signOut) {
      try {
        transport(endpoint, place, token).execute(ApiRequest("POST", listOf("auth", "logout")))
      } catch (_: AppException) {
      }
    }
  }

  private suspend fun attempt(block: suspend () -> SignInResult): SignInResult = try {
    block()
  } catch (e: AppException) {
    SignInResult.Failed(e.error)
  } catch (e: CancellationException) {
    throw e
  } catch (e: Exception) {
    // The token cannot be kept, or the previous account is not cleared yet.
    SignInResult.Failed(AppError.Bug(e))
  }

  private fun headers(url: HttpUrl): List<CustomHeader> = settings.state.value.headersFor(url)

  /** [place] is where the user was when they asked for this; it goes nowhere else. */
  private fun transport(endpoint: HttpUrl, place: String?, token: String? = null): HttpTransport {
    val scope = RequestScope(endpoint, headers(endpoint), token, cookies.current(), places.guard(place, allowPrivate = true))
    val clean = endpoint.newBuilder().username("").password("").build()
    return HttpTransport(client, { clean }, { tag(RequestScope::class.java, scope) }, Most.ONE, isOffline)
  }

  private suspend inline fun <reified T> call(server: FoundServer, place: String?, vararg path: String, body: String? = null): T =
    decode(transport(server.url, place).execute(ApiRequest("POST", path.toList(), body = body)))

  private inline fun <reified T> decode(text: String): T = try {
    ApiCaller.json.decodeFromString(text)
  } catch (_: kotlinx.serialization.SerializationException) {
    throw AppException(AppError.Bug(IllegalStateException("undecodable answer")))
  }

  private fun randomText(bytes: Int) = base64(ByteArray(bytes).also(random::nextBytes))

  private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

  @Serializable
  private class Credentials(val email: String, val password: String)

  @Serializable
  private class Login(
    val accessToken: String,
    val userId: String,
    val name: String? = null,
    val isAdmin: Boolean = false,
    val shouldChangePassword: Boolean = false,
  )

  @Serializable
  private class Me(val id: String, val email: String = "", val name: String = "", val isAdmin: Boolean = false, val shouldChangePassword: Boolean = false)

  @Serializable
  private class AuthorizeRequest(val redirectUri: String, val state: String, val codeChallenge: String)

  @Serializable
  private class Authorize(val url: String)

  @Serializable
  private class Callback(val url: String, val state: String, val codeVerifier: String)

  @Serializable
  private class OwnPassword(val password: String)

  @Serializable
  private class NewPassword(val password: String, val newPassword: String)

  internal companion object {
    const val OAUTH_MINUTES = 15

    private val callback = Regex("^(?!https?:)([a-z][a-z0-9+.-]*):/{1,3}oauth-callback(?=[?#]|$)", RegexOption.IGNORE_CASE)

    /** Providers keep any number of slashes; the server wants three. */
    fun normalizeCallback(url: String): String {
      val match = callback.find(url) ?: return url
      return match.groupValues[1] + ":///oauth-callback" + url.substring(match.range.last + 1)
    }

    private fun queryOf(url: String): Map<String, List<String>> {
      val query = url.substringAfter('?').substringBefore('#')
      val parsed = "http://x/?$query".toHttpUrlOrNull() ?: return emptyMap()
      return parsed.queryParameterNames.associateWith { name -> parsed.queryParameterValues(name).map { it.orEmpty() } }
    }
  }
}
