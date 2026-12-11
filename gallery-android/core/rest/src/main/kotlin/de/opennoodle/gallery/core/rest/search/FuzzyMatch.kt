package de.opennoodle.gallery.core.rest.search

// Fuzzy matching (Android search spec 6.1, iOS 6.7): typing, the pickers' search fields and list search use it alike. The text is
// split into words; each typed word must match some word of the name, in any order: whole, by its start, as the end of a number
// ("24" matches 2024), or with one typo (a letter missing, extra, wrong, or two neighbours swapped) in a typed word of three letters
// or more, never in a number. Case and diacritics are ignored. Ported from the iOS build's `CoreModel/Search/FuzzyMatch.swift`;
// `fixtures/search_fuzzy` holds its cases for both apps.

/** How well a name matches. Higher is better: more typed words matched by the start of a word, then more matched whole (O4). */
data class FuzzyScore(val prefixes: Int, val exact: Int) : Comparable<FuzzyScore> {
  override fun compareTo(other: FuzzyScore): Int = compareValuesBy(this, other, FuzzyScore::prefixes, FuzzyScore::exact)

  companion object {
    /** Nothing typed: everything matches, with this. */
    val None = FuzzyScore(0, 0)
  }
}

object Fuzzy {
  private val plainByLetter: Map<Char, String> = buildMap {
    for (line in plainLetters) {
      val at = line.indexOf('=')
      if (at < 0) continue
      val plain = line.substring(0, at)
      for (c in line.substring(at + 1)) put(c, plain)
    }
  }

  /**
   * Without marks and case: what typing is matched by. Dart's `removeDiacritics(text).toLowerCase()`: combining marks U+0300–U+036F go,
   * the letters of the `diacritic` table become their plain text, then it is lowercased.
   */
  fun fold(text: String): String {
    val plain = StringBuilder(text.length)
    for (c in text) {
      if (c in '\u0300'..'\u036F') continue
      val letters = plainByLetter[c]
      if (letters != null) plain.append(letters) else plain.append(c)
    }
    return plain.toString().lowercase()
  }

  /** Folded words: lower case without diacritics, split at anything that is not a letter or a digit. */
  fun words(text: String): List<String> {
    val folded = fold(text)
    val out = ArrayList<String>()
    var start = -1
    var i = 0
    while (i < folded.length) {
      val cp = folded.codePointAt(i)
      val inWord = isWordPoint(cp)
      if (inWord && start < 0) start = i
      if (!inWord && start >= 0) {
        out += folded.substring(start, i)
        start = -1
      }
      i += Character.charCount(cp)
    }
    if (start >= 0) out += folded.substring(start)
    return out
  }

  /** A letter (Unicode Alphabetic) or anything with a numeric value (digits, Roman numerals, ½): Swift's `isAlphabetic || numericType`. */
  private fun isWordPoint(cp: Int): Boolean = Character.isAlphabetic(cp) || when (Character.getType(cp).toByte()) {
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
    else -> false
  }

  /** Null when some typed word matches no word of the name. Nothing typed matches everything, with the lowest score. */
  fun score(name: String, typed: String): FuzzyScore? {
    val wanted = words(typed)
    if (wanted.isEmpty()) return FuzzyScore.None
    val nameWords = words(name)
    val have = nameWords.map(::points)
    var prefixes = 0
    var exact = 0
    for (typedWord in wanted) {
      val q = points(typedWord)
      var best = Hit.None
      for (w in have) {
        val h = hit(q, w)
        if (h > best) best = h
        if (best == Hit.Whole) break
      }
      when (best) {
        Hit.None -> return null
        Hit.Typo, Hit.Ending -> Unit
        Hit.Prefix -> prefixes += 1
        Hit.Whole -> {
          prefixes += 1
          exact += 1
        }
      }
    }
    // The whole name typed is the most exact of all.
    if (wanted == nameWords) exact += 1
    return FuzzyScore(prefixes, exact)
  }

  /**
   * The name itself, case and diacritics ignored, and anything that is not a letter or a digit (a tag's #): Return applies a suggestion
   * only on this (6.1).
   */
  fun isSame(name: String, typed: String): Boolean {
    val wanted = words(typed)
    return wanted.isNotEmpty() && wanted == words(name)
  }

  /** At least [n] letters or digits typed. */
  fun has(typed: String, n: Int): Boolean = words(typed).sumOf { it.codePointCount(0, it.length) } >= n

  /** Nothing but spaces and marks typed. */
  fun isBlank(typed: String): Boolean = words(typed).isEmpty()

  /**
   * Those that match, best first, then those with more photos, then in their own order. With nothing typed, all of them in their own
   * order: a list keeps its order while its field is empty.
   */
  fun <T> ranked(items: List<T>, typed: String, name: (T) -> String, count: (T) -> Int? = { null }): List<T> {
    if (isBlank(typed)) return items
    return items.mapIndexedNotNull { at, item -> score(name(item), typed)?.let { Ranked(it, count(item) ?: 0, at, item) } }
      .sortedWith(compareByDescending<Ranked<T>> { it.score }.thenByDescending { it.count }.thenBy { it.at })
      .map { it.item }
  }

  private class Ranked<T>(val score: FuzzyScore, val count: Int, val at: Int, val item: T)

  private enum class Hit { None, Typo, Ending, Prefix, Whole }

  private fun points(word: String): IntArray = word.codePoints().toArray()

  private fun IntArray.startsWith(q: IntArray) = size >= q.size && q.indices.all { this[it] == q[it] }

  private fun isDigit(cp: Int) = cp in '0'.code..'9'.code

  private fun hit(q: IntArray, w: IntArray): Hit {
    if (q.contentEquals(w)) return Hit.Whole
    if (w.startsWith(q)) return Hit.Prefix
    val digits = q.all(::isDigit)
    if (q.size >= 2 && digits && w.size > q.size && q.indices.all { w[w.size - q.size + it] == q[it] }) return Hit.Ending
    // A typo is forgiven in words, never in numbers: 2022 is not 2023.
    if (q.size < 3 || digits) return Hit.None
    // A typo in the first letter, other than its swap with the second, needs four letters typed: three would find "Untagged" for
    // "jun" (spec 11, B6).
    val swapped = q.size > 1 && w.size > 1 && q[0] == w[1] && q[1] == w[0]
    if (q.size < 4 && q.firstOrNull() != w.firstOrNull() && !swapped) return Hit.None
    // The start of the word as long as what was typed, or a letter longer or shorter: one edit apart.
    for (d in intArrayOf(0, 1, -1)) {
      val start = w.copyOfRange(0, minOf(w.size, maxOf(0, q.size + d)))
      if (start.size >= q.size - 1 && oneEdit(q, start)) return Hit.Typo
    }
    return Hit.None
  }

  /** Equal, or one letter missing, extra, wrong, or two neighbours swapped. */
  internal fun oneEdit(a: IntArray, b: IntArray): Boolean {
    if (a.contentEquals(b)) return true
    if (Math.abs(a.size - b.size) > 1) return false
    var i = 0
    while (i < a.size && i < b.size && a[i] == b[i]) i += 1
    fun tail(x: IntArray, from: Int) = if (from >= x.size) IntArray(0) else x.copyOfRange(from, x.size)
    if (a.size == b.size) {
      if (tail(a, i + 1).contentEquals(tail(b, i + 1))) return true
      return i + 1 < a.size && a[i] == b[i + 1] && a[i + 1] == b[i] && tail(a, i + 2).contentEquals(tail(b, i + 2))
    }
    return if (a.size > b.size) tail(a, i + 1).contentEquals(tail(b, i)) else tail(a, i).contentEquals(tail(b, i + 1))
  }
}

/** Dart's `String.trim`: Unicode White_Space and the byte order mark. */
internal fun dartTrim(text: String): String = text.trim { it.isWhitespace() || it == '\uFEFF' || it == '\u0085' }
