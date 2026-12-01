package de.opennoodle.gallery.core.http

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Takes tokens and server addresses out of text. [remember] adds what is known to be secret here (the token, the server's
 * host); the patterns catch what reaches a log some other way, such as the text of an exception.
 */
class Redactor {
  private val known = CopyOnWriteArraySet<String>()
  private val headers = CopyOnWriteArrayList<Regex>()

  fun remember(secret: String) {
    // Anything shorter would take ordinary words out of the log.
    if (secret.length >= 4) known += secret
  }

  /** Also where the value is too short to be looked for everywhere. */
  fun rememberHeader(name: String, value: String) {
    remember(value)
    headers += Regex("""(?i)(?<![\w-])(${Regex.escape(name)}["']?\s*[:=]\s*)${Regex.escape(value)}(?![\w-])""")
  }

  fun redact(text: String): String {
    var out = text
    for (secret in known.sortedByDescending { it.length }) out = out.replace(secret, "<redacted>", ignoreCase = true)
    for (header in headers) out = header.replace(out, "$1<redacted>")
    for ((pattern, replacement) in rules) out = pattern.replace(out, replacement)
    return out
  }

  private companion object {
    const val SECRET_FIELDS =
      "access_?token|refresh_?token|token|password|pass|pin_?code|secret|api_?key|key|slug|code|state|session|username"

    val rules = listOf(
      Regex("""(?i)\b(authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-immich-[\w-]+)(["']?\s*[:=]\s*)[^\r\n]+""") to
        "$1$2<redacted>",
      Regex("""(?i)\b(bearer|basic)\s+[\w+/=.~-]+""") to "$1 <redacted>",
      Regex("""(?i)\b([a-z][a-z0-9+.-]*)://[^\s"'<>)\]}]+""") to "$1://<address>",
      Regex("""(?i)(["'?&\s{,(]|^)($SECRET_FIELDS)(["']?\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s"'&,})\]]+)""") to "$1$2$3<redacted>",
      Regex("""(?i)\b(host(?:name)?)(\s+"?)[\w-]+(?:\.[\w-]+)*(?=["\s:,/]|$)(?!\s+(?:is|was|name)\b)""") to "$1$2<address>",
      Regex("""[\w-]+(?:\.[\w-]+)*/(?=\d{1,3}(?:\.\d{1,3}){3})""") to "",
      Regex("""(?i)[\w-]+(?:\.[\w-]+)*/(?=\[?(?:(?:[0-9a-f]{0,4}:){3,7}|[0-9a-f]{1,4}::))""") to "",
      Regex("""(?<![\d.])\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?(?![\d.])""") to "<address>",
      Regex("""(?i)\[?(?<![\w:])(?:[0-9a-f]{0,4}:){3,7}[0-9a-f]{0,4}(?:%\w+)?(?![\w:])]?(?::\d+)?""") to "<address>",
      // Shortened to two colons, which a time of day never has in a row.
      Regex("""(?i)\[?(?<![\w:])(?:[0-9a-f]{1,4}::[0-9a-f]{0,4}|::[0-9a-f]{1,4})(?:%\w+)?(?![\w:])]?(?::\d+)?""") to "<address>",
      // A host with a port, but not "File.kt:12" in a stack trace.
      Regex("""(?i)\b(?!\w[\w$.-]*\.(?:kt|java|kts):)[\w-]+(?:\.[\w-]+)+:\d{2,5}\b""") to "<address>",
      // Anything long that mixes cases and digits: tokens, keys, certificates.
      Regex("""(?<![\w+/=-])(?=[\w+/-]*\d)(?=[\w+/-]*[a-z])(?=[\w+/-]*[A-Z])[\w+/-]{32,}=*""") to "<redacted>",
    )
  }
}
