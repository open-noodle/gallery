package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.LogLevel
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.Duration
import javax.net.ssl.SSLException

sealed interface Discovered {
  /** [endpoint] ends in `/api` and answered a ping. */
  data class Found(val endpoint: HttpUrl) : Discovered

  /** The address sends elsewhere, where nothing but a bare ping went. The user decides. */
  data class Elsewhere(val to: HttpUrl) : Discovered

  data object Unreachable : Discovered

  /** TLS failed: an unknown authority, a wrong name, or a certificate the server wants and did not get. */
  data object Handshake : Discovered

  /** Something answers, but not a Gallery or Immich server. */
  data object NotAServer : Discovered
}

/**
 * Finds the API of a typed address: `/.well-known/immich` if it is there, else `/api`. Follows no redirect, except from
 * http to https at the same address. Another server, named by a redirect or a well-known file, is reported for the user to
 * confirm, never one without https in place of one with it. Touches nothing the signed-in session uses.
 */
class Discovery(
  base: OkHttpClient,
  private val cookies: ProxyCookies? = null,
  waits: ServerWaits = ServerWaits(),
  /** What each question cost and what came back. Null keeps the search silent; see [Trace]. */
  private val trace: Trace? = null,
  private val headers: (HttpUrl) -> List<CustomHeader>,
) {
  private val client = base.newBuilder().callTimeout(Duration.ofMillis(waits.discovery)).build()

  /**
   * Typed without a scheme, an address that https cannot reach, or whose handshake fails, is tried over plain http: what
   * answers there is found as plain http, and the sign-in form warns before anything secret goes to it.
   */
  suspend fun resolve(address: ServerAddress): Discovered {
    val began = System.nanoTime()
    val found = search(address.url)
    val plain = address.withoutTls ?: return found.also { traced(began, address, it, "https") }
    if (found != Discovered.Handshake && found != Discovered.Unreachable) return found.also { traced(began, address, it, "https") }
    val there = search(plain)
    // Two questions, and which of them found the server is the whole of what #1456 could not tell.
    traced(began, address, there, "http after $found")
    return if (there is Discovered.Found || there is Discovered.Elsewhere) there else found
  }

  private fun traced(began: Long, address: ServerAddress, found: Discovered, after: String) {
    trace?.accept("resolve ${address.url.inAscii()} -> $found after ${(System.nanoTime() - began) / 1_000_000} ms ($after)")
  }

  private suspend fun search(url: HttpUrl): Discovered {
    val first = find(url)
    return if (first is Moved) find(url.upgraded()).settled() else first.settled()
  }

  private object Moved

  private fun Any.settled(): Discovered = when (val found = this as? Discovered) {
    null -> Discovered.NotAServer
    // Longer than any address, and it is shown and kept.
    is Discovered.Found -> found.takeIf { "${it.endpoint}".length <= LONGEST } ?: Discovered.NotAServer
    is Discovered.Elsewhere -> found.takeIf { "${it.to}".length <= LONGEST } ?: Discovered.NotAServer
    else -> found
  }

  /** A [Discovered], or [Moved] to https. */
  private suspend fun find(base: HttpUrl): Any = try {
    val known = wellKnown(base)
    val answer = get(known, base)
    when {
      answer.redirect != null && known.isUpgradedBy(answer.redirect) -> Moved
      answer.redirect != null -> elsewhere(base, answer.redirect)
      else -> {
        val endpoint = endpointIn(answer, base) ?: apiOf(base)
        when {
          endpoint.sameOrigin(base) -> ping(endpoint, base)
          base.isSecuredBy(endpoint) -> ping(endpoint, endpoint)
          else -> named(endpoint, base)
        }
      }
    }
  } catch (e: IOException) {
    // The exception is the only thing that says why a question failed, and `Discovered` is four words. Without this a
    // report reads `SocketException: Socket closed`, which is what the platform's socket layer leaves when our own
    // deadline cancels the call: it names neither the deadline nor the address it was spent on (#1456).
    val verdict = if (e is TooLarge) Discovered.NotAServer else if (e.isTlsFailure()) Discovered.Handshake else Discovered.Unreachable
    trace?.accept("$base failed: ${e.causes()}")
    verdict
  }

  private fun elsewhere(base: HttpUrl, to: HttpUrl): Discovered =
    if (base.isHttps && !to.isHttps) Discovered.NotAServer else Discovered.Elsewhere(to)

  /** The well-known file names another server: it has to be one, and is told nothing. */
  private suspend fun named(endpoint: HttpUrl, base: HttpUrl): Discovered = when {
    base.isHttps && !endpoint.isHttps -> ping(apiOf(base), base)
    pings(bare(pingOf(endpoint))) -> Discovered.Elsewhere(endpoint)
    else -> Discovered.NotAServer
  }

  /** One address of a host may refuse where another fails the handshake; OkHttp reports either and keeps the other with it. */
  private fun Throwable.isTlsFailure(): Boolean =
    this is SSLException || suppressed.any { it.isTlsFailure() } || cause?.isTlsFailure() == true

  private suspend fun ping(endpoint: HttpUrl, base: HttpUrl): Discovered {
    val answer = get(pingOf(endpoint), base)
    return when {
      answer.redirect != null -> elsewhere(base, answer.redirect)
      answer.code in 502..504 -> Discovered.Unreachable
      pings(answer) -> Discovered.Found(endpoint)
      else -> Discovered.NotAServer
    }
  }

  private fun pings(answer: Answer) = answer.code == 200 && answer.json?.text("res") == "pong"

  private fun pingOf(endpoint: HttpUrl) = endpoint.newBuilder().addPathSegment("server").addPathSegment("ping").build()

  private fun endpointIn(answer: Answer, base: HttpUrl): HttpUrl? {
    if (answer.code != 200) return null
    val endpoint = (answer.json?.get("api") as? JsonObject)?.text("endpoint")?.trim().orEmpty()
    if (endpoint.isEmpty()) return null
    if (endpoint.startsWith("/")) return apiOf(base.newBuilder().encodedPath(base.encodedPath.trimEnd('/') + endpoint).build())
    val url = (if ("://" in endpoint) endpoint else "https://$endpoint").toHttpUrlOrNull()?.newBuilder()?.username("")?.password("")
      ?.query(null)?.fragment(null)?.build() ?: return null
    // A proxy's password belongs to the server it was typed for.
    return apiOf(if (url.sameOrigin(base)) url.newBuilder().username(base.username).password(base.password).build() else url)
  }

  private fun apiOf(url: HttpUrl): HttpUrl {
    val path = url.encodedPath.trimEnd('/')
    return url.newBuilder().encodedPath(if (path.endsWith("/api")) path else "$path/api").build()
  }

  private fun wellKnown(base: HttpUrl): HttpUrl = base.newBuilder().addPathSegments(".well-known/immich").build()

  /** The user's headers, user name and password go to [base], the address they typed, and nowhere else. */
  private suspend fun get(url: HttpUrl, base: HttpUrl): Answer {
    if (!url.sameOrigin(base)) return bare(url)
    return call(url, RequestScope(base, headers(base), cookies = cookies?.current()))
  }

  private suspend fun bare(url: HttpUrl): Answer = call(url, null)

  private suspend fun call(url: HttpUrl, scope: RequestScope?): Answer {
    val clean = url.newBuilder().username("").password("").build()
    return client.newCall(Request.Builder().url(clean).header("Accept", "application/json").tag(RequestScope::class.java, scope).build()).answer()
  }

  internal companion object {
    const val LIMIT = 5_000L
    private const val LONGEST = 2_000
  }
}

/**
 * Where a discovery says what it did. A search asks up to three questions and returns one of four words, so a report of
 * "unreachable after 5 s" says nothing about which question, on which address, or why it failed; that is what #1456 ran
 * out of. Every line goes through the [Redactor], so a host, a port and a token never reach the file.
 */
fun interface Trace {
  fun accept(line: String)

  companion object {
    /** To [FileLog] at [LogLevel.Info], under the tag a reader can find the http lines with. */
    fun to(log: FileLog): Trace = Trace { log.write(LogLevel.Info, "discover", it) }
  }
}
