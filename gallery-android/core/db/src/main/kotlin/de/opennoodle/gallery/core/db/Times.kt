package de.opennoodle.gallery.core.db

import java.time.Instant
import java.time.ZoneId

/** 0001-01-01 to 9999-12-31, both at midnight UTC: what `clampedDateTime` allows in the Flutter app. */
private const val FIRST = -62_135_596_800_000L
private const val LAST = 253_402_214_400_000L

fun clampTime(epochMillis: Long): Long = epochMillis.coerceIn(FIRST, LAST)

/** The day of a wall clock stored as if it were UTC. */
fun wallDay(localDateTime: Long): Long = Math.floorDiv(clampTime(localDateTime), 86_400_000L)

/** The day of an instant, for a person in [zone]. */
fun localDay(instant: Long, zone: ZoneId): Long =
  Instant.ofEpochMilli(clampTime(instant)).atZone(zone).toLocalDate().toEpochDay()
