package de.opennoodle.gallery.core.http

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.IDN

/** A server address as a user types it. `https` when no scheme is given; the host in its ASCII form. */
data class ServerAddress(val url: HttpUrl) {
  companion object {
    fun parse(text: String): ServerAddress? {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return null
      val url = (if ("://" in trimmed) trimmed else "https://$trimmed").trimEnd('/').toHttpUrlOrNull() ?: return null
      return ServerAddress(url.newBuilder().query(null).fragment(null).build())
    }
  }
}

/** How an address is shown: the host in its own script, without user name, password and the `/api` every endpoint ends in. */
fun HttpUrl.forDisplay(): String {
  val host = IDN.toUnicode(host, IDN.ALLOW_UNASSIGNED).let { if (':' in it) "[$it]" else it }
  val port = if (port == HttpUrl.defaultPort(scheme)) "" else ":$port"
  val path = encodedPath.removeSuffix("/").removeSuffix("/api")
  return "$scheme://$host$port$path"
}

internal fun HttpUrl.sameOrigin(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port

/** [to] is this address over https, and nothing else. */
internal fun HttpUrl.isUpgradedBy(to: HttpUrl): Boolean {
  if (isHttps || !to.isHttps) return false
  val upgraded = newBuilder().scheme("https").username("").password("")
  if (port == 80) upgraded.port(443)
  return upgraded.build() == to
}

internal fun HttpUrl.upgraded(): HttpUrl = newBuilder().scheme("https").apply { if (this@upgraded.port == 80) port(443) }.build()

internal val HttpUrl.isLoopback get() = host == "localhost" || host == "::1" || host.startsWith("127.")
