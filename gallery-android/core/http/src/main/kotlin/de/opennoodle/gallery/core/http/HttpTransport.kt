package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The one client. Images, video and uploads take theirs from [OkHttpClient.newBuilder], so identity and log stay on. */
fun galleryHttpClient(identity: ClientIdentity, log: FileLog): OkHttpClient =
  OkHttpClient.Builder()
    .addInterceptor(identity.interceptor)
    .addInterceptor(RequestLog(log))
    .connectTimeout(Duration.ofSeconds(15))
    .build()

/** [path] segments are encoded here. A null query value is left out; a list repeats its name. */
data class ApiRequest(
  val method: String,
  val path: List<String>,
  val query: List<Pair<String, Any?>> = emptyList(),
  val body: String? = null,
)

/** JSON calls to the server at [endpoint], which is the address up to and including `/api`, or null before sign-in. */
class HttpTransport(
  private val client: OkHttpClient,
  private val endpoint: () -> HttpUrl?,
  private val isOffline: () -> Boolean = { false },
) {
  /** The response body. Fails with [AppException], never with a transport exception. */
  suspend fun execute(request: ApiRequest): String {
    val base = endpoint() ?: throw AppException(AppError.Unauthorized)
    val response = try {
      client.newCall(build(base, request)).await()
    } catch (e: IOException) {
      throw AppException(if (isOffline()) AppError.Offline else AppError.Unreachable, e)
    }
    return if (response.code in 200..299) response.body else throw AppException(errorFor(response.code, response.body))
  }

  private fun build(base: HttpUrl, request: ApiRequest): Request {
    val url = base.newBuilder().apply {
      request.path.forEach { addPathSegment(it) }
      for ((name, value) in request.query) {
        val values = if (value is Iterable<*>) value else listOf(value)
        values.filterNotNull().forEach { addQueryParameter(name, it.toString()) }
      }
    }.build()
    val needsBody = request.method in setOf("POST", "PUT", "PATCH")
    val body = (request.body ?: if (needsBody) "" else null)?.toRequestBody(if (request.body != null) JSON else null)
    return Request.Builder().url(url).method(request.method, body).header("Accept", "application/json").build()
  }

  private class Answer(val code: Int, val body: String)

  /** Reads the body on OkHttp's thread, so cancelling the coroutine also stops a download that is under way. */
  private suspend fun Call.await(): Answer = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
      override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

      override fun onResponse(call: Call, response: Response) {
        val answer = try {
          response.use { Answer(it.code, it.body.string()) }
        } catch (e: IOException) {
          return continuation.resumeWithException(e)
        }
        continuation.resume(answer)
      }
    })
  }

  companion object {
    private val JSON = "application/json".toMediaType()

    internal fun errorFor(code: Int, body: String): AppError {
      val message = message(body)
      return when {
        code == 401 -> AppError.Unauthorized
        code == 403 -> AppError.Forbidden
        // A route this server does not have, as opposed to a thing that is not there.
        code == 404 && message.orEmpty().startsWith("Cannot ") -> AppError.Unsupported
        code == 404 || code == 410 -> AppError.Gone
        code == 507 || (code == 400 && message.orEmpty().startsWith("Quota ")) -> AppError.Quota
        code in 400..499 -> AppError.Validation(message)
        else -> AppError.Unreachable
      }
    }

    private fun message(body: String): String? {
      val root = try {
        Json.parseToJsonElement(body)
      } catch (_: Exception) {
        return null
      }
      return when (val message = (root as? JsonObject)?.get("message")) {
        is JsonPrimitive -> message.contentOrNull
        is JsonArray -> message.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
        else -> null
      }
    }
  }
}
