package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.api.ServerLink
import de.opennoodle.gallery.core.api.ServerState
import de.opennoodle.gallery.core.api.UnverifiedNetwork
import de.opennoodle.gallery.core.model.AccountKey
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The session's server. [client] is for everything that talks to it: JSON calls through [transport], and images, video,
 * uploads and the sync stream with requests from [request] and [media]. Such a request names no host; here it gets the
 * current address, credentials and certificate, and
 *
 * - belongs to one session: without one, or with an older one, it is not sent, not even if the session ends while it waits;
 * - is not sent to an address that has not answered `GET /users/me` as this account. Over https that holds for good; over
 *   plain http only on the network it was seen on, and a private address on a new network is not even asked before the
 *   user says yes ([approveNetwork]): another machine may have the same address there ([Places]);
 * - fails at once while the server is known not to answer ([Reachability]);
 * - follows no redirect. The server's own move to https is noticed by the probe. Media may be fetched from another host,
 *   which gets nothing of the session;
 * - never takes a web page for the server's answer, and is never stored by an HTTP cache, which would not know whose it is;
 * - ends the session on a 401, once `GET /users/me` says the same and the address is this account's server.
 */
class ServerConnection(
  private val scope: CoroutineScope,
  private val sessions: SessionManager,
  base: OkHttpClient,
  private val headers: (HttpUrl) -> List<CustomHeader>,
  private val network: NetworkState,
  private val foreground: StateFlow<Boolean>,
  private val log: FileLog,
  private val cookies: ProxyCookies? = null,
  /** Another address became one of the account's server; by its key of [Places.accountKey]. */
  private val onServer: suspend (AccountKey, String) -> Unit = { _, _ -> },
  now: () -> Long = { System.nanoTime() / 1_000_000 },
  waits: ServerWaits = ServerWaits(),
) {
  private val places = Places(network, base.dns)
  private val plain = base.newBuilder().socketFactory(places.sockets)
    .callTimeout(Duration.ofMillis(waits.probe)).build()

  /** Finds other addresses of the server. Its connections say which network they are of, and may be used again. */
  internal val discovery = Discovery(plain, cookies, waits, headers)
  private val uploads = AtomicInteger()
  private val reachability = Reachability(scope, foreground, now, busy = { uploads.get() > 0 }, waits, target = { reachabilityKey() }) { probe() }
  private val trouble = MutableStateFlow<Trouble?>(null)
  private val connected = MutableStateFlow(network.isConnected())

  /** What [reachability] is about. */
  @Volatile private var knownFor: String? = null

  /** Verified, and not yet in the store. */
  @Volatile private var seen: Set<String> = emptySet()
  private val identifying = Any()
  private val confirming = Any()
  private var confirmed: Session? = null

  private enum class Kind { NotThisServer, UnverifiedNetwork }

  /** [place] is where it was found. */
  private data class Trouble(val session: Session, val endpoint: String, val kind: Kind, val place: String?)

  val client: OkHttpClient = base.newBuilder().socketFactory(places.sockets).addInterceptor(Gate()).build()

  /** Counts the moves to another address, which none of the rest says. */
  private val moves = MutableStateFlow(0)

  /** Null while nobody is signed in. */
  val link: StateFlow<ServerLink?> = combine(sessions.state, reachability.state, trouble, connected, moves) { _, state, trouble, connected, _ ->
    sessions.active?.let { active ->
      val found = trouble?.takeIf { it.session == active.session && it.endpoint == active.secret.endpoint }
      ServerLink(
        active.secret.endpoint.toHttpUrl().forDisplay(), state, offline = !connected,
        notThisServer = found?.kind == Kind.NotThisServer,
        unverifiedNetwork = found?.takeIf { it.kind == Kind.UnverifiedNetwork }?.let { UnverifiedNetwork(it.place.orEmpty()) },
      )
    }
  }.stateIn(scope, SharingStarted.Eagerly, null)

  init {
    scope.launch {
      network.changes.collect {
        connected.value = network.isConnected()
        // A connection of the old network is not used on the new one.
        client.connectionPool.evictAll()
        trouble.value = null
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

  /** JSON calls of [session]. */
  fun transport(session: Session) = HttpTransport(client, { PLACEHOLDER }, { tag(Session::class.java, session) }) { !network.isConnected() }

  /** A request of [session] to [path] under `/api`, for [client]. */
  fun request(session: Session, path: List<String>, query: List<Pair<String, String>> = emptyList()): Request.Builder {
    val url = PLACEHOLDER.newBuilder()
    path.forEach { url.addPathSegment(it) }
    query.forEach { (name, value) -> url.addQueryParameter(name, value) }
    return Request.Builder().url(url.build()).tag(Session::class.java, session)
  }

  /** The same for an image or a video, which the server may keep elsewhere. */
  fun media(session: Session, path: List<String>, query: List<Pair<String, String>> = emptyList()): Request.Builder =
    request(session, path, query).tag(Media::class.java, Media)

  /** A small picture that is kept outside the image pipeline. Larger ones than [limit] are refused. [patience] is for one the server makes first. */
  suspend fun picture(
    session: Session, path: List<String>, query: List<Pair<String, String>>, limit: Int, patience: Duration? = null,
  ): ByteArray = failing({ !network.isConnected() }) {
    (if (patience == null) client else client.newBuilder().readTimeout(patience).build()).newCall(media(session, path, query).build()).read {
      when {
        code !in 200..299 -> throw ServerUnavailable(if (isElsewhere) AppError.Unreachable else HttpTransport.errorFor(code, ""), "no picture")
        isPage() -> throw ServerUnavailable(AppError.Unreachable, "not a picture")
        else -> bytes(limit.toLong()).readByteArray()
      }
    }
  }

  /** The only way to open a socket: it needs the credentials on its handshake and has no network interceptors to guard them. */
  fun openSocket(session: Session, path: List<String>, query: List<Pair<String, String>>, listener: WebSocketListener): WebSocket {
    val pin = Places.Pin()
    val pinned = client.newBuilder().socketFactory(places.pinned(pin)).connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()
    return pinned.newWebSocket(request(session, path, query).tag(Places.Pin::class.java, pin).build(), pin.unread.listener(listener))
  }

  /** The server is on the local network, which Android asks permission for. False while nobody is signed in. */
  suspend fun isLocal(): Boolean = sessions.active?.secret?.endpoint?.toHttpUrl()?.let { url -> runInterruptible(Dispatchers.IO) { places.isLocal(url) } } ?: false

  /** Asks the server now, for work that runs without a screen. */
  suspend fun check(): Boolean = reachability.check()

  /** What came of asking an address. */
  enum class Asked { Yes, AnotherServer, NoAnswer }

  /**
   * The user, here and now, made [endpoint] another address of this account's server. It becomes one, for [use] too, only
   * if this account's server answers there.
   */
  suspend fun allow(session: Session, endpoint: HttpUrl): Asked {
    val active = sessions.active?.takeIf { it.session == session } ?: return Asked.NoAnswer
    val place = places.place()
    val entry = places.entry(endpoint, place) ?: return Asked.NoAnswer
    val answer = identify(active, endpoint, place, allowPrivate = true)
    if (answer != Identity.Same) return asked(answer)
    if (!isStill(endpoint, place)) return Asked.NoAnswer
    link(active.session.account, endpoint, place)
    val kept = sessions.update(session) { it.copy(origins = it.origins + endpoint.origin, verified = remembered(it.verified, entry)) }
    return if (kept) Asked.Yes else Asked.NoAnswer
  }

  private fun asked(answer: Identity) = if (answer == Identity.Unknown) Asked.NoAnswer else Asked.AnotherServer

  /** Whether an address can be moved to without the user. */
  enum class Standing {
    Usable,

    /** A private plain http address that was never verified on this network. */
    NewNetwork,

    /** Not one of the account's. */
    Unconfirmed,
  }

  suspend fun standing(session: Session, endpoint: HttpUrl): Standing {
    val active = sessions.active?.takeIf { it.session == session } ?: return Standing.Unconfirmed
    val secured = active.secret.endpoint.toHttpUrl().isSecuredBy(endpoint)
    if (!secured && endpoint.origin !in active.secret.origins) return Standing.Unconfirmed
    val verified = places.entry(endpoint, places.place()).let { it != null && it in active.secret.verified }
    val isPrivate = try {
      !verified && runInterruptible(Dispatchers.IO) { isPrivate(endpoint) }
    } catch (_: IOException) {
      // No such host from here; asking it says so.
      false
    }
    return if (isPrivate) Standing.NewNetwork else Standing.Usable
  }

  private fun isStill(endpoint: HttpUrl, place: String?) = places.isSafe(endpoint) || places.place() == place

  private suspend fun link(account: AccountKey, endpoint: HttpUrl, place: String?) {
    runInterruptible(Dispatchers.IO) { places.accountKey(endpoint, place) }?.let { onServer(account, it) }
  }

  /**
   * Moves [session] to [endpoint], the address up to and including `/api`, if it is one of the account's and this account's
   * server answers there. Until then, and otherwise, everything keeps using the old address. A private plain http address
   * is not asked on a network where it was never verified.
   */
  suspend fun use(session: Session, endpoint: HttpUrl): Boolean = move(session, endpoint) == Asked.Yes

  /** [use], with what came of it. */
  suspend fun move(session: Session, endpoint: HttpUrl): Asked {
    val active = sessions.active?.takeIf { it.session == session } ?: return Asked.NoAnswer
    val place = places.place()
    val secured = active.secret.endpoint.toHttpUrl().isSecuredBy(endpoint)
    if (!secured && endpoint.origin !in active.secret.origins) return Asked.NoAnswer
    val verified = places.entry(endpoint, place).let { it != null && it in active.secret.verified }
    val isPrivate = try {
      !verified && runInterruptible(Dispatchers.IO) { isPrivate(endpoint) }
    } catch (_: IOException) {
      return Asked.NoAnswer
    }
    if (isPrivate) return Asked.NoAnswer
    val answer = identify(active, endpoint, place, verified)
    if (answer != Identity.Same) return asked(answer)
    val entry = places.entry(endpoint, place) ?: return Asked.NoAnswer
    if (secured) link(active.session.account, endpoint, place)
    val moved = sessions.update(session) {
      it.copy(endpoint = endpoint.toString(), origins = it.origins + endpoint.origin, verified = remembered(it.verified, entry))
    }
    if (moved) moves.value++
    return if (moved) Asked.Yes else Asked.NoAnswer
  }

  /** The user says that the server is this account's on [shown], the network the question was about. True when it agrees. */
  suspend fun approveNetwork(session: Session, shown: UnverifiedNetwork): Boolean {
    val active = sessions.active?.takeIf { it.session == session } ?: return false
    val place = places.place()?.takeIf { it == shown.id }
    if (place == null) {
      // Another network, and another question.
      trouble.value = null
      reachability.networkChanged()
      return false
    }
    val answer = identify(active, active.secret.endpoint.toHttpUrl(), place, allowPrivate = true)
    verified(active, answer, place)
    reachability.check()
    return answer == Identity.Same
  }

  private fun reachabilityKey(active: SessionManager.Current? = sessions.active): String? =
    active?.let { "${it.session.generation} ${it.secret.endpoint}" }

  private fun current(): SessionManager.Current? {
    val active = sessions.active
    val key = reachabilityKey(active)
    if (key != knownFor) {
      knownFor = key
      seen = emptySet()
      reachability.forget()
    }
    return active
  }

  private object Media

  private object Elsewhere

  private inner class Gate : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      if (request.url.host != PLACEHOLDER.host) return chain.proceed(request)
      val active = current() ?: throw ServerUnavailable(AppError.Unauthorized, "signed out")
      if (request.tag(Session::class.java) != active.session) throw ServerUnavailable(AppError.Unauthorized, "the session is over")
      val isSocket = request.header("Upgrade") != null
      val pin = request.tag(Places.Pin::class.java)
      if (isSocket && pin == null) throw ServerUnavailable(AppError.Unauthorized, "not through openSocket")
      if (!reachability.mayTry()) throw places.unavailable("the server did not answer a moment ago")
      val endpoint = active.secret.endpoint.toHttpUrl()
      val place = if (places.isSafe(endpoint)) null else places.place()
      requireIdentity(active, place)
      if (sessions.active?.session != active.session) throw ServerUnavailable(AppError.Unauthorized, "the session is over")

      val url = rebase(request.url, endpoint)
      val scope = scopeOf(active, endpoint, place, isVerified(active, place))
      val scoped = request.newBuilder().url(url)
        .tag(RequestScope::class.java, scope)
        .tag(HttpTransport.Asked::class.java, HttpTransport.Asked(url).takeIf { request.tag(HttpTransport.Asked::class.java) != null })
        // A cache goes by the address alone and would hand one account's answer to another.
        .header("Cache-Control", "no-store")
        // What is packed can be any size when it is unpacked.
        .apply { if (isSocket) removeHeader(Unread.PACKING) }
        .build()
      if (isSocket) scope.guard.objection(url, null)?.let { throw it }
      pin?.where = Places.Pin.Where(url, place, isVerified(active, place))
      val response = proceed(chain, if (isSocket) scope.apply(scoped) else scoped)
      if (response.isRedirect && request.tag(Media::class.java) != null) return follow(chain, request, response, endpoint)
      if (response.code in 502..504 || response.isPage()) {
        reachability.failed()
        if (response.isPage()) {
          response.close()
          throw places.unavailable("a page where data belongs")
        }
        return response
      }
      reachability.answered()
      if (response.code == 401) confirm(active)
      return pin?.unread?.limit(response) ?: response
    }

    /**
     * Fetches from where the server keeps it, without anything of the session, and never less protected than the server or the
     * hop before. Whatever is said there is not the server's word about itself or the session.
     */
    private fun follow(chain: Interceptor.Chain, request: Request, first: Response, endpoint: HttpUrl): Response {
      var response = first
      var from = endpoint
      var hops = 0
      while (response.isRedirect && request.method == "GET") {
        val to = response.header("Location")?.let(response.request.url::resolve)
        if (to == null || (from.isHttps && !to.isHttps) || ++hops > MAX_HOPS) return response
        response.close()
        from = to
        val next = Request.Builder().url(to).header("Cache-Control", "no-store").tag(Elsewhere::class.java, Elsewhere)
        for (name in listOf("Accept", "Range", "If-Range")) request.header(name)?.let { next.header(name, it) }
        response = chain.proceed(next.build())
      }
      if (response.isPage()) {
        response.close()
        throw places.unavailable("a page where data belongs")
      }
      return response
    }

    private fun proceed(chain: Interceptor.Chain, request: Request): Response {
      val upload = (request.body?.contentLength() ?: 0L).let { it < 0 || it > SMALL_BODY }
      var gaveUp = false
      val watch = if (upload) null else reachability.watch {
        gaveUp = true
        chain.call().cancel()
      }
      if (upload) uploads.incrementAndGet()
      return try {
        chain.proceed(request)
      } catch (e: Refused) {
        throw e.unavailable
      } catch (e: RequestWithdrawn) {
        throw e
      } catch (e: IOException) {
        if (chain.call().isCanceled() && !gaveUp) throw e
        reachability.failed()
        throw places.unavailable("no answer", e)
      } finally {
        watch?.cancel()
        if (upload) uploads.decrementAndGet()
      }
    }
  }

  private fun scopeOf(active: SessionManager.Current, endpoint: HttpUrl, place: String?, allowPrivate: Boolean) = RequestScope(
    endpoint, headers(endpoint), active.secret.token, cookies?.current(),
    places.guard(place, allowPrivate) { sessions.active?.session == active.session },
  )

  /** This address is known to be this account's server, here and now. */
  private fun isVerified(active: SessionManager.Current, place: String?): Boolean {
    val entry = places.entry(active.secret.endpoint.toHttpUrl(), place) ?: return false
    return entry in active.secret.verified || "${active.session.generation} $entry" in seen
  }

  @Throws(IOException::class)
  private fun isPrivate(url: HttpUrl): Boolean = places.isPrivate(url)

  private fun requireIdentity(active: SessionManager.Current, place: String?) {
    if (isVerified(active, place)) return
    val endpoint = active.secret.endpoint.toHttpUrl()
    val isPrivate = try {
      isPrivate(endpoint)
    } catch (e: IOException) {
      reachability.failed()
      throw places.unavailable("no such host", e)
    }
    if (isPrivate) {
      report(active, Kind.UnverifiedNetwork, place)
      throw ServerUnavailable(AppError.UnverifiedNetwork, "a new network")
    }
    synchronized(identifying) {
      if (isVerified(active, place)) return
      val answer = try {
        identity(active, whoAmI(active, endpoint, place, allowPrivate = false).answerBlocking())
      } catch (_: IOException) {
        Identity.Unknown
      }
      verified(active, answer, place)
      if (answer == Identity.Same && isVerified(active, place)) return
      reachability.failed()
      throw places.unavailable(if (answer == Identity.Unknown) "no answer" else "not this account's server")
    }
  }

  private fun report(active: SessionManager.Current, kind: Kind?, place: String?) {
    // A late answer says nothing about the session, or the address, that came after.
    if (sessions.active?.session != active.session) return
    val next = kind?.let { Trouble(active.session, active.secret.endpoint, it, place) }
    // What it was found to be is more than not knowing it.
    if (next?.kind == Kind.UnverifiedNetwork && trouble.value == next.copy(kind = Kind.NotThisServer)) return
    trouble.value = next
  }

  private fun verified(active: SessionManager.Current, answer: Identity, place: String?) {
    val endpoint = active.secret.endpoint
    if (answer == Identity.Unknown) return
    if (answer != Identity.Same) {
      log.write(LogLevel.Warning, "session", "the server's identity: $answer")
      return report(active, Kind.NotThisServer, place)
    }
    val url = endpoint.toHttpUrl()
    // Over plain http the answer proves something about the network it came from, if it came from one.
    val entry = places.entry(url, place)?.takeIf { places.isSafe(url) || places.place() == place } ?: return
    if (sessions.active?.session != active.session) return
    seen = seen + "${active.session.generation} $entry"
    report(active, null, place)
    scope.launch {
      try {
        sessions.update(active.session) { if (it.endpoint == endpoint) it.copy(verified = remembered(it.verified, entry)) else it }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        log.write(LogLevel.Error, "session", "a verified address could not be kept", e)
      }
    }
  }

  private fun remembered(verified: Set<String>, entry: String): Set<String> = (verified - entry + entry).toList().takeLast(MAX_VERIFIED).toSet()

  private enum class Identity { Same, Other, Unauthorized, Unknown }

  private fun whoAmI(active: SessionManager.Current, endpoint: HttpUrl, place: String?, allowPrivate: Boolean) =
    ask(endpoint, scopeOf(active, endpoint, place, allowPrivate), "users", "me")

  private suspend fun identify(active: SessionManager.Current, endpoint: HttpUrl, place: String?, allowPrivate: Boolean): Identity = try {
    identity(active, whoAmI(active, endpoint, place, allowPrivate).answer())
  } catch (_: IOException) {
    Identity.Unknown
  }

  private fun identity(active: SessionManager.Current, answer: Answer): Identity {
    val id = answer.json?.text("id")
    return when {
      answer.code == 200 && id != null -> if (id.equals("${active.session.account.userId}", ignoreCase = true)) Identity.Same else Identity.Other
      answer.isServersRefusal -> Identity.Unauthorized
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
        val place = places.place()
        val endpoint = active.secret.endpoint.toHttpUrl()
        if (isVerified(active, place) && identify(active, endpoint, place, allowPrivate = true) == Identity.Unauthorized &&
          pings(active, endpoint, place) && place == places.place()
        ) {
          log.write(LogLevel.Warning, "session", "the server ended the session")
          sessions.onUnauthorized(active.session, fromVerifiedServer = true)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        log.write(LogLevel.Error, "session", "the session's end", e)
      } finally {
        synchronized(confirming) { if (confirmed == active.session) confirmed = null }
      }
    }
  }

  /** It is the token that is refused, and not everybody: a gateway that refuses the token refuses this too. */
  private suspend fun pings(active: SessionManager.Current, endpoint: HttpUrl, place: String?): Boolean = try {
    val scope = RequestScope(endpoint, headers(endpoint), null, cookies?.current(), places.guard(place, isVerified(active, place)))
    ask(endpoint, scope, "server", "ping").answer().let { it.code == 200 && it.json?.text("res") == "pong" }
  } catch (_: IOException) {
    false
  }

  private suspend fun probe(): Boolean? {
    val active = current() ?: return null
    val endpoint = active.secret.endpoint.toHttpUrl()
    val place = places.place()
    val verified = isVerified(active, place)
    val isPrivate = !verified && runInterruptible(Dispatchers.IO) { isPrivate(endpoint) }
    // Never the token. On an unverified private network nothing at all.
    val scope = if (isPrivate) null else RequestScope(endpoint, headers(endpoint), null, cookies?.current(), places.guard(place, verified))
    val call = ask(endpoint, scope, "server", "ping")
    val answer = call.answer()
    if (answer.redirect?.let(call.request().url::isUpgradedBy) == true) {
      log.write(LogLevel.Info, "session", "the server moves to https")
      return use(active.session, endpoint.upgraded())
    }
    if (answer.code != 200 || answer.json?.text("res") != "pong") return false
    if (verified) return true
    if (isPrivate) {
      report(active, Kind.UnverifiedNetwork, place)
      return true
    }
    val who = identify(active, endpoint, place, allowPrivate = false)
    verified(active, who, place)
    return who == Identity.Same
  }

  private fun ask(endpoint: HttpUrl, scope: RequestScope?, vararg path: String): Call {
    val url = endpoint.newBuilder().username("").password("").apply { path.forEach { addPathSegment(it) } }.build()
    return plain.newCall(Request.Builder().url(url).header("Accept", "application/json").tag(RequestScope::class.java, scope).build())
  }

  companion object {
    private const val SMALL_BODY = 64 * 1024L
    private const val MAX_HOPS = 5
    private const val MAX_VERIFIED = 50
    private val PLACEHOLDER = "http://server.invalid/api".toHttpUrl()

    internal fun rebase(url: HttpUrl, endpoint: HttpUrl): HttpUrl {
      val rest = url.encodedPath.removePrefix(PLACEHOLDER.encodedPath)
      return endpoint.newBuilder().username("").password("")
        .encodedPath(endpoint.encodedPath.trimEnd('/') + rest).encodedQuery(url.encodedQuery).build()
    }

    /** Of another host, which keeps what the server names. */
    internal val Response.isElsewhere get() = request.tag(Elsewhere::class.java) != null

    private fun Response.isPage() = with(HttpTransport) { isForeign() }
  }
}
