package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/** What the device knows about its network. */
interface NetworkState {
  /** Emits when the network the app uses comes, goes or becomes another one. */
  val changes: Flow<Unit>

  fun isConnected(): Boolean

  /** The same on every visit to the same network, as far as that can be told; null without one. */
  fun fingerprint(): String?
}

/** The request was not sent, or its answer was not the server's. */
class ServerUnavailable(val error: AppError, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * The session's server. [client] is for everything that talks to it: JSON calls through [transport], and images, video,
 * uploads, the sync stream and the socket with requests from [request]. Such a request names no host; here it gets the
 * current address, credentials and certificate, and
 *
 * - belongs to one session: a request of an older one is not sent;
 * - is not sent to an address that has not answered `GET /users/me` as this account. Over https that holds for good, over
 *   plain http only on the network it was seen on, where another machine may have the same address;
 * - fails at once while the server is known not to answer ([Reachability]);
 * - never takes a web page, or an answer from another host, for the server's;
 * - ends the session on a 401, once `GET /users/me` says the same and the address is this account's server.
 */
class ServerConnection(
  private val scope: CoroutineScope,
  private val sessions: SessionManager,
  base: OkHttpClient,
  private val headers: () -> List<CustomHeader>,
  private val network: NetworkState,
  foreground: StateFlow<Boolean>,
  private val log: FileLog,
  now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val plain = base.newBuilder().followRedirects(false).callTimeout(Duration.ofMillis(Reachability.PROBE_TIMEOUT)).build()
  private val uploads = AtomicInteger()
  private val reachability = Reachability(scope, foreground, now, busy = { uploads.get() > 0 }) { probe() }
  private val notThisServer = MutableStateFlow(false)
  private val connected = MutableStateFlow(network.isConnected())

  /** What [reachability] is about. */
  @Volatile private var knownFor: String? = null

  /** The address and network that were just found to be this account's, before the store has it. */
  @Volatile private var seen: Pair<String, String>? = null
  private val identifying = Any()
  private val confirming = Any()
  private var confirmed: Session? = null

  val client: OkHttpClient = base.newBuilder().addInterceptor(Gate()).build()

  val transport = HttpTransport(client, { PLACEHOLDER }) { !network.isConnected() }

  /** Null while nobody is signed in. */
  val link: StateFlow<ServerLink?> = combine(sessions.state, reachability.state, notThisServer, connected) { _, state, other, connected ->
    sessions.active?.let {
      ServerLink(it.secret.endpoint.toHttpUrl().forDisplay(), state, offline = !connected, notThisServer = other)
    }
  }.stateIn(scope, SharingStarted.Eagerly, null)

  init {
    scope.launch {
      network.changes.collect {
        connected.value = network.isConnected()
        reachability.networkChanged()
      }
    }
    scope.launch {
      sessions.state.collect {
        current()
        if (foreground.value) reachability.check()
      }
    }
    // A session may have been ended on the server while no screen was up; nothing else may ask for a while.
    scope.launch {
      combine(foreground, reachability.state) { up, state -> up && state == ServerState.Reachable }
        .distinctUntilChanged()
        .collect { if (it) current()?.let(::confirm) }
    }
  }

  /** JSON calls of [session] only. */
  fun transport(session: Session) = HttpTransport(client, { PLACEHOLDER }, { tag(Session::class.java, session) }) { !network.isConnected() }

  /** A request of [session] to [path] under `/api`, for [client]. */
  fun request(session: Session, path: List<String>, query: List<Pair<String, String>> = emptyList()): Request.Builder {
    val url = PLACEHOLDER.newBuilder()
    path.forEach { url.addPathSegment(it) }
    query.forEach { (name, value) -> url.addQueryParameter(name, value) }
    return Request.Builder().url(url.build()).tag(Session::class.java, session)
  }

  /** Asks the server now, for work that runs without a screen. */
  suspend fun check(): Boolean = reachability.check()

  /**
   * Moves [session] to [endpoint], the address up to and including `/api`, if this account's server answers there. Until
   * then, and otherwise, everything keeps using the old address.
   */
  suspend fun use(session: Session, endpoint: HttpUrl): Boolean {
    val active = sessions.active?.takeIf { it.session == session } ?: return false
    val where = place()
    if (identify(active, endpoint) != Identity.Same) return false
    return sessions.update(session) { it.copy(endpoint = endpoint.toString(), verifiedOn = where) }
  }

  private fun current(): SessionManager.Current? {
    val active = sessions.active
    val key = active?.let { "${it.session.generation} ${it.secret.endpoint}" }
    if (key != knownFor) {
      knownFor = key
      notThisServer.value = false
      reachability.forget()
    }
    return active
  }

  private fun unavailable(why: String, cause: Throwable? = null) =
    ServerUnavailable(if (network.isConnected()) AppError.Unreachable else AppError.Offline, why, cause)

  private inner class Gate : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      if (request.url.host != PLACEHOLDER.host) return chain.proceed(request)
      val active = current() ?: throw ServerUnavailable(AppError.Unauthorized, "signed out")
      val owner = request.tag(Session::class.java)
      if (owner != null && owner != active.session) throw ServerUnavailable(AppError.Unauthorized, "the session is over")
      if (!reachability.mayTry()) throw unavailable("the server did not answer a moment ago")
      requireIdentity(active)

      val endpoint = active.secret.endpoint.toHttpUrl()
      val url = rebase(request.url, endpoint)
      val scoped = request.newBuilder().url(url)
        .tag(RequestScope::class.java, scopeOf(active, endpoint))
        .tag(HttpTransport.Asked::class.java, HttpTransport.Asked(url).takeIf { request.tag(HttpTransport.Asked::class.java) != null })
        .build()
      // Sockets skip network interceptors.
      val sent = if (request.header("Upgrade") == null) scoped else scoped.tag(RequestScope::class.java)!!.apply(scoped)
      val response = proceed(chain, sent)
      if (response.code in 502..504 || response.isPage()) {
        reachability.failed()
        if (response.isPage()) {
          response.close()
          throw unavailable("a page where data belongs")
        }
        return response
      }
      reachability.answered()
      if (response.code == 401) confirm(active)
      return response
    }

    private fun proceed(chain: Interceptor.Chain, request: Request): Response {
      val upload = (request.body?.contentLength() ?: 0L).let { it < 0 || it > SMALL_BODY }
      if (upload) return upload(chain, request)
      var gaveUp = false
      val watch = reachability.watch {
        gaveUp = true
        chain.call().cancel()
      }
      return try {
        chain.proceed(request)
      } catch (e: IOException) {
        if (chain.call().isCanceled() && !gaveUp) throw e
        reachability.failed()
        throw unavailable("no answer", e)
      } finally {
        watch.cancel()
      }
    }
  }

  private fun upload(chain: Interceptor.Chain, request: Request): Response {
    uploads.incrementAndGet()
    return try {
      chain.proceed(request)
    } catch (e: IOException) {
      if (chain.call().isCanceled()) throw e
      reachability.failed()
      throw unavailable("no answer", e)
    } finally {
      uploads.decrementAndGet()
    }
  }

  private fun scopeOf(active: SessionManager.Current, endpoint: HttpUrl) = RequestScope(endpoint, headers(), active.secret.token)

  private fun place(): String = network.fingerprint().orEmpty()

  /** This address is known to be this account's server, here and now. */
  private fun isVerified(active: SessionManager.Current): Boolean {
    val endpoint = active.secret.endpoint
    val place = place()
    if (seen == "${active.session.generation} $endpoint" to place) return true
    val verifiedOn = active.secret.verifiedOn ?: return false
    val url = endpoint.toHttpUrl()
    return url.isHttps || url.isLoopback || verifiedOn == place
  }

  private fun requireIdentity(active: SessionManager.Current) {
    if (isVerified(active)) return
    synchronized(identifying) {
      if (isVerified(active)) return
      val place = place()
      val answer = try {
        identity(active, whoAmI(active, active.secret.endpoint.toHttpUrl()).answerBlocking())
      } catch (_: IOException) {
        Identity.Unknown
      }
      verified(active, answer, place)
      when (answer) {
        Identity.Same -> return
        Identity.Unknown -> throw unavailable("no answer")
        Identity.Other, Identity.Unauthorized -> {
          reachability.failed()
          throw unavailable("not this account's server")
        }
      }
    }
  }

  private suspend fun verify(active: SessionManager.Current): Identity {
    val place = place()
    return identify(active, active.secret.endpoint.toHttpUrl()).also { verified(active, it, place) }
  }

  private fun verified(active: SessionManager.Current, answer: Identity, place: String) {
    val endpoint = active.secret.endpoint
    notThisServer.value = answer == Identity.Other || answer == Identity.Unauthorized
    if (answer == Identity.Same) {
      seen = "${active.session.generation} $endpoint" to place
      scope.launch {
        sessions.update(active.session) { if (it.endpoint == endpoint) it.copy(verifiedOn = place) else it }
      }
    } else {
      log.write(LogLevel.Warning, "session", "the server's identity: $answer")
    }
  }

  private enum class Identity { Same, Other, Unauthorized, Unknown }

  private fun whoAmI(active: SessionManager.Current, endpoint: HttpUrl) = ask(endpoint, scopeOf(active, endpoint), "users", "me")

  private suspend fun identify(active: SessionManager.Current, endpoint: HttpUrl): Identity = try {
    identity(active, whoAmI(active, endpoint).answer())
  } catch (_: IOException) {
    Identity.Unknown
  }

  private fun identity(active: SessionManager.Current, answer: Answer): Identity {
    val id = answer.json?.text("id")
    return when {
      answer.code == 200 && id != null -> if (id.equals("${active.session.account.userId}", ignoreCase = true)) Identity.Same else Identity.Other
      // A proxy's 401 has no message in the server's form.
      answer.code == 401 && answer.json?.text("message") != null -> Identity.Unauthorized
      else -> Identity.Unknown
    }
  }

  private fun confirm(active: SessionManager.Current) {
    synchronized(confirming) {
      if (confirmed == active.session) return
      confirmed = active.session
    }
    scope.launch {
      try {
        val place = place()
        if (isVerified(active) && identify(active, active.secret.endpoint.toHttpUrl()) == Identity.Unauthorized && place == place()) {
          log.write(LogLevel.Warning, "session", "the server ended the session")
          sessions.onUnauthorized(active.session, fromVerifiedServer = true)
        }
      } finally {
        synchronized(confirming) { if (confirmed == active.session) confirmed = null }
      }
    }
  }

  private suspend fun probe(): Boolean? {
    val active = current() ?: return null
    val endpoint = active.secret.endpoint.toHttpUrl()
    val call = ask(endpoint, RequestScope(endpoint, headers()), "server", "ping")
    val answer = call.answer()
    if (answer.redirect?.let(call.request().url::isUpgradedBy) == true) return use(active.session, endpoint.upgraded())
    return answer.code == 200 && answer.json?.text("res") == "pong" && (isVerified(active) || verify(active) == Identity.Same)
  }

  private fun ask(endpoint: HttpUrl, scope: RequestScope, vararg path: String): Call {
    val url = endpoint.newBuilder().apply { path.forEach { addPathSegment(it) } }.build()
    return plain.newCall(Request.Builder().url(url).header("Accept", "application/json").tag(RequestScope::class.java, scope).build())
  }

  companion object {
    private const val SMALL_BODY = 64 * 1024L
    private val PLACEHOLDER = "http://server.invalid/api".toHttpUrl()

    internal fun rebase(url: HttpUrl, endpoint: HttpUrl): HttpUrl {
      val rest = url.encodedPath.removePrefix(PLACEHOLDER.encodedPath)
      return endpoint.newBuilder().encodedPath(endpoint.encodedPath.trimEnd('/') + rest).encodedQuery(url.encodedQuery).build()
    }

    private fun Response.isPage() = with(HttpTransport) { isForeign() }
  }
}
