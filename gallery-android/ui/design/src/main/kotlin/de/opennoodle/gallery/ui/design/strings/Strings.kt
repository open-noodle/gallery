package de.opennoodle.gallery.ui.design.strings

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** ICU MessageFormat: Android's own in the app, icu4j in JVM tests. */
fun interface MessageFormats {
  /** Throws [IllegalArgumentException] for a pattern it cannot read. */
  fun compile(pattern: String, locale: Locale): Message

  fun interface Message {
    fun format(arguments: Map<String, Any>): String
  }
}

/** Text with the tags of its translation, `<b>` or `<link>`, around parts of it. What a tag looks like is the screen's. */
data class RichText(val parts: List<Part>) {
  data class Part(val text: String, val tags: List<String>)

  override fun toString(): String = parts.joinToString("") { it.text }
}

/**
 * The strings of one locale, in English where it has none. A translation that cannot be parsed falls back the same way; no
 * string can take a screen down.
 */
class Strings(
  val locale: AppLocale,
  private val translated: StringCatalog?,
  private val english: StringCatalog,
  private val formats: MessageFormats,
) {
  private val cache = ConcurrentHashMap<Int, Entry>()

  /** Plain text: tags are left out. An argument the message wants and does not get stays visible as `{name}`. */
  fun get(key: StringKey, vararg arguments: Pair<String, Any>): String = rich(key, *arguments).toString()

  fun rich(key: StringKey, vararg arguments: Pair<String, Any>): RichText {
    val entry = cache.getOrPut(key.index) { entry(key) }
    entry.plain?.let { return it }
    val safe = arguments.associate { (name, value) -> name to if (value is String) unmark(value) else value }
    val text = entry.message!!.format(safe)
    return parse(if (locale.isHungarian) HungarianArticle.fill(text) else text, entry.tags)
  }

  /** [plain] for a string with neither arguments nor tags, the great majority. */
  private class Entry(val plain: RichText?, val message: MessageFormats.Message?, val tags: List<String>)

  private fun entry(key: StringKey): Entry =
    translated?.get(key)?.let { compile(it, locale) }
      ?: english[key]?.let { compile(it, AppLocale.English) }
      ?: Entry(text("?"), null, emptyList())

  private fun compile(pattern: String, locale: AppLocale): Entry? {
    if (pattern.none { it == '{' || it == '<' || it == '\'' }) return Entry(text(pattern), null, emptyList())
    val tags = mutableListOf<String>()
    // Tags become private-use characters before formatting, so text in an argument can never be read as one.
    val own = unmark(pattern).let { if (locale.isHungarian) HungarianArticle.mark(it) else it }
    val marked = tag.replace(own) { match ->
      val (slash, name) = match.destructured
      val index = tags.indexOf(name).let { if (it < 0) { tags += name; tags.lastIndex } else it }
      "${(if (slash.isEmpty()) OPEN else CLOSE) + index}"
    }
    return try {
      Entry(null, formats.compile(marked, locale.locale), tags)
    } catch (_: IllegalArgumentException) {
      null
    }
  }

  private fun parse(text: String, tags: List<String>): RichText {
    if (tags.isEmpty()) return text(text)
    val parts = mutableListOf<RichText.Part>()
    val open = mutableListOf<String>()
    val run = StringBuilder()
    fun flush() {
      if (run.isNotEmpty()) parts += RichText.Part(run.toString(), open.toList())
      run.clear()
    }
    for (c in text) {
      when (c) {
        in OPEN..<OPEN + tags.size -> { flush(); open += tags[c - OPEN] }
        in CLOSE..<CLOSE + tags.size -> { flush(); open.lastIndexOf(tags[c - CLOSE]).let { if (it >= 0) open.removeAt(it) } }
        else -> run.append(c)
      }
    }
    flush()
    return RichText(parts)
  }

  private fun text(text: String) = RichText(listOf(RichText.Part(text, emptyList())))

  private fun unmark(text: String) = if (text.none { it in OPEN..END }) text else text.filterNot { it in OPEN..END }

  private companion object {
    const val OPEN = '\uE100'
    const val CLOSE = '\uE200'
    const val END = HungarianArticle.LARGE
    val tag = Regex("<(/?)([A-Za-z][A-Za-z0-9_-]*)>")
  }
}
