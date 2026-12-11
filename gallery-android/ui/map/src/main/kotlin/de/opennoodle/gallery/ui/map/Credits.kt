package de.opennoodle.gallery.ui.map

import de.opennoodle.gallery.core.model.ServerText

/** A name to be given with the map, and where it leads. */
data class Credit(val name: String, val link: String? = null) {
  companion object {
    private val part = Regex("""<a\s[^>]*?href\s*=\s*["']([^"']*)["'][^>]*>(.*?)</a>|<[^>]*>|[^<]+""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val tag = Regex("<[^>]*>")
    private val entity = Regex("&(#?\\w{1,8});")
    private const val LONGEST = 2_000
    private const val MOST = 8

    /** Attributions as tile servers write them: a little HTML, of which links and text are kept. Nobody's name comes twice. */
    fun of(attributions: List<String>): List<Credit> = attributions.asSequence().flatMap { html ->
      part.findAll(html.take(LONGEST)).mapNotNull { found ->
        val link = found.groups[1]?.value?.let(::text)?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
        val name = found.groups[2]?.value ?: found.value.takeIf { !it.startsWith("<") } ?: return@mapNotNull null
        Credit(ServerText.line(text(tag.replace(name, ""))).trim(' ', ',', '|', '·'), link).takeIf { it.name.isNotEmpty() }
      }
    }.distinctBy { it.name }.take(MOST).toList()

    private fun text(html: String) = entity.replace(html) { found ->
      when (val name = found.groupValues[1]) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "nbsp" -> " "
        "copy" -> "©"
        else -> (if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else if (name.startsWith("#")) name.drop(1).toIntOrNull() else null)
          ?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: found.value
      }
    }
  }
}
