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

  /** The address sends elsewhere. Nothing was sent there; the user decides. */
  data class Redirects(val to: HttpUrl) : Discovered

  data object Unreachable : Discovered

  /** TLS failed: an unknown authority, a wrong name, or a certificate the server wants and did not get. */
  data object Handshake : Discovered

  /** Something answers, but not a Gallery or Immich server. */
  data object NotAServer : Discovered
}

/**
 * Finds the API of a typed address: `/.well-known/immich` if it is there, else `/api`. Follows no redirect, except from
 * http to https at the same address. Touches nothing the signed-in session uses.
 */
class Discovery(base: OkHttpClient, private val headers: () -> List<CustomHeader>) {
  private val client = base.newBuilder().followRedirects(false).callTimeout(Duration.ofSeconds(5)).build()

  suspend fun resolve(address: ServerAddress): Discovered {
    val first = find(address.url)
    return if (first is Discovered.Redirects && wellKnown(address.url).isUpgradedBy(first.to)) find(address.url.upgraded()) else first
  }

  private suspend fun find(base: HttpUrl): Discovered = try {
    val answer = get(wellKnown(base), base)
    answer.redirect?.let { Discovered.Redirects(it) } ?: ping(endpointIn(answer, base) ?: apiOf(base), base)
  } catch (e: IOException) {
    if (e.isTlsFailure()) Discovered.Handshake else Discovered.Unreachable
  }

  /** One address of a host may refuse where another fails the handshake; OkHttp reports either and keeps the other with it. */
  private fun Throwable.isTlsFailure(): Boolean =
    this is SSLException || suppressed.any { it.isTlsFailure() } || cause?.isTlsFailure() == true

  private suspend fun ping(endpoint: HttpUrl, base: HttpUrl): Discovered {
    val answer = get(endpoint.newBuilder().addPathSegment("server").addPathSegment("ping").build(), base)
    return when {
      answer.redirect != null -> Discovered.Redirects(answer.redirect)
      answer.code in 502..504 -> Discovered.Unreachable
      answer.code == 200 && answer.json?.text("res") == "pong" -> Discovered.Found(endpoint)
      else -> Discovered.NotAServer
    }
  }

  private fun endpointIn(answer: Answer, base: HttpUrl): HttpUrl? {
    if (answer.code != 200) return null
    val endpoint = (answer.json?.get("api") as? JsonObject)?.text("endpoint")?.trim().orEmpty()
    if (endpoint.isEmpty()) return null
    if (endpoint.startsWith("/")) return apiOf(base.newBuilder().encodedPath(base.encodedPath.trimEnd('/') + endpoint).build())
    val url = (if ("://" in endpoint) endpoint else "https://$endpoint").toHttpUrlOrNull() ?: return null
    // A proxy's password belongs to the host it was typed for.
    return apiOf(if (url.host == base.host) url.newBuilder().username(base.username).password(base.password).build() else url)
  }

  private fun apiOf(url: HttpUrl): HttpUrl {
    val path = url.encodedPath.trimEnd('/')
    return url.newBuilder().encodedPath(if (path.endsWith("/api")) path else "$path/api").build()
  }

  private fun wellKnown(base: HttpUrl): HttpUrl = base.newBuilder().addPathSegments(".well-known/immich").build()

  /** The user's headers go where [base], the address they typed, points; its user name and password only to itself. */
  private suspend fun get(url: HttpUrl, base: HttpUrl): Answer {
    val scope = RequestScope(if (url.host == base.host) url.newBuilder().username(base.username).password(base.password).build() else url, headers())
    return client.newCall(Request.Builder().url(url).header("Accept", "application/json").tag(RequestScope::class.java, scope).build()).answer()
  }
}
