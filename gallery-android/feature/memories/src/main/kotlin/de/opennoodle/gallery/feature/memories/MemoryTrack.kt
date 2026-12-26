package de.opennoodle.gallery.feature.memories

import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryKind
import java.time.LocalDate

// Which loop a memory gets. The web and iOS have the same rules and run the same cases: fixtures/memory_collage.

/** How light and how colourful a photo is on average, 0 to 1. */
internal class MusicLook(val light: Double, val colour: Double) {
  companion object {
    /** From the first bytes of its thumbhash. */
    fun of(hash: ByteArray?): MusicLook? {
      if (hash == null || hash.size < 5) return null
      val header = (hash[0].toInt() and 255) or (hash[1].toInt() and 255 shl 8) or (hash[2].toInt() and 255 shl 16)
      val l = (header and 63) / 63.0
      val p = (header shr 6 and 63) / 31.5 - 1
      val q = (header shr 12 and 63) / 31.5 - 1
      val blue = l - 2.0 / 3 * p
      val red = (3 * l - blue + q) / 2
      val channels = listOf(red, red - q, blue).map { it.coerceIn(0.0, 1.0) }
      return MusicLook(l, channels.max() - channels.min())
    }
  }
}

/** [rule] and [theme] are what the server names a memory that a rule made. [now] is today, in milliseconds. */
internal class MusicFacts(private val isBirthday: Boolean, private val rule: String?, private val theme: String?, private val photos: List<Photo>, private val now: Long) {
  constructor(memory: Memory, now: Long) : this(
    memory.facts.kind == MemoryKind.Birthday, memory.facts.rule, memory.facts.texts["theme"],
    memory.photos.map { Photo(it.details.kind == AssetKind.Video, it.details.localDateTime ?: it.details.createdAt, MusicLook.of(it.details.thumbHash)) }, now,
  )

  /** [at] is the wall clock where it was taken, in milliseconds. */
  class Photo(val isVideo: Boolean, val at: Long, val look: MusicLook?)

  /** The id of a loop: the one with the most points, and of a draw the first. */
  val track: String
    get() {
      val nights = photos.map { if (Math.floorMod(it.at, DAY) / HOUR in NIGHT) 1.0 else 0.0 }.mean(0.0)
      val years = photos.maxOfOrNull { it.at }?.let { yearOf(now) - yearOf(it) } ?: 0
      val looks = photos.mapNotNull { it.look }
      val light = looks.map { it.light }.mean(.5)
      val colour = looks.map { it.colour }.mean(.25)
      return listOf(
        "daylight" to points(3 to (rule in TRIPS), 3 to (theme == "beach" || theme == "mountains"), 1 to (nights < .5), 1 to (light >= .55)),
        "sunday" to points(3 to (years >= 8), 3 to (theme == "sunset" || theme == "food"), 1 to (colour < .12)),
        "stars" to points(4 to (theme == "snow"), 4 to (rule == "person_throwback" || rule == "person_over_years")),
        "neon" to points(4 to (theme == "city_night"), 3 to (nights >= .5), 1 to (light < .35)),
        "finish" to points(6 to isBirthday, 4 to (rule == "video_moments" || rule == "people_together"), 2 to (photos.count { it.isVideo } >= 3)),
      ).maxBy { it.second }.first
    }

  private companion object {
    const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
    val NIGHT = setOf(20L, 21L, 22L, 23L, 0L, 1L, 2L, 3L, 4L)
    val TRIPS = setOf("recent_trip", "trip_anniversary", "random_place", "place_over_years", "on_this_day_place")

    fun yearOf(millis: Long) = LocalDate.ofEpochDay(Math.floorDiv(millis, DAY)).year
    fun points(vararg worth: Pair<Int, Boolean>) = worth.sumOf { (points, isSo) -> if (isSo) points else 0 }
    fun List<Double>.mean(none: Double) = if (isEmpty()) none else average()
  }
}
