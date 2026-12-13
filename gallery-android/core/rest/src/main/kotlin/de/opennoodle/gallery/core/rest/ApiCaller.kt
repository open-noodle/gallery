package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/** What the generated calls run on. */
class ApiCaller(@PublishedApi internal val transport: HttpTransport) {
  inline fun <reified T> encode(body: T): String = json.encodeToString(serializer<T>(), body)

  suspend fun send(method: String, path: List<String>, query: List<Pair<String, Any?>> = emptyList(), body: String? = null) {
    transport.execute(ApiRequest(method, path, query, body))
  }

  suspend inline fun <reified T> fetch(
    method: String,
    path: List<String>,
    query: List<Pair<String, Any?>> = emptyList(),
    body: String? = null,
  ): T {
    val text = transport.execute(ApiRequest(method, path, query, body))
    return try {
      json.decodeFromString(serializer<T>(), text)
    } catch (e: SerializationException) {
      throw undecodable(e)
    }
  }

  companion object {
    /** A newer server's fields are ignored; what is absent here is absent there. */
    val json = Json {
      ignoreUnknownKeys = true
      encodeDefaults = false
      explicitNulls = true
    }

    /** The exception's own text quotes the answer, which may hold anything, so only its kind is kept. */
    @PublishedApi
    internal fun undecodable(e: SerializationException) =
      AppException(AppError.Bug(IllegalStateException("undecodable answer: ${e.javaClass.simpleName}")))
  }
}
