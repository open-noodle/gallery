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
import de.opennoodle.gallery.core.http.SessionManager
import de.opennoodle.gallery.core.http.forDisplay
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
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
  private val network: NetworkState,
  private val redactor: Redactor,
  private val demoServer: String = SignIn.DEMO,
) : SignIn {
  private val client = base.newBuilder().callTimeout(Duration.ofSeconds(30)).build()
  private val discovery = Discovery(base) { headers() }
  private val random = SecureRandom()

  override val session get() = sessions

  override val lastServer = settings.state.map { it.lastServer }.stateIn(scope, SharingStarted.Eagerly, settings.state.value.lastServer)

  override fun isAddress(text: String) = ServerAddress.parse(text) != null

  override fun exposesSecrets(text: String): Boolean {
    val url = ServerAddress.parse(text)?.url ?: return false
    return !url.isHttps && (url.username.isNotEmpty() || headers().isNotEmpty())
  }

  override suspend fun find(text: String): FindResult {
    val address = ServerAddress.parse(text) ?: return FindResult.Failed(FindResult.Reason.InvalidAddress)
    redactor.remember(address.url.host)
    return when (val found = discovery.resolve(address)) {
      is Discovered.Found -> {
        redactor.remember(found.endpoint.host)
        val server = FoundServer("${found.endpoint}", found.endpoint.forDisplay(), !found.endpoint.isHttps, ServerFacts())
        FindResult.Found(refresh(server))
      }
      is Discovered.Redirects -> {
        redactor.remember(found.to.host)
        val origin = found.to.newBuilder().username("").password("").encodedPath("/").query(null).fragment(null).build()
        FindResult.Redirects(address.url.forDisplay(), origin.forDisplay())
      }
      Discovered.Unreachable -> FindResult.Failed(FindResult.Reason.Unreachable)
      Discovered.Handshake -> FindResult.Failed(FindResult.Reason.Handshake)
      Discovered.NotAServer -> FindResult.Failed(FindResult.Reason.NotAServer)
    }
  }

  override suspend fun refresh(server: FoundServer) = server.with(server.facts.updatedBy(ServerFacts.load(transport(server))))

  override suspend fun findDemo() = find(demoServer)

  override suspend fun withPassword(server: FoundServer, email: String, password: String): SignInResult = attempt {
    val answer: Login = call(server, "auth", "login", body = ApiCaller.json.encodeToString(Credentials(email, password)))
    redactor.remember(answer.accessToken)
    if (answer.shouldChangePassword && !answer.isAdmin && server.facts.features?.passwordLogin != false) {
      SignInResult.MustChangePassword(PendingPassword(server, answer.accessToken, answer.name.orEmpty()))
    } else {
      complete(server, answer)
    }
  }

  override suspend fun withDemo(server: FoundServer): SignInResult = attempt { complete(server, call(server, "auth", "demo-login")) }

  override suspend fun startOAuth(server: FoundServer): OAuthStart {
    val state = randomText(24)
    val verifier = randomText(42)
    val challenge = base64(MessageDigest.getInstance("SHA-256").digest(verifier.encodeToByteArray()))
    return try {
      val answer: Authorize =
        call(server, "oauth", "authorize", body = ApiCaller.json.encodeToString(AuthorizeRequest(SignIn.CALLBACK, state, challenge)))
      // It is opened in a browser, so it must be a page and not a command to another app.
      if (answer.url.toHttpUrlOrNull() == null) return OAuthStart.Disabled
      listOf(state, verifier, challenge).forEach(redactor::remember)
      OAuthStart.Ready(OAuthRequest(answer.url, state, verifier))
    } catch (e: AppException) {
      if (e.error is AppError.Validation) OAuthStart.Disabled else OAuthStart.Failed(e.error)
    }
  }

  override suspend fun finishOAuth(server: FoundServer, request: OAuthRequest, callback: String): SignInResult = attempt {
    val url = normalizeCallback(callback)
    val answer = if (url.startsWith("${SignIn.CALLBACK}?")) queryOf(url) else emptyMap()
    when {
      // Not the answer to this request, whoever sent it.
      answer["state"] != request.state -> SignInResult.Failed(AppError.Validation(null))
      answer["error"] == "access_denied" -> SignInResult.Cancelled
      "error" in answer -> SignInResult.Failed(AppError.Validation(answer["error_description"] ?: answer["error"]))
      else -> {
        answer["code"]?.let(redactor::remember)
        val body = ApiCaller.json.encodeToString(Callback(url, request.state, request.verifier))
        complete(server, call(server, "oauth", "callback", body = body))
      }
    }
  }

  override suspend fun changePassword(pending: PendingPassword, current: String, new: String): AppError? = try {
    val transport = transport(pending.server, pending.token)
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
      transport.execute(ApiRequest("PUT", listOf("users", "me"), body = ApiCaller.json.encodeToString(OwnPassword(password))))
    } catch (_: AppException) {
      // The password is changed; at worst it is asked for once more.
    }
  }

  override suspend fun forget(pending: PendingPassword) = logOut(pending.server.endpoint, pending.token)

  override suspend fun signOut() {
    val told = sessions.secret?.let { scope.launch { logOut(it.endpoint, it.token) } }
    sessions.signOut()
    told?.join()
  }

  private suspend fun complete(server: FoundServer, login: Login): SignInResult {
    redactor.remember(login.accessToken)
    try {
      val text = transport(server, login.accessToken).execute(ApiRequest("GET", listOf("users", "me")))
      val me: Me = decode(text)
      val id = RemoteId.parse(me.id)
      if (id == null || !me.id.equals(login.userId, ignoreCase = true)) throw AppException(AppError.Bug(IllegalStateException("another user")))
      // Where the network is told from now on: here this address is this account's server.
      val verifiedOn = network.fingerprint().orEmpty()
      val user = SignedInUser(me.name, me.email, me.isAdmin)
      sessions.signIn(store.accountOf(id), SessionSecret(server.endpoint, login.accessToken, user, verifiedOn))
    } catch (e: Exception) {
      scope.launch { logOut(server.endpoint, login.accessToken) }
      throw e
    }
    try {
      settings.update { it.copy(lastServer = server.address) }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      // It only saves typing the address next time.
    }
    return SignInResult.SignedIn
  }

  /** Best effort. The session ends here whatever the server says. */
  private suspend fun logOut(endpoint: String, token: String) {
    withTimeoutOrNull(LOGOUT_TIMEOUT) {
      try {
        transport(endpoint, token).execute(ApiRequest("POST", listOf("auth", "logout")))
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

  private fun headers(): List<CustomHeader> = settings.state.value.headers

  private fun transport(server: FoundServer, token: String? = null) = transport(server.endpoint, token)

  private fun transport(endpoint: String, token: String?): HttpTransport {
    val url = endpoint.toHttpUrl()
    return HttpTransport(client, { url }, { tag(RequestScope::class.java, RequestScope(url, headers(), token)) }) { !network.isConnected() }
  }

  private suspend inline fun <reified T> call(server: FoundServer, vararg path: String, body: String? = null): T =
    decode(transport(server).execute(ApiRequest("POST", path.toList(), body = body)))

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
    const val LOGOUT_TIMEOUT = 7_000L

    private val callback = Regex("^(?!https?:)([a-z][a-z0-9+.-]*):/{1,3}oauth-callback(?=[?#]|$)", RegexOption.IGNORE_CASE)

    /** Providers keep any number of slashes; the server wants three. */
    fun normalizeCallback(url: String): String {
      val match = callback.find(url) ?: return url
      return match.groupValues[1] + ":///oauth-callback" + url.substring(match.range.last + 1)
    }

    private fun queryOf(url: String): Map<String, String> {
      val query = url.substringAfter('?').substringBefore('#')
      val parsed = "http://x/?$query".toHttpUrlOrNull() ?: return emptyMap()
      return parsed.queryParameterNames.associateWith { parsed.queryParameter(it).orEmpty() }
    }
  }
}
