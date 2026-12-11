package de.opennoodle.gallery.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/** When a photo was taken, in its own zone, and the zones the date picker offers (`timezone.dart`, `date_time_picker.dart` of rolling v4.0). */
class TimeZonesTest {
  private val berlin = ZoneId.of("Europe/Berlin")
  private val instant = Instant.parse("2024-07-01T10:00:00Z").toEpochMilli()

  @Test
  fun `a zone by its name, or by the offset the server writes`() {
    assertEquals(ZoneId.of("Asia/Hong_Kong"), zoneOf("Asia/Hong_Kong"))
    assertEquals(ZoneOffset.ofHours(8), zoneOf("UTC+8"))
    assertEquals(ZoneOffset.ofHours(8), zoneOf("UTC+08:00"))
    assertEquals(ZoneOffset.ofHoursMinutes(-3, -30), zoneOf("UTC-3:30"))
    assertEquals(ZoneOffset.ofHoursMinutes(5, 30), zoneOf("utc+05:30"))
    assertEquals(ZoneOffset.UTC, zoneOf("UTC"))
    for (nothing in listOf(null, "", "Mars/Olympus", "UTC+99", "+02:00x")) assertNull(nothing, zoneOf(nothing))
  }

  @Test
  fun `taken where its zone says, without a zone in UTC, without a date of the camera's when it came, here`() {
    assertEquals(
      LocalDateTime.parse("2024-07-01T12:00") to ZoneOffset.ofHours(2),
      takenAt(PhotoExif(takenAt = instant, timeZone = "Europe/Berlin"), 0L, ZoneOffset.UTC).let { it.toLocalDateTime() to it.offset },
    )
    assertEquals(LocalDateTime.parse("2024-07-01T15:30"), takenAt(PhotoExif(takenAt = instant, timeZone = "UTC+5:30"), 0L, berlin).toLocalDateTime())
    // As the Flutter app: an unknown zone is UTC.
    assertEquals(ZoneOffset.UTC, takenAt(PhotoExif(takenAt = instant, timeZone = "Nowhere"), 0L, berlin).offset)
    assertEquals(ZoneOffset.UTC, takenAt(PhotoExif(takenAt = instant), 0L, berlin).offset)
    val created = Instant.parse("2024-01-01T23:30:00Z").toEpochMilli()
    assertEquals(LocalDateTime.parse("2024-01-02T00:30"), takenAt(PhotoExif(), created, berlin).toLocalDateTime())
    assertEquals(LocalDateTime.parse("2024-01-02T00:30"), takenAt(null, created, berlin).toLocalDateTime())
  }

  @Test
  fun `as timezone_test of the Flutter app has them`() {
    fun at(utc: String, zone: String) = takenAt(PhotoExif(takenAt = Instant.parse(utc).toEpochMilli(), timeZone = zone), 0L, berlin)
    assertEquals(LocalDateTime.parse("2024-06-15T20:00"), at("2024-06-15T12:00:00Z", "Asia/Hong_Kong").toLocalDateTime())
    assertEquals(ZoneOffset.ofHours(-4), at("2024-06-15T12:00:00Z", "America/New_York").offset)
    assertEquals(ZoneOffset.ofHours(-5), at("2024-01-15T12:00:00Z", "America/New_York").offset)
    assertEquals(ZoneOffset.UTC, at("2024-01-15T12:00:00Z", "Europe/London").offset)
    assertEquals(ZoneOffset.ofHours(1), at("2024-06-15T12:00:00Z", "Europe/London").offset)
    assertEquals(LocalDateTime.parse("2024-06-15T17:45"), at("2024-06-15T12:00:00Z", "Asia/Kathmandu").toLocalDateTime())
    assertEquals(LocalDateTime.parse("2024-06-15T07:00"), at("2024-06-15T12:00:00Z", "UTC-05:00").toLocalDateTime())
    assertEquals(LocalDateTime.parse("2024-06-15T06:30"), at("2024-06-15T12:00:00Z", "UTC-05:30").toLocalDateTime())
    assertEquals(ZoneOffset.UTC, at("2024-06-15T12:00:00Z", "UTC++08").offset)
    // Across midnight and the year.
    assertEquals(LocalDateTime.parse("2025-01-01T07:00"), at("2024-12-31T23:00:00Z", "Asia/Hong_Kong").toLocalDateTime())
    assertEquals(LocalDateTime.parse("2024-06-14T21:00"), at("2024-06-15T02:00:00Z", "UTC-5").toLocalDateTime())
  }

  @Test
  fun `a zone counts with this year's rules on the chosen day, as the server drops offsets that are no longer in use`() {
    // Brussels in 1850 was +00:17:30; the server would not take it.
    assertEquals(ZoneOffset.ofHours(1), offsetOn(ZoneId.of("Europe/Brussels"), LocalDateTime.parse("1850-01-10T12:00"), year = 2026))
    assertEquals(ZoneOffset.ofHours(2), offsetOn(ZoneId.of("Europe/Brussels"), LocalDateTime.parse("1850-07-10T12:00"), year = 2026))
    assertEquals(OffsetDateTime.parse("2001-07-10T12:00+02:00"), chosen(LocalDateTime.parse("2001-07-10T12:00"), berlin, year = 2026))
    // A day this year does not have.
    assertEquals(ZoneOffset.ofHours(1), offsetOn(berlin, LocalDateTime.parse("2024-02-29T12:00"), year = 2026))
  }

  @Test
  fun `the picker's zones are places, by offset on that day, then by name`() {
    val zones = pickerZones(LocalDateTime.parse("2024-07-01T12:00"), year = 2026)
    assertTrue(zones.isNotEmpty())
    assertEquals(zones.sortedWith(compareBy<PickerZone> { it.offset.totalSeconds }.thenBy { it.id }), zones)
    assertTrue("no Etc/ or SystemV", zones.all { '/' in it.id && !it.id.startsWith("Etc/") && !it.id.startsWith("SystemV/") })
    assertEquals(ZoneOffset.ofHours(2), zones.single { it.id == "Europe/Berlin" }.offset)
    assertEquals(zones.size, zones.map { it.id }.toSet().size)
  }

  @Test
  fun `the picker opens on the photo's zone, else on a place with its offset, else UTC`() {
    val day = LocalDateTime.parse("2024-07-01T12:00")
    assertEquals("Asia/Tokyo", initialZone("Asia/Tokyo", null, day, ZoneId.of("Europe/Berlin"), 2026).id)
    // The phone's own zone where it has that offset, so a photo from here opens on here.
    assertEquals("Europe/Berlin", initialZone("UTC+2", ZoneOffset.ofHours(2), day, ZoneId.of("Europe/Berlin"), 2026).id)
    assertEquals(ZoneOffset.ofHoursMinutes(5, 30), initialZone("UTC+5:30", ZoneOffset.ofHoursMinutes(5, 30), day, berlin, 2026).offset)
    assertEquals("UTC", initialZone(null, ZoneOffset.ofHoursMinutes(0, 17), day, berlin, 2026).id)
  }
}
