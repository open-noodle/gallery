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
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The one client. Images, video, uploads and the socket take theirs from [OkHttpClient.newBuilder], so identity, log,
 * credentials and certificates stay on. It follows no redirect: a body, a token and a certificate belong to one server.
 */
fun galleryHttpClient(
  identity: ClientIdentity,
  log: FileLog,
  tls: ClientTls? = null,
): OkHttpClient =
  OkHttpClient.Builder()
    .addInterceptor(identity.interceptor)
    .addInterceptor(RequestLog(log))
    .addNetworkInterceptor(CredentialsInterceptor)
    .addNetworkInterceptor(NoStoredFailures)
    .followRedirects(false)
    .followSslRedirects(false)
    .apply { if (tls != null) sslSocketFactory(tls.socketFactory, tls.trustManager) }
    .dispatcher(Dispatcher().apply { maxRequestsPerHost = 64 })
    .connectTimeout(Duration.ofSeconds(10))
    .build()

/** [path] segments are encoded here. A null query value is left out; a list repeats its name. */
data class ApiRequest(
  val method: String,
  val path: List<String>,
  val query: List<Pair<String, Any?>> = emptyList(),
  val body: String? = null,
  /** Sent as a form instead of [body]. */
  val file: ApiFile? = null,
)

/** A small file, held in memory: a profile picture. Photos have an upload of their own. */
class ApiFile(val field: String, val name: String, val type: String, val bytes: ByteArray)

/**
 * JSON calls to the server at [endpoint], which is the address up to and including `/api`, or null when there is none.
 * The one for the session is `ServerConnection.transport`.
 */
class HttpTransport(
  private val client: OkHttpClient,
  private val endpoint: () -> HttpUrl?,
  private val decorate: Request.Builder.() -> Unit = {},
  private val isOffline: () -> Boolean = { false },
) {
  /** The response body. Fails with [AppException], never with a transport exception. */
  suspend fun execute(request: ApiRequest): String {
    val base = endpoint() ?: throw AppException(AppError.Unauthorized)
    val response = failing(isOffline) { client.newCall(build(base, request)).answer() }
    if (response.foreign || response.redirect != null) throw AppException(AppError.Unreachable)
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
    val form = request.file?.let {
      MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart(it.field, it.name, it.bytes.toRequestBody(it.type.toMediaType())).build()
    }
    val body = form ?: (request.body ?: if (needsBody) "" else null)?.toRequestBody(if (request.body != null) JSON else null)
    return Request.Builder().url(url).method(request.method, body).header("Accept", "application/json")
      .tag(Asked::class.java, Asked(url)).apply(decorate).build()
  }

  /** Where a request was meant to go. */
  internal class Asked(val url: HttpUrl)

  companion object {
    /** A page where data belongs, or an answer from another host. Too large a body is refused by proxies with a page, too. */
    internal fun Response.isForeign(): Boolean {
      val asked = request.tag(Asked::class.java)?.url
      val page = body.contentType()?.let { it.type == "text" && it.subtype == "html" } ?: false
      return (page && code != 413) || code == 511 || (asked != null && !asked.sameOrigin(request.url))
    }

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
      return when (val message = parseObject(body)?.get("message")) {
        is JsonPrimitive -> message.contentOrNull
        is JsonArray -> message.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
        else -> null
      }
    }
  }
}

/** A call's own exceptions, as [AppException]. */
internal inline fun <T> failing(isOffline: () -> Boolean, call: () -> T): T = try {
  call()
} catch (e: ServerUnavailable) {
  throw AppException(e.error, e)
} catch (e: Refused) {
  throw AppException(e.unavailable.error, e)
} catch (e: IOException) {
  throw AppException(if (isOffline()) AppError.Offline else AppError.Unreachable, e)
}

/** A whole answer. [foreign]: it is not the server's, such as a captive portal's or a proxy's sign-in page. */
internal class Answer(val code: Int, val body: String, val foreign: Boolean, val redirect: HttpUrl?) {
  /** Null for anything but a JSON object of the server's. */
  val json: JsonObject? by lazy { if (foreign) null else parseObject(body) }
}

private fun Response.answer() = use {
  Answer(code, body.string(), with(HttpTransport) { isForeign() }, if (isRedirect) header("Location")?.let(request.url::resolve) else null)
}

internal fun Call.answerBlocking(): Answer = execute().answer()

/** Reads the body on OkHttp's thread, so cancelling the coroutine also stops a download that is under way. */
internal suspend fun Call.answer(): Answer = read { answer() }

internal suspend fun <T> Call.read(content: Response.() -> T): T = suspendCancellableCoroutine { continuation ->
  continuation.invokeOnCancellation { cancel() }
  enqueue(object : Callback {
    override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

    override fun onResponse(call: Call, response: Response) {
      val answer = try {
        response.use { it.content() }
      } catch (e: IOException) {
        return continuation.resumeWithException(e)
      }
      continuation.resume(answer)
    }
  })
}

internal fun parseObject(body: String): JsonObject? = try {
  Json.parseToJsonElement(body) as? JsonObject
} catch (_: Exception) {
  null
}

internal fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
