package de.opennoodle.gallery.ui.design.strings

import java.text.Normalizer

/**
 * "a" or "az": the Hungarian article goes by the sound that follows, so a translation cannot know it before a number or a name. It says `a(z) `, and this
 * puts the right one once the text is filled in. `fixtures/hungarian_article` holds what both apps and the web agree on.
 */
internal object HungarianArticle {
  /** Stand for `a(z) ` and `A(z) ` in a pattern, so that the same words inside a name are left alone. */
  private const val SMALL = '\uE300'
  const val LARGE = '\uE301'

  fun mark(pattern: String) = pattern.replace("a(z) ", "$SMALL").replace("A(z) ", "$LARGE")

  fun fill(text: String): String {
    if (text.none { it == SMALL || it == LARGE }) return text
    return buildString {
      text.forEachIndexed { i, c ->
        when (c) {
          SMALL -> append(before(text, i + 1) ?: "a(z)").append(' ')
          LARGE -> append((before(text, i + 1) ?: "a(z)").replaceFirstChar { 'A' }).append(' ')
          else -> append(c)
        }
      }
    }
  }

  /** The article of what [text] says at [from], or null when that cannot be told. Quotes, marks and pictures are passed over. */
  fun before(text: String, from: Int): String? {
    var at = from
    while (at < text.length) {
      val c = text.codePointAt(at)
      if (c in DIGITS) return if (at > from && text[at - 1] in SIGNS || !takesAz(wholePart(text, at))) "a" else "az"
      if (Character.isLetter(c)) {
        if (c >= 0x250 && c !in 0x1E00..0x1EFF) return null
        val base = Normalizer.normalize(String(Character.toChars(c)), Normalizer.Form.NFD).first().lowercaseChar()
        return if (base in "aeiouæœø") "az" else "a"
      }
      at += Character.charCount(c)
    }
    return null
  }

  /** Whether a number is said with a vowel first: öt, ötven, ötszáz; egy, ezer, egymillió. */
  private fun takesAz(digits: String) = digits[0] == '5' || digits[0] == '1' && digits.length % 3 == 1

  /** The digits of the number at [from] up to its fraction, without the spaces between groups of three. */
  private fun wholePart(text: String, from: Int) = buildString {
    var at = from
    while (true) {
      while (at < text.length && text[at].code in DIGITS) append(text[at++])
      val group = text.drop(at + 1).takeWhile { it.code in DIGITS }
      if (at >= text.length || text[at] !in GROUPING || group.length != 3) return@buildString
      at++
    }
  }

  private val DIGITS = '0'.code..'9'.code
  private const val SIGNS = "-\u2212+"
  private const val GROUPING = " \u00A0\u202F"
}
