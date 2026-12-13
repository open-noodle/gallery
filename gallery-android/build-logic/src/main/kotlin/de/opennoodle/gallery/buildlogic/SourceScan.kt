package de.opennoodle.gallery.buildlogic

/** Text rules over Kotlin and Java sources. Comments and string literals are blanked first, so neither can match. */
object SourceScan {
  private val androidReference =
    Regex("""(?<![\w.$])(android|androidx|dalvik)\.[a-zA-Z_]\w*(?=[.\s;:(){}<>,?\[\]]|$)""")

  fun androidReferences(source: String): List<Hit> = find(source, androidReference)

  private val rawMotion = Regex(
    """(?<![\w$])(spring|tween|keyframes|keyframesWithSpline|repeatable|infiniteRepeatable|SpringSpec|TweenSpec|""" +
      """SpringAnimation|SpringForce|ValueAnimator\.of\w+|performHapticFeedback)\s*(<[^()\n]*>\s*)?\(""" +
      """|(?<![\w$])(HapticFeedbackConstants|HapticFeedbackType|VibrationEffect|LocalHapticFeedback)\b""",
  )

  fun rawMotion(source: String): List<Hit> = find(source, rawMotion)

  data class Hit(val line: Int, val text: String)

  private fun find(source: String, pattern: Regex): List<Hit> =
    blank(source).lineSequence().flatMapIndexed { index, line ->
      pattern.findAll(line).map { Hit(index + 1, it.value.trim()) }
    }.toList()

  /** Replaces comments and literals with spaces, keeping line numbers. Template expressions inside strings go too. */
  internal fun blank(source: String): String {
    val out = StringBuilder(source.length)
    var i = 0
    fun skipTo(end: Int) {
      while (i < end && i < source.length) {
        out.append(if (source[i] == '\n') '\n' else ' ')
        i++
      }
    }
    while (i < source.length) {
      when {
        source.startsWith("//", i) -> skipTo(source.indexOf('\n', i).let { if (it < 0) source.length else it })
        source.startsWith("/*", i) -> {
          var depth = 0
          var end = i
          do {
            when {
              source.startsWith("/*", end) -> { depth++; end += 2 }
              source.startsWith("*/", end) -> { depth--; end += 2 }
              else -> end++
            }
          } while (depth > 0 && end < source.length)
          skipTo(end)
        }
        source.startsWith("\"\"\"", i) ->
          skipTo(source.indexOf("\"\"\"", i + 3).let { if (it < 0) source.length else it + 3 })
        source[i] == '"' || source[i] == '\'' -> {
          val quote = source[i]
          var end = i + 1
          while (end < source.length && source[end] != quote && source[end] != '\n') end += if (source[end] == '\\') 2 else 1
          skipTo(end + 1)
        }
        else -> out.append(source[i++])
      }
    }
    return out.toString()
  }
}
