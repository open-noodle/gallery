package de.opennoodle.gallery.core.api

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.MonthDay
import java.time.OffsetDateTime
import java.time.Year
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** A zone as the server names one: a place (`Europe/Berlin`) or an offset (`UTC+2`, `UTC-3:30`). Null where it is neither. */
fun zoneOf(name: String?): ZoneId? {
  if (name.isNullOrBlank()) return null
  OFFSET.matchEntire(name.trim())?.let { match ->
    val hours = match.groupValues[1].ifEmpty { "0" }.toInt()
    val minutes = match.groupValues[2].ifEmpty { "0" }.toInt()
    return try {
      ZoneOffset.ofHoursMinutes(hours, if (match.groupValues[1].startsWith('-')) -minutes else minutes)
    } catch (_: DateTimeException) {
      null
    }
  }
  return try {
    ZoneId.of(name.trim()).takeIf { '/' in it.id }
  } catch (_: DateTimeException) {
    null
  }
}

/**
 * When a photo was taken, on the clock of where it was (`resolveAssetDateTime`): the camera's instant in its zone, in UTC where the
 * zone is not known; without the camera's date, when it came in the phone's zone [here].
 */
fun takenAt(exif: PhotoExif?, createdAt: Long, here: ZoneId): ZonedDateTime {
  val taken = exif?.takenAt ?: return Instant.ofEpochMilli(createdAt).atZone(here)
  return Instant.ofEpochMilli(taken).atZone(zoneOf(exif.timeZone) ?: ZoneOffset.UTC)
}

/**
 * The offset of [zone] on the day of [at] with the rules of [year], as the web and the Flutter app count (rolling v4.0): the server
 * drops offsets no longer in use, so Brussels in 1850 is +01:00 and not +00:17:30.
 */
fun offsetOn(zone: ZoneId, at: LocalDateTime, year: Int = Year.now().value): ZoneOffset {
  val day = MonthDay.of(at.month, at.dayOfMonth).takeIf { it.isValidYear(year) } ?: MonthDay.of(at.month, at.dayOfMonth - 1)
  return zone.rules.getOffset(LocalDateTime.of(day.atYear(year), at.toLocalTime()))
}

/** What the picker sends for [at] in [zone]. */
fun chosen(at: LocalDateTime, zone: ZoneId, year: Int = Year.now().value): OffsetDateTime = OffsetDateTime.of(at, offsetOn(zone, at, year))

/** A zone the picker offers, with its offset on the chosen day. */
class PickerZone(val id: String, val zone: ZoneId, val offset: ZoneOffset)

/** Every place of the time zone database, by offset on the day of [at], then by name. */
fun pickerZones(at: LocalDateTime, year: Int = Year.now().value): List<PickerZone> = PLACES
  .map { PickerZone(it, ZoneId.of(it), offsetOn(ZoneId.of(it), at, year)) }
  .sortedWith(compareBy<PickerZone> { it.offset.totalSeconds }.thenBy { it.id })

/**
 * Where the picker opens (`_getInitiationLocation`): the photo's own zone by name, else a place that has [offset] on that day, the
 * phone's own first, else UTC.
 */
fun initialZone(timeZone: String?, offset: ZoneOffset?, at: LocalDateTime, here: ZoneId, year: Int = Year.now().value): PickerZone {
  zoneOf(timeZone)?.takeIf { it !is ZoneOffset }?.let { return PickerZone(it.id, it, offsetOn(it, at, year)) }
  if (offset != null) {
    val zones = pickerZones(at, year).filter { it.offset == offset }
    (zones.firstOrNull { it.id == here.id } ?: zones.firstOrNull())?.let { return it }
  }
  return PickerZone("UTC", ZoneOffset.UTC, ZoneOffset.UTC)
}

private val OFFSET = Regex("""(?i)utc(?:([+-]\d{1,2})(?::?(\d{2}))?)?""")

private val AREAS = setOf("Africa", "America", "Antarctica", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific", "Arctic")

/** Places only: `Etc/GMT+3` says the opposite of what it looks like, and `SystemV/` and the old names are not places. */
private val PLACES: List<String> = ZoneId.getAvailableZoneIds()
  .filter { '/' in it && !it.startsWith("Etc/") && !it.startsWith("SystemV/") && it.first().isUpperCase() && it.substringBefore('/') in AREAS }
  .sorted()

