package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Base64

/** A line that names nothing: without its id there is no row to write. */
internal class Undecodable(message: String) : Exception(message)

/**
 * The `data` of one line, read field by field. A field that an older server lacks, or that has another form, is null or its
 * default: only a missing id makes a line [Undecodable].
 *
 * Read by hand and not with the models of core:rest, because those fail on what the schema says is required, sync runs on
 * servers older than the schema, and a failure here stops everything behind it. `SyncEntityTest` holds the fields read here
 * against the schema.
 */
internal class Payload(private val json: JsonObject) {
  private fun primitive(name: String): JsonPrimitive? = (json[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }

  fun id(name: String): RemoteId = idOrNull(name) ?: throw Undecodable("no $name")

  fun idOrNull(name: String): RemoteId? = primitive(name)?.let { RemoteId.parse(it.content) }

  fun text(name: String, default: String = ""): String = textOrNull(name) ?: default

  fun textOrNull(name: String): String? = primitive(name)?.content

  fun bool(name: String, default: Boolean = false): Boolean = boolOrNull(name) ?: default

  fun boolOrNull(name: String): Boolean? = primitive(name)?.booleanOrNull

  fun int(name: String): Long = intOrNull(name) ?: 0

  fun intOrNull(name: String): Long? = primitive(name)?.content?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.takeIf(Double::isFinite)?.toLong() }

  fun real(name: String): Double = realOrNull(name) ?: 0.0

  fun realOrNull(name: String): Double? = primitive(name)?.doubleOrNull?.takeIf(Double::isFinite)

  fun time(name: String): Long = timeOrNull(name) ?: 0

  fun timeOrNull(name: String): Long? = primitive(name)?.takeIf { it.isString }?.let { parseTime(it.content) }

  fun bytesOrNull(name: String): ByteArray? = primitive(name)?.let {
    try {
      Base64.getDecoder().decode(it.content)
    } catch (_: IllegalArgumentException) {
      null
    }
  }

  /** A JSON object as the server wrote it. */
  fun jsonText(name: String): String = objectOrNull(name)?.toString() ?: "{}"

  fun objectOrNull(name: String): JsonObject? = json[name] as? JsonObject

  fun list(name: String): List<JsonElement> = (json[name] as? List<*>)?.filterIsInstance<JsonElement>().orEmpty()
}

/** Epoch milliseconds, or null for what is no date. A date alone is its midnight in UTC, as is a date without a zone. */
internal fun parseTime(text: String): Long? = fastTime(text) ?: try {
  when {
    'T' !in text -> LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant()
    text.endsWith('Z') -> Instant.parse(text)
    else -> try {
      OffsetDateTime.parse(text).toInstant()
    } catch (_: DateTimeParseException) {
      LocalDateTime.parse(text).toInstant(ZoneOffset.UTC)
    }
  }.toEpochMilli()
} catch (_: DateTimeParseException) {
  null
} catch (_: ArithmeticException) {
  null
}

/** `2026-03-14T23:30:15.482Z`, the form the server writes all but the strangest dates in. */
private fun fastTime(text: String): Long? {
  if (text.length != 24 || text[4] != '-' || text[7] != '-' || text[10] != 'T' || text[13] != ':' || text[16] != ':' ||
    text[19] != '.' || text[23] != 'Z'
  ) {
    return null
  }
  fun number(from: Int, to: Int): Int {
    var value = 0
    for (i in from until to) {
      val digit = text[i] - '0'
      if (digit !in 0..9) return -1
      value = value * 10 + digit
    }
    return value
  }
  val year = number(0, 4)
  val month = number(5, 7)
  val day = number(8, 10)
  val hour = number(11, 13)
  val minute = number(14, 16)
  val second = number(17, 19)
  val milli = number(20, 23)
  if (year < 0 || month !in 1..12 || day !in 1..28 || hour !in 0..23 || minute !in 0..59 || second !in 0..59 || milli < 0) return null
  // Days since 1970 in the proleptic Gregorian calendar, with the year beginning in March.
  val y = if (month <= 2) year - 1 else year
  val era = Math.floorDiv(y, 400)
  val yearOfEra = y - era * 400
  val dayOfYear = (153 * (if (month > 2) month - 3 else month + 9) + 2) / 5 + day - 1
  val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
  val days = era * 146_097L + dayOfEra - 719_468
  return ((days * 24 + hour) * 60 + minute) * 60_000 + second * 1000L + milli
}

/** `H:MM:SS.ffffff`, the duration of the first asset payload. */
internal fun parseDuration(text: String): Long? {
  val parts = text.split(':')
  if (parts.size != 3) return null
  val hours = parts[0].toLongOrNull() ?: return null
  val minutes = parts[1].toLongOrNull() ?: return null
  val seconds = parts[2].toDoubleOrNull()?.takeIf(Double::isFinite) ?: return null
  return (hours * 60 + minutes) * 60_000 + Math.round(seconds * 1000)
}
