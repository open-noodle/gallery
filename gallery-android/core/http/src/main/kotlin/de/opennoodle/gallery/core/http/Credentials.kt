package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Connection
import okhttp3.Cookie
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory

/**
 * What one request may carry, and to which server. Set as the request's tag, so a token can neither change under a request
 * nor reach another origin. [guard] is asked when the connection is there and before anything is written to it.
 */
class RequestScope(
  val server: HttpUrl,
  val headers: List<CustomHeader> = emptyList(),
  val token: String? = null,
  /** The cookies of one time between two clearings; what arrives after it is dropped. */
  internal val cookies: ProxyCookies.Epoch? = null,
  internal val guard: Guard = Guard.None,
) {
  internal fun apply(request: Request): Request {
    val builder = request.newBuilder()
    for (header in headers) {
      // Checked when it is entered; one that cannot be sent would otherwise fail with its value in the message.
      if (!header.name.equals("Cookie", ignoreCase = true) && header.canBeSent) builder.header(header.name, header.value)
    }
    if (server.username.isNotEmpty()) builder.header("Authorization", Credentials.basic(server.username, server.password, Charsets.UTF_8))
    val all = listOfNotNull(
      cookies?.load(request.url)?.ifEmpty { null }?.joinToString("; ") { "${it.name}=${it.value}" },
      headers.firstOrNull { it.name.equals("Cookie", ignoreCase = true) && it.canBeSent }?.value,
      token?.takeIf(CookieText::isValue)?.let { "immich_access_token=$it; immich_auth_type=password; immich_is_authenticated=true" },
    )
    if (all.isNotEmpty()) builder.header("Cookie", all.joinToString("; "))
    return builder.build()
  }
}

/** A cookie's value (RFC 6265): nothing that ends it, begins another or reaches over the next. */
object CookieText {
  private val value = Regex("[!#-+\\--:<-\\[\\]-~]{1,4096}")
  private val name = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,256}")

  fun isValue(text: String) = value.matches(text)

  internal fun isName(text: String) = name.matches(text)
}

internal val CustomHeader.canBeSent: Boolean
  get() = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+").matches(name) && value.all { it in ' '..'~' || it == '\t' }

/** Whether a request may still go out, here and now. */
fun interface Guard {
  /** What speaks against it; null when nothing does. */
  fun objection(url: HttpUrl, connection: Connection?): IOException?

  companion object {
    val None = Guard { _, _ -> null }
  }
}

/** Refused at the last moment. Not retried on another connection. */
internal class Refused(val unavailable: ServerUnavailable) : ProtocolException(unavailable.message) {
  init {
    initCause(unavailable)
  }
}

/** Runs once per connection a request is sent on. */
internal object CredentialsInterceptor : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val scope = request.tag(RequestScope::class.java)
    if (scope == null || !scope.server.sameOrigin(request.url)) return chain.proceed(request)
    scope.guard.objection(request.url, chain.connection())?.let { throw it }
    val response = chain.proceed(scope.apply(request))
    // Not from a page where data belongs: nobody signs in to a portal here.
    if (!with(HttpTransport) { response.isForeign() }) scope.cookies?.save(request.url, Cookie.parseAll(request.url, response.headers))
    return response
  }
}

/** A failure or a redirect is never kept: the next request asks again. */
internal object NoStoredFailures : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    return if (response.isRedirect || response.code >= 400) response.newBuilder().header("Cache-Control", "no-store").build() else response
  }
}

/** Sockets that remember on which network they were opened. */
class PlacedSockets(private val place: () -> String?) : SocketFactory() {
  inner class Placed : Socket() {
    @Volatile var place: String? = null
      private set

    override fun connect(endpoint: SocketAddress?, timeout: Int) {
      val before = this@PlacedSockets.place()
      super.connect(endpoint, timeout)
      // Not known if it changed meanwhile.
      place = before?.takeIf { it == this@PlacedSockets.place() }
    }
  }

  override fun createSocket(): Socket = Placed()
  override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
  override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = throw UnsupportedOperationException()
  override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
  override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
    throw UnsupportedOperationException()
}

/**
 * Cookies of proxies in front of the server, kept across restarts until sign-out, and sent back to the origin that set
 * them. The server's own are left out: which token is sent is the session's decision ([RequestScope]).
 */
class ProxyCookies(
  private val storage: SealedFile<List<StoredCookie>>,
  private val now: () -> Long = System::currentTimeMillis,
  private val run: (() -> Unit) -> Unit = { it() },
) {
  @Serializable
  data class StoredCookie(
    val origin: String,
    val name: String,
    val value: String,
    val path: String,
    val expiresAt: Long,
    val secure: Boolean,
  ) {
    internal val isClean get() = CookieText.isName(name) && (value.isEmpty() || CookieText.isValue(value))

    override fun toString() = "StoredCookie($name)"
  }

  /** The cookies as they are until the next [clear]. */
  inner class Epoch internal constructor(private val number: Int) {
    internal fun load(url: HttpUrl): List<StoredCookie> = load(number, url)
    internal fun save(url: HttpUrl, cookies: List<Cookie>) = save(number, url, cookies)
  }

  private var number = 0
  private var loaded: MutableList<StoredCookie>? = null

  private val cookies: MutableList<StoredCookie>
    get() = loaded ?: storage.read().orEmpty().toMutableList().also { loaded = it }

  @Synchronized
  fun current() = Epoch(number)

  @Synchronized
  private fun load(epoch: Int, url: HttpUrl): List<StoredCookie> = if (epoch != number) emptyList() else cookies.filter {
    it.isClean && it.origin == url.origin && it.expiresAt > now() && (url.isHttps || !it.secure) && matches(url.encodedPath, it.path)
  }

  private fun matches(path: String, of: String) = path == of || (path.startsWith(of) && (of.endsWith("/") || path[of.length] == '/'))

  @Synchronized
  private fun save(epoch: Int, url: HttpUrl, received: List<Cookie>) {
    val foreign = received.filter { !it.name.startsWith("immich_", ignoreCase = true) && CookieText.isName(it.name) && (it.value.isEmpty() || CookieText.isValue(it.value)) }
    if (epoch != number || foreign.isEmpty()) return
    cookies.removeAll { old -> foreign.any { old.origin == url.origin && it.name == old.name && it.path == old.path } }
    cookies += foreign.filter { it.expiresAt > now() }.map { StoredCookie(url.origin, it.name, it.value, it.path, it.expiresAt, it.secure) }
    while (cookies.size > MAX) cookies.removeAt(0)
    // All of them go along with every request, and a server refuses headers that are too large.
    val here = cookies.filter { it.origin == url.origin }.toMutableList()
    while (here.size > MOST_OF_ONE || here.sumOf { it.name.length + it.value.length + 3 } > LARGEST_OF_ONE) cookies.remove(here.removeAt(0))
    write()
  }

  @Synchronized
  fun clear() {
    number++
    loaded = mutableListOf()
    write()
  }

  private fun write() {
    val content = cookies.toList()
    run {
      try {
        storage.write(content)
      } catch (_: Exception) {
        // They are asked for again after the next start.
      }
    }
  }

  companion object {
    private const val MAX = 100
    private const val MOST_OF_ONE = 20
    private const val LARGEST_OF_ONE = 8_000
    val serializer = ListSerializer(StoredCookie.serializer())
  }
}
