package de.opennoodle.gallery.core.model

/**
 * What a server says, as a screen or a notification may show it: no control characters, nothing that turns the direction of
 * text, no line breaks but a few, not too much. It cannot pass for the app's own words that way.
 */
object ServerText {
  /** A name. */
  fun line(text: String?): String = clean(text, LINE, 0)

  /** Why it refused. */
  fun lines(text: String?): String? = text?.let { clean(it, LINES, 1) }

  /** A greeting. */
  fun page(text: String?): String = clean(text, PAGE, 2)

  private fun clean(text: String?, limit: Int, breaks: Int): String {
    val out = StringBuilder()
    var broken = 0
    var at = 0
    // Much of nothing is nothing, too.
    val end = minOf(text.orEmpty().length, limit * 8)
    while (at < end) {
      val point = text!!.codePointAt(at)
      at += Character.charCount(point)
      when (Character.getType(point).toByte()) {
        Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> {
          if (point == '\r'.code && at < end && text[at] == '\n') continue
          broken++
          if (broken <= breaks) out.append('\n') else if (broken == breaks + 1) out.append(' ')
          continue
        }
        // These two join letters in some scripts and the parts of some emoji.
        Character.FORMAT -> if (point != 0x200C && point != 0x200D) continue
        Character.PRIVATE_USE, Character.SURROGATE -> continue
      }
      broken = 0
      if (out.length + Character.charCount(point) > limit) break
      out.appendCodePoint(point)
    }
    return out.trim().toString()
  }

  private const val LINE = 200
  private const val LINES = 500
  private const val PAGE = 2_000
}
