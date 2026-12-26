package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.ApiCaller
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/** The parts of the emoji keyboard, in its order. */
enum class EmojiGroup { Smileys, People, Animals, Food, Travel, Activities, Objects, Symbols, Flags }

/** One emoji to choose from, as `emoji.ts` of the web has it. */
data class Emoji(
  val emoji: String,
  /** In English: Unicode's translations are far larger than the rest of the editor. */
  val name: String = "",
  val hasTone: Boolean = false,
  /** New enough that many devices do not have it. */
  val isRecent: Boolean = false,
) {
  /** Whether its English name has all the words, or it is what was typed. */
  fun matches(query: String): Boolean {
    val typed = query.trim()
    return typed == emoji || typed.lowercase().split(SPACES).all { it in name }
  }

  /** With a [tone] for everyone who can have one, but not for the hands between two people: with one, the picture falls apart. */
  fun with(tone: Int): String {
    if (!hasTone || tone !in 1 until TONES.size) return emoji
    val out = StringBuilder()
    var before = 0
    var isToned = false
    for (code in emoji.codePoints()) {
      // The tone takes the place of what asks for a colourful picture.
      if (isToned && code == COLOURFUL) {
        isToned = false
      } else {
        out.appendCodePoint(code)
        isToned = EmojiList.bases.has(code) && !(code == HANDS && before == JOINER)
        if (isToned) out.append(TONES[tone])
      }
      before = code
    }
    return "$out"
  }

  companion object {
    /** From light to dark. The first is an emoji's own yellow. */
    val TONES = listOf("", "\uD83C\uDFFB", "\uD83C\uDFFC", "\uD83C\uDFFD", "\uD83C\uDFFE", "\uD83C\uDFFF")

    private const val COLOURFUL = 0xFE0F
    private const val JOINER = 0x200D
    private const val HANDS = 0x1F91D
    private const val KEY = 0x20E3
    private val TONE_CODES = 0x1F3FB..0x1F3FF
    private val FLAG_LETTERS = 0x1F1E6..0x1F1FF
    private val TAGS = 0xE0020..0xE007F
    private val SPACES = Regex("\\s+")

    private val all by lazy { EmojiList.entries.mapValues { (_, entries) -> entries.split('|').map(::read) } }

    /** Every one of a part, also those this device may not have. */
    fun all(group: EmojiGroup): List<Emoji> = all.getValue(group)

    /** `👋+ waving hand` */
    private fun read(entry: String): Emoji {
      val marks = entry.substringBefore(' ')
      return Emoji(marks.removeSuffix("*").replace("+", ""), entry.substringAfter(' '), hasTone = '+' in marks, isRecent = marks.endsWith('*'))
    }

    /** One emoji and nothing else: a flag, a key, or a picture with its skin tone and whatever is joined to it. */
    fun isOne(text: String): Boolean {
      val all = text.codePoints().toArray()
      val first = all.firstOrNull() ?: return false
      if (all.size == 2 && all.all { it in FLAG_LETTERS }) return true
      if (first in '0'.code..'9'.code || first == '#'.code || first == '*'.code) {
        return all.drop(1).let { it == listOf(KEY) || it == listOf(COLOURFUL, KEY) }
      }
      var i = 0

      /** A picture, then a tone or what asks for a colourful one. */
      fun picture(): Boolean {
        if (i >= all.size || !EmojiList.pictures.has(all[i])) return false
        i++
        if (i < all.size && (all[i] == COLOURFUL || all[i] in TONE_CODES)) i++
        return true
      }
      if (!picture()) return false
      // The letters of England, Scotland and Wales.
      while (i < all.size && all[i] in TAGS) i++
      while (i < all.size) {
        if (all[i] != JOINER) return false
        i++
        if (!picture()) return false
      }
      return true
    }

    /** The ranges are in order. */
    private fun List<IntRange>.has(code: Int): Boolean =
      binarySearch { if (it.last < code) -1 else if (it.first > code) 1 else 0 } >= 0
  }
}

/** The stickers used last on this device, the newest first, and the skin tone they are shown in. */
@Serializable
data class StickerMemory(val recent: List<String> = emptyList(), val tone: Int = 0) {
  fun used(emoji: String): StickerMemory = copy(recent = (listOf(emoji) + recent.filter { it != emoji }).take(MOST))

  /** As it is stored. */
  val text: String get() = ApiCaller.json.encodeToString(serializer(), this)

  companion object {
    private const val MOST = 16

    /** None were used where [text] is none. */
    fun of(text: String?): StickerMemory = try {
      text?.let { ApiCaller.json.decodeFromString(serializer(), it) }
    } catch (_: SerializationException) {
      null
    } ?: StickerMemory()
  }
}
