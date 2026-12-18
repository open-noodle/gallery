package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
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
  private val headers: (HttpUrl) -> List<CustomHeader>,
) {
  private val client = base.newBuilder().callTimeout(Duration.ofMillis(waits.discovery)).build()

  /**
   * Typed without a scheme, an address that https cannot reach, or whose handshake fails, is tried over plain http: what
   * answers there is found as plain http, and the sign-in form warns before anything secret goes to it.
   */
  suspend fun resolve(address: ServerAddress): Discovered {
    val found = search(address.url)
    val plain = address.withoutTls ?: return found
    if (found != Discovered.Handshake && found != Discovered.Unreachable) return found
    val there = search(plain)
    return if (there is Discovered.Found || there is Discovered.Elsewhere) there else found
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
    if (e is TooLarge) Discovered.NotAServer else if (e.isTlsFailure()) Discovered.Handshake else Discovered.Unreachable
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
