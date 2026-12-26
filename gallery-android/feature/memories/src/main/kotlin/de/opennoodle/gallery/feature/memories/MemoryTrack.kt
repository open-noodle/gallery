package de.opennoodle.gallery.feature.memories

import de.opennoodle.gallery.core.api.AssetKind
import de.opennoodle.gallery.core.api.Memory
import de.opennoodle.gallery.core.api.MemoryKind
import java.time.LocalDate
import java.util.Locale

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

/**
 * [rule], [theme] and [season] are what the server names a memory that a rule made. [region] is the country this phone is set to, such as US.
 * [now] is today, in milliseconds.
 */
internal class MusicFacts(
  private val isBirthday: Boolean, private val rule: String?, private val theme: String?, private val season: String?, private val region: String?,
  private val photos: List<Photo>, private val now: Long,
) {
  constructor(memory: Memory, now: Long, region: String? = Locale.getDefault().country) : this(
    memory.facts.kind == MemoryKind.Birthday, memory.facts.rule, memory.facts.texts["theme"], memory.facts.texts["season"], region,
    memory.photos.map { Photo(it.details.kind == AssetKind.Video, it.details.localDateTime ?: it.details.createdAt, it.details.createdAt, MusicLook.of(it.details.thumbHash)) }, now,
  )

  /** [at] is the wall clock where it was taken, in milliseconds, and [taken] the moment. */
  class Photo(val isVideo: Boolean, val at: Long, val taken: Long, val look: MusicLook?)

  /** The holiday all the photos are from. The Fourth of July is one only in the United States: see the design doc. */
  private val holiday: String?
    get() {
      if (photos.isEmpty()) return null
      val days = photos.map { dateOf(it.at).run { monthValue * 100 + dayOfMonth } }
      val holiday = HOLIDAYS.entries.firstOrNull { it.value.containsAll(days) }?.key
      val isAmerican = region == "US" && photos.all { it.at - it.taken in -10 * HOUR..-4 * HOUR }
      return holiday.takeIf { it != "parade" || isAmerican }
    }

  /** The id of a loop: the one with the most points, and of a draw the first. */
  val track: String
    get() {
      val nights = photos.map { if (Math.floorMod(it.at, DAY) / HOUR in NIGHT) 1.0 else 0.0 }.mean(0.0)
      val years = photos.maxOfOrNull { it.at }?.let { yearOf(now) - yearOf(it) } ?: 0
      val looks = photos.mapNotNull { it.look }
      val light = looks.map { it.light }.mean(.5)
      val colour = looks.map { it.colour }.mean(.25)
      val holiday = holiday
      return listOf(
        "daylight" to points(3 to (rule in TRIPS), 3 to (theme == "mountains"), 1 to (nights < .5), 1 to (light >= .55)),
        "sunday" to points(3 to (years >= 8), 3 to (theme == "sunset" || theme == "food"), 1 to (colour < .12)),
        "stars" to points(4 to (rule == "person_throwback" || rule == "person_over_years")),
        "neon" to points(4 to (theme == "city_night"), 3 to (nights >= .5), 1 to (light < .35)),
        "finish" to points(10 to isBirthday, 4 to (rule == "video_moments" || rule == "people_together"), 2 to (photos.count { it.isVideo } >= 3)),
        *HOLIDAYS.keys.map { it to points(9 to (it == holiday)) }.toTypedArray(),
        "spring" to points(5 to (season == "spring")),
        "summer" to points(5 to (season == "summer" || theme == "beach")),
        "fall" to points(5 to (season == "autumn")),
        "frost" to points(5 to (season == "winter" || theme == "snow")),
      ).maxBy { it.second }.first
    }

  private companion object {
    const val HOUR = 3_600_000L
    const val DAY = 24 * HOUR
    val NIGHT = setOf(20L, 21L, 22L, 23L, 0L, 1L, 2L, 3L, 4L)
    val TRIPS = setOf("recent_trip", "trip_anniversary", "random_place", "place_over_years", "on_this_day_place")

    /** The day alone decides, so these are few, and days that mean the same nearly everywhere. Month and day. */
    val HOLIDAYS = mapOf("sleigh" to setOf(1224, 1225, 1226), "midnight" to setOf(1231, 101), "moon" to setOf(1031), "letter" to setOf(214), "parade" to setOf(704))

    fun dateOf(millis: Long): LocalDate = LocalDate.ofEpochDay(Math.floorDiv(millis, DAY))
    fun yearOf(millis: Long) = dateOf(millis).year
    fun points(vararg worth: Pair<Int, Boolean>) = worth.sumOf { (points, isSo) -> if (isSo) points else 0 }
    fun List<Double>.mean(none: Double) = if (isEmpty()) none else average()
  }
}
