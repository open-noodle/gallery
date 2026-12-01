package de.opennoodle.gallery.core.http

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.IDN
import java.net.InetAddress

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

/** What credentials belong to: scheme, host and port. */
val HttpUrl.origin: String get() = "$scheme://${if (':' in host) "[$host]" else host}:$port"

internal fun HttpUrl.sameOrigin(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port

/** This server over https: the same host, on the same port or on 443 instead of 80. */
internal fun HttpUrl.isSecuredBy(to: HttpUrl) =
  !isHttps && to.isHttps && host == to.host && (port == to.port || (port == 80 && to.port == 443))

/** [to] is this address over https, and nothing else. */
internal fun HttpUrl.isUpgradedBy(to: HttpUrl): Boolean =
  isSecuredBy(to) && newBuilder().scheme("https").port(to.port).username("").password("").build() == to

internal fun HttpUrl.upgraded(): HttpUrl = newBuilder().scheme("https").apply { if (this@upgraded.port == 80) port(443) }.build()

/** This machine by definition, not by what a name server says. */
internal val HttpUrl.isLoopback get() = host == "localhost" || host == "::1" || (ipv4.matches(host) && host.startsWith("127."))

private val ipv4 = Regex("""((25[0-5]|2[0-4]\d|1?\d?\d)(\.(?!$)|$)){4}""")

private val privateSuffixes = listOf(".local", ".localdomain", ".lan", ".home", ".internal", ".home.arpa", ".localhost", ".fritz.box")

/** A name that only means something on one network, or an address of one. */
internal fun isPrivateHost(host: String): Boolean = when {
  ':' in host || ipv4.matches(host) -> isPrivate(InetAddress.getByName(host))
  else -> host.removeSuffix(".").let { name -> '.' !in name || privateSuffixes.any(name::endsWith) }
}

/** Reachable on one network only: RFC 1918, carrier-grade NAT, link-local, unique local, loopback. */
internal fun isPrivate(address: InetAddress): Boolean {
  if (address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress || address.isAnyLocalAddress) return true
  val bytes = address.address.map { it.toInt() and 0xff }
  return if (bytes.size == 4) bytes[0] == 100 && bytes[1] in 64..127 else bytes[0] and 0xfe == 0xfc
}
