package de.opennoodle.gallery.ui.design.strings

import java.util.Locale

/** A locale the app ships, by the BCP-47 tag its translations are stored under. */
@JvmInline
value class AppLocale(val tag: String) {
  val locale: Locale get() = Locale.forLanguageTag(tag)

  val isHungarian: Boolean get() = tag == "hu"

  /** By script, or by the languages we ship that are written right to left without naming one. */
  val isRightToLeft: Boolean
    get() = tag.split('-').let { parts ->
      parts.any { it in rightToLeftScripts } || (parts.none { it.length == 4 } && parts[0] in rightToLeftLanguages)
    }

  companion object {
    val English = AppLocale("en")

    private val rightToLeftScripts = setOf("Arab", "Hebr")
    private val rightToLeftLanguages = setOf("ar", "he", "fa", "ur", "ps", "yi", "ckb", "dv")

    /**
     * The first of the user's languages we have. An exact tag wins, then the script a Chinese or Serbian region implies,
     * then the language alone, then any region of it. Languages are tried in the user's order.
     */
    fun choose(wanted: List<String>, shipped: List<AppLocale>): AppLocale =
      wanted.firstNotNullOfOrNull { find(it, shipped) } ?: English

    private fun find(wanted: String, shipped: List<AppLocale>): AppLocale? {
      val parts = wanted.replace('_', '-').substringBefore("-u-").split('-')
      val language = canonical[parts[0].lowercase()] ?: parts[0].lowercase()
      val script = parts.drop(1).firstOrNull { it.length == 4 }?.lowercase()?.replaceFirstChar(Char::uppercase)
      val region = parts.drop(1).firstOrNull { it.length == 2 || (it.length == 3 && it[0].isDigit()) }?.uppercase()
      val implied = script ?: when (language) {
        "zh" -> if (region in traditionalChinese) "Hant" else "Hans"
        "yue" -> "Hant"
        "sr" -> "Cyrl"
        else -> null
      }
      val candidates = listOfNotNull(
        region?.let { "$language-$it" },
        implied?.let { "$language-$it" },
        language,
      )
      val tags = shipped.map { it.tag }
      // Bokmål is stored with its region, so "nb" has to find "nb-NO"; Norwegian without a form means Bokmål.
      return (candidates.firstOrNull { it in tags } ?: tags.firstOrNull { implied == null && it.startsWith("$language-") })
        ?.let(::AppLocale)
    }

    private val traditionalChinese = setOf("TW", "HK", "MO")

    /** Codes Java and older Android still use, and the two that stand for another of ours. */
    private val canonical = mapOf("iw" to "he", "in" to "id", "ji" to "yi", "no" to "nb", "nn" to "nb")
  }
}
