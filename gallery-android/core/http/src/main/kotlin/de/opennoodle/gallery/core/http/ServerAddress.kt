package de.opennoodle.gallery.core.http

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.IDN
import java.net.InetAddress

/**
 * A server address as a user types it. `https` when no scheme is given, and then plain http after it: a server on a home
 * network often has no certificate, and the warning before credentials says what that means. The host in its ASCII form.
 */
data class ServerAddress(
  val url: HttpUrl,
  /**
   * The same address over plain http, tried when [url] cannot be reached or fails its handshake. Only where no scheme was
   * typed, and never with a user name or password: those were typed for the encrypted address.
   */
  val withoutTls: HttpUrl? = null,
) {
  companion object {
    fun parse(text: String): ServerAddress? {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return null
      val hasScheme = "://" in trimmed
      val url = parsed(if (hasScheme) trimmed else "https://$trimmed") ?: return null
      if (hasScheme || url.username.isNotEmpty() || url.password.isNotEmpty()) return ServerAddress(url)
      // A port that was not typed is each scheme's own.
      return ServerAddress(url, parsed("http://$trimmed"))
    }

    private fun parsed(text: String) = text.trimEnd('/').toHttpUrlOrNull()?.newBuilder()?.query(null)?.fragment(null)?.build()
  }
}

/**
 * How an address the user typed is shown: without user name, password and the `/api` every endpoint ends in, the host in its own
 * script where no other one can be taken for it ([unicodeHost]).
 */
fun HttpUrl.forDisplay(): String = shown(unicodeHost() ?: host)

/** The same with the host as machines read it, for an address somebody else named and for questions. */
fun HttpUrl.inAscii(): String = shown(host)

private fun HttpUrl.shown(name: String): String {
  val host = if (':' in name) "[$name]" else name
  val port = if (port == HttpUrl.defaultPort(scheme)) "" else ":$port"
  val path = encodedPath.removeSuffix("/").removeSuffix("/api")
  return "$scheme://$host$port$path"
}

/**
 * Many scripts have letters that look like those of another. So only a host that is all of one: Latin with the accents of
 * European languages, or another one in every part, the last too, whose registry takes no other. Null for any other.
 */
private fun HttpUrl.unicodeHost(): String? {
  if ("xn--" !in host) return null
  val name = IDN.toUnicode(host, IDN.ALLOW_UNASSIGNED)
  val letters = name.codePoints().toArray().filterNot { it == '.'.code || it == '-'.code || it in '0'.code..'9'.code }
  fun isLatin(point: Int) = point in 'a'.code..'z'.code || (point in 0xDF..0x17E && point !in NOT_ACCENTED)
  val scripts = letters.mapTo(HashSet()) { scriptOf(it) }
  val isOther = scripts.size == 1 && scripts.single().let { it != null && it != Character.UnicodeScript.LATIN } &&
    letters.none { Character.getDirectionality(it).let { to -> to == Character.DIRECTIONALITY_RIGHT_TO_LEFT || to == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC } }
  // And it has to be the same when it is typed.
  return name.takeIf { (letters.all(::isLatin) || isOther) && "https://$it/".toHttpUrlOrNull()?.host == host }
}

/** Division, dotless i, kra, l with a dot, n with an apostrophe. */
private val NOT_ACCENTED = setOf(0xF7, 0x131, 0x138, 0x140, 0x149)

private fun scriptOf(point: Int): Character.UnicodeScript? = when (val script = Character.UnicodeScript.of(point)) {
  Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL, Character.UnicodeScript.BOPOMOFO -> Character.UnicodeScript.HAN
  Character.UnicodeScript.COMMON -> if (point == 0x30FC) Character.UnicodeScript.HAN else null
  Character.UnicodeScript.INHERITED, Character.UnicodeScript.UNKNOWN -> null
  else -> script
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
val HttpUrl.isLoopback get() = host == "localhost" || host == "::1" || (ipv4.matches(host) && host.startsWith("127."))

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
  if (bytes.size == 4) return bytes[0] == 0 || (bytes[0] == 100 && bytes[1] in 64..127)
  // Unique local, and what a network's own translator makes addresses of (RFC 8215).
  if (bytes[0] and 0xfe == 0xfc || bytes.subList(0, 6) == listOf(0, 0x64, 0xff, 0x9b, 0, 1)) return true
  return translated(bytes).any { isPrivate(InetAddress.getByAddress(ByteArray(4) { i -> it[i].toByte() })) }
}

/** The IPv4 addresses that somebody on the way makes of an IPv6 one. Nothing of it is this device, even 127.0.0.1. */
private fun translated(bytes: List<Int>): List<List<Int>> {
  val head = bytes.subList(0, 12)
  val last = bytes.subList(12, 16)
  val zeros = List(12) { 0 }
  return when {
    // A network without IPv4 (RFC 6052), the oldest form, SIIT.
    head == listOf(0, 0x64, 0xff, 0x9b) + zeros.take(8) || head == zeros || head == zeros.take(8) + listOf(0xff, 0xff, 0, 0) -> listOf(last)
    // 6to4.
    bytes[0] == 0x20 && bytes[1] == 2 -> listOf(bytes.subList(2, 6))
    // Teredo: its server, and its client upside down.
    bytes.subList(0, 4) == listOf(0x20, 1, 0, 0) -> listOf(bytes.subList(4, 8), last.map { it xor 0xff })
    // ISATAP.
    bytes[8] and 0xfd == 0 && bytes.subList(9, 12) == listOf(0, 0x5e, 0xfe) -> listOf(last)
    else -> emptyList()
  }
}
