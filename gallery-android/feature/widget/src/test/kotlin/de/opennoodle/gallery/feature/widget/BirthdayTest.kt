package de.opennoodle.gallery.feature.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** When a birthday comes, and how old they turn: the calendar's edges. */
class BirthdayTest {
  private fun next(birth: String, today: String) = NextBirthday.of(birth, LocalDate.parse(today))

  @Test
  fun `today, tomorrow, and one just past is next year's`() {
    assertEquals(NextBirthday(LocalDate.parse("2026-12-15"), 0, 4), next("2022-12-15", "2026-12-15"))
    assertEquals(NextBirthday(LocalDate.parse("2026-12-16"), 1, 4), next("2022-12-16", "2026-12-15"))
    assertEquals(NextBirthday(LocalDate.parse("2027-12-14"), 364, 5), next("2022-12-14", "2026-12-15"))
  }

  @Test
  fun `across the new year`() {
    assertEquals(NextBirthday(LocalDate.parse("2027-01-02"), 3, 31), next("1996-01-02", "2026-12-30"))
  }

  @Test
  fun `29 February falls on 28 February in other years, and on itself in a leap year`() {
    assertEquals(NextBirthday(LocalDate.parse("2026-02-28"), 1, 6), next("2020-02-29", "2026-02-27"))
    assertEquals(NextBirthday(LocalDate.parse("2026-02-28"), 0, 6), next("2020-02-29", "2026-02-28"))
    assertEquals(NextBirthday(LocalDate.parse("2027-02-28"), 364, 7), next("2020-02-29", "2026-03-01"))
    assertEquals(NextBirthday(LocalDate.parse("2028-02-29"), 1, 8), next("2020-02-29", "2028-02-28"))
  }

  @Test
  fun `without a year nobody turns an age, and one born today or later has no birthday yet`() {
    assertEquals(NextBirthday(LocalDate.parse("2026-12-19"), 4, null), next("--12-19", "2026-12-15"))
    assertNull(next("2026-12-15", "2026-12-15"))
    assertNull(next("2027-01-06", "2026-12-15"))
  }

  @Test
  fun `what cannot be read is no birthday`() {
    assertNull(next("", "2026-12-15"))
    assertNull(next("2026-13-01", "2026-12-15"))
    assertNull(next("tomorrow", "2026-12-15"))
  }

  @Test
  fun `close is within 7 days, today included, a week on not`() {
    assertTrue(NextBirthday(LocalDate.parse("2026-12-15"), 0, 4).isClose)
    assertTrue(NextBirthday(LocalDate.parse("2026-12-21"), 6, 4).isClose)
    assertFalse(NextBirthday(LocalDate.parse("2026-12-22"), 7, 4).isClose)
  }

  @Test
  fun `the next local midnight, where the phone is`() {
    val zone = ZoneId.of("Europe/Berlin")
    val now = LocalDateTime.parse("2026-12-15T23:59:30").atZone(zone).toInstant().toEpochMilli()
    assertEquals(LocalDateTime.parse("2026-12-16T00:00").atZone(zone).toInstant().toEpochMilli(), nextMidnight(now, zone))
    val midnight = LocalDateTime.parse("2026-12-16T00:00").atZone(zone).toInstant().toEpochMilli()
    assertEquals("at midnight itself, the one after", midnight + 24 * 3_600_000L, nextMidnight(midnight, zone))
    // Clocks go forward at 02:00 in March: that day has 23 hours.
    val spring = LocalDateTime.parse("2026-03-29T12:00").atZone(zone).toInstant().toEpochMilli()
    assertEquals(LocalDateTime.parse("2026-03-30T00:00").atZone(zone).toInstant().toEpochMilli(), nextMidnight(spring, zone))
  }

  @Test
  fun `a day of 25 hours, a midnight that does not exist, and another time zone`() {
    val berlin = ZoneId.of("Europe/Berlin")
    // Clocks go back at 03:00 in October: that day has 25 hours, and the next midnight is 25 hours after the last.
    val autumn = LocalDateTime.parse("2026-10-25T00:00").atZone(berlin).toInstant().toEpochMilli()
    assertEquals(autumn + 25 * 3_600_000L, nextMidnight(autumn, berlin))
    // In Santiago the clocks go forward at midnight in September: the day begins at 01:00.
    val santiago = ZoneId.of("America/Santiago")
    val eve = LocalDateTime.parse("2026-09-05T22:00").atZone(santiago).toInstant().toEpochMilli()
    assertEquals(LocalDateTime.parse("2026-09-06T01:00").atZone(santiago).toInstant().toEpochMilli(), nextMidnight(eve, santiago))
    assertEquals(eve + 2 * 3_600_000L, nextMidnight(eve, santiago))
    // The same moment, the phone taken from Berlin to Tokyo: midnight is Tokyo's, eight hours earlier than Berlin's.
    val now = LocalDateTime.parse("2026-12-15T14:00").atZone(berlin).toInstant().toEpochMilli()
    val tokyo = ZoneId.of("Asia/Tokyo")
    assertEquals(LocalDateTime.parse("2026-12-16T00:00").atZone(tokyo).toInstant().toEpochMilli(), nextMidnight(now, tokyo))
    assertEquals(nextMidnight(now, berlin) - 8 * 3_600_000L, nextMidnight(now, tokyo))
  }
}
