package de.opennoodle.gallery.core.model.create

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A film of [count] photos that stay for [hold] seconds each, as its preview shows it: the same as the web's
 * (web/src/lib/gallery/create/film.ts) and the iPhone app's, which all replay fixtures/film. The server makes the video itself.
 * Design: specs/2026-12-25-films-design.md.
 */
data class Film(val count: Int, val hold: Double) {
  /** [id] is what the server calls it. */
  enum class Shape(val id: String, val size: CollageSize) {
    Landscape("landscape", CollageSize(1920.0, 1080.0)),
    Square("square", CollageSize(1080.0, 1080.0)),
    Portrait("portrait", CollageSize(1080.0, 1920.0)),
    ;

    companion object {
      /** The shape most of the photos have. */
      fun suggested(photos: List<CollageSize>) = if (photos.count { it.height > it.width } > photos.size / 2.0) Portrait else Landscape
    }
  }

  /** How long a photo stays, about: with music it is made to end on the beat. */
  enum class Pace(private val seconds: Double) {
    Quick(2.0),
    Easy(3.0),
    Slow(5.0),
    ;

    /** Nobody knows the beat of an own song, so there the pace is used as it is. */
    fun hold(beat: Beat?) = Math.round((beat?.fitting(0.0, seconds) ?: seconds) * 10_000) / 10_000.0
  }

  /** The beat of a loop. Photos change after [beats] of them. */
  data class Beat(val bpm: Double, val beats: Int, val samples: Int) {
    /** How long something stays that begins [position] seconds into the loop, so that it ends on a beat and near [wanted]. */
    fun fitting(position: Double, wanted: Double): Double {
      // Not 60 / bpm: a loop is a whole number of samples, so its beats are a hair off.
      val seconds = samples / RATE
      val step = seconds / Math.round(seconds * bpm / 60) * beats
      return Math.round((position + wanted) / step) * step - position
    }
  }

  data class Shot(val index: Int, val zoom: Double, val opacity: Double)

  val length get() = count * hold

  /** The photos to see at [time], the lower one first: two in a cross-fade, otherwise one. */
  fun shots(time: Double): List<Shot> {
    val last = min(count - 1, floor((time + FADE / 2) / hold).toInt())
    val top = shot(last, time)
    return if (last > 0 && top.opacity < 1) listOf(shot(last - 1, time), top) else listOf(top)
  }

  private fun shot(index: Int, time: Double): Shot {
    val start = if (index == 0) 0.0 else index * hold - FADE / 2
    val end = min((index + 1) * hold + FADE / 2, length)
    val part = share((time - start) / (end - start))
    // In and out by turns, so two photos in a row do not move the same way.
    val zoom = 1 + ZOOM * if (index % 2 == 0) part else 1 - part
    return Shot(index, zoom, if (index == 0) 1.0 else share((time - start) / FADE))
  }

  /** How much of the title there is at [time]. */
  fun title(time: Double): Double {
    val end = min(max(hold, SHORTEST_TITLE), length)
    return min(share((time - TITLE_START) / TITLE_FADE), share((end - time) / TITLE_FADE))
  }

  /** The film ends in black. */
  fun light(time: Double) = share((length - time) / END)

  companion object {
    const val MIN_PHOTOS = 3
    const val MAX_PHOTOS = 30
    private const val RATE = 44_100.0
    private const val FADE = 0.4
    private const val ZOOM = 0.08
    private const val MOST_HIDDEN = 1.0 / 3
    private const val TITLE_START = 0.2
    private const val TITLE_FADE = 0.5
    private const val SHORTEST_TITLE = 2.5
    private const val END = 0.8
    private val ALONE = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA)

    private fun share(value: Double) = value.coerceIn(0.0, 1.0)

    /** Whether [photo] fills the [frame], or is shown whole over a blurred copy of itself. */
    fun fills(frame: CollageSize, photo: CollageSize): Boolean {
      val a = photo.width / photo.height
      val b = frame.width / frame.height
      return 1 - min(a, b) / max(a, b) <= MOST_HIDDEN
    }

    /** Breaks a title into lines. Text without spaces, like Chinese, breaks between any two signs. */
    fun lines(text: String, width: Double, measure: (String) -> Double): List<String> {
      val lines = mutableListOf<String>()
      var line = ""
      for (part in parts(text.trim())) {
        if (line.isNotEmpty() && measure((line + part).trim()) > width) {
          lines += line.trim()
          line = ""
        }
        line += part
      }
      return if (line.isBlank()) lines else lines + line.trim()
    }

    /** Words, the spaces between them, and the signs that stand alone. */
    private fun parts(text: String): List<String> {
      val parts = mutableListOf<String>()
      var last: Int? = null
      var index = 0
      while (index < text.length) {
        val sign = text.codePointAt(index)
        val next = index + Character.charCount(sign)
        val kind = if (Character.UnicodeScript.of(sign) in ALONE) 0 else if (text[index].isWhitespace()) 1 else 2
        if (kind != 0 && kind == last) parts[parts.lastIndex] += text.substring(index, next) else parts += text.substring(index, next)
        last = kind
        index = next
      }
      return parts
    }
  }
}
