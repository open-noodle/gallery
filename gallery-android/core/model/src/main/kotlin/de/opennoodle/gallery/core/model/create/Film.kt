package de.opennoodle.gallery.core.model.create

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A film of photos and videos, as its preview shows it. Each stays for as many times [hold] seconds as [holds] says: once, and a video for
 * several. It is the same as the web's (web/src/lib/gallery/create/film.ts) and the iPhone app's, which all replay fixtures/film. The server makes the video itself.
 * Design: specs/2026-12-25-films-design.md.
 */
data class Film(val holds: List<Int>, val hold: Double) {
  /** Of photos alone. */
  constructor(count: Int, hold: Double) : this(List(count) { 1 }, hold)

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

  /** [at]: seconds since it could first be seen. */
  data class Shot(val index: Int, val zoom: Double, val opacity: Double, val at: Double)

  /** The middle of the cross-fade to each photo, and the end. */
  private val starts: List<Double> = holds.runningFold(0.0) { end, count -> end + count * hold }

  val length: Double get() = starts.last()

  /** The photos to see at [time], the lower one first: two in a cross-fade, otherwise one. */
  fun shots(time: Double): List<Shot> {
    val last = holds.indices.lastOrNull { time >= starts[it] - FADE / 2 } ?: 0
    val top = shot(last, time)
    return if (last > 0 && top.opacity < 1) listOf(shot(last - 1, time), top) else listOf(top)
  }

  /** When a photo is first seen. */
  fun startOf(index: Int): Double = if (index == 0) 0.0 else starts[index] - FADE / 2

  private fun endOf(index: Int): Double = min(starts[index] + holds[index] * hold + FADE / 2, length)

  /** When only this photo is seen: after its cross-fade. */
  fun clearOf(index: Int): Double = if (index == 0) 0.0 else starts[index] + FADE / 2

  private fun shot(index: Int, time: Double): Shot {
    val start = startOf(index)
    val part = share((time - start) / (endOf(index) - start))
    // In and out by turns, so two photos in a row do not move the same way.
    val zoom = 1 + ZOOM * if (index % 2 == 0) part else 1 - part
    return Shot(index, zoom, if (index == 0) 1.0 else share((time - start) / FADE), max(0.0, time - start))
  }

  /** How loud the music is at [time]: quieter while one of the [heard] videos plays. */
  fun music(time: Double, heard: List<Int>): Double {
    val most = heard.maxOfOrNull { min((time - startOf(it) + DUCK) / DUCK, (endOf(it) + DUCK - time) / DUCK) } ?: 0.0
    return 1 - (1 - MUSIC_UNDER_CLIP) * share(most)
  }

  /** What was chosen for a video: where it begins, and for how many turns it is shown. */
  @Serializable
  data class ClipChoice(val start: Double? = null, val holds: Int? = null)

  /** The part of a video that is shown, and how much later it could begin. */
  data class Clip(val start: Double, val holds: Int, val room: Double) {
    companion object {
      /** A slower or a quicker film changes what fits, not what was chosen. */
      fun of(choice: ClipChoice, seconds: Double, hold: Double): Clip {
        val holds = min(most(seconds, hold), choice.holds ?: max(1, Math.round(CLIP_SECONDS / hold).toInt()))
        val room = max(0.0, seconds - holds * hold)
        return Clip(min(choice.start ?: 0.0, room), holds, room)
      }

      /** The most turns a video of so many seconds can fill. One that is too short stands still at its end. */
      fun most(seconds: Double, hold: Double): Int = floor(seconds / hold + .05).toInt().coerceIn(1, MOST_CLIP_HOLDS)
    }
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

    /** Seconds. Photos alone never get there. */
    const val LONGEST = 240.0

    /** About how long a video is shown, unless someone chooses. */
    private const val CLIP_SECONDS = 6.0
    private const val MOST_CLIP_HOLDS = 8
    private const val MUSIC_UNDER_CLIP = 0.3
    private const val DUCK = 0.5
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
