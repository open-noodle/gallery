package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

// Answers read by hand, for what older servers leave out: a field that is not there, or is something else, is null.

/** Null for an answer that is none. */
internal suspend fun HttpTransport.json(method: String, path: List<String>, body: JsonObject? = null, query: List<Pair<String, Any?>> = emptyList()): JsonElement? =
  ServerJson.parseOrNull(execute(ApiRequest(method, path, query, body?.toString())))

/** What is no answer of this server's is as good as none. */
internal suspend fun HttpTransport.rows(path: List<String>, query: List<Pair<String, Any?>> = emptyList()): List<JsonObject> =
  (json("GET", path, query = query) as? JsonArray ?: throw AppException(AppError.Unreachable)).filterIsInstance<JsonObject>()

private fun JsonObject.primitive(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it !is JsonNull }
internal fun JsonObject.text(name: String) = primitive(name)?.content
internal fun JsonObject.bool(name: String) = primitive(name)?.booleanOrNull
internal fun JsonObject.int(name: String) = primitive(name)?.intOrNull
internal fun JsonObject.double(name: String) = primitive(name)?.doubleOrNull?.takeIf { it.isFinite() }
internal fun JsonObject.id(name: String) = get(name)?.let(::id)
internal fun JsonObject.rows(name: String) = (get(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
internal fun id(json: JsonElement): RemoteId? = (json as? JsonPrimitive)?.content?.let(RemoteId::parse)

/** A day alone is its midnight in UTC. */
internal fun JsonObject.time(name: String): Long? = primitive(name)?.takeIf { it.isString }?.content?.let { text ->
  try {
    when {
      'T' !in text -> LocalDate.parse(text).atStartOfDay(ZoneOffset.UTC).toInstant()
      text.endsWith('Z') -> Instant.parse(text)
      else -> OffsetDateTime.parse(text).toInstant()
    }.toEpochMilli()
  } catch (_: DateTimeException) {
    null
  } catch (_: ArithmeticException) {
    null
  }
}
