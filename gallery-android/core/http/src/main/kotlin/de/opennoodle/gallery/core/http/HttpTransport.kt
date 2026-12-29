package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerText
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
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
import java.util.concurrent.TimeUnit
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
    .addNetworkInterceptor(PackedHead)
    .followRedirects(false)
    .followSslRedirects(false)
    .apply { if (tls != null) sslSocketFactory(tls.socketFactory, tls.trustManager) }
    // A screen of thumbnails opens as many as `Fetches` allows; without HTTP/2 the next one would open most of them again.
    .connectionPool(ConnectionPool(32, 1, TimeUnit.MINUTES))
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
  /** Of the answer; see [Most]. */
  val most: Long = Most.LIST,
)

/** A small file, held in memory: a profile picture. Photos have an upload of their own. */
class ApiFile(val field: String, val name: String, val type: String, val bytes: ByteArray)

/**
 * JSON calls to the server at [endpoint], which is the address up to and including `/api`, or null when there is none.
 * The one for the session is `ServerConnection.transport`.
 */
class HttpTransport(
  client: OkHttpClient,
  private val endpoint: () -> HttpUrl?,
  private val decorate: Request.Builder.() -> Unit = {},
  private val most: Long = Most.LIST,
  private val isOffline: () -> Boolean = { false },
) {
  /** The same client, but patient: a large library takes the server longer than OkHttp's ten seconds, and it goes on without us. */
  private val client = if (client.readTimeoutMillis in 1 until SILENCE.toMillis()) client.newBuilder().readTimeout(SILENCE).build() else client

  /** The response body. Fails with [AppException], never with a transport exception. */
  suspend fun execute(request: ApiRequest): String {
    val base = endpoint() ?: throw AppException(AppError.Unauthorized)
    val response = failing(isOffline) { client.newCall(build(base, request)).within(LONGEST).answer(minOf(most, request.most)) }
    if (response.foreign || response.redirect != null) throw AppException(AppError.Unreachable)
    if (response.code !in 200..299) throw AppException(errorFor(response.code, response.body))
    // Whatever decodes it goes down the stack with it.
    if (ServerJson.isTooDeep(response.body)) throw AppException(AppError.Bug(IllegalStateException("undecodable answer: too deep")))
    return response.body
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

    /** How long the server may say nothing: as in the iOS app (`Wire.swift`). */
    private val SILENCE = Duration.ofSeconds(60)

    /** For answers that begin and never go on. */
    private val LONGEST = Duration.ofMinutes(10)

    private fun Call.within(time: Duration) = apply { if (timeout().timeoutNanos() == 0L) timeout().timeout(time.toMillis(), TimeUnit.MILLISECONDS) }

    internal fun errorFor(code: Int, body: String): AppError {
      val message = message(body)
      return when {
        code == 401 -> AppError.Unauthorized
        // A refused merge of people says why in a code, with a 403 or a 409.
        code in 400..409 && codeOf(body) in MERGE_CODES -> AppError.Validation(codeOf(body))
        code == 403 -> AppError.Forbidden
        // A route this server does not have, as opposed to a thing that is not there.
        code == 404 && message.orEmpty().startsWith("Cannot ") -> AppError.Unsupported
        code == 404 || code == 410 -> AppError.Gone
        code == 507 || (code == 400 && message.orEmpty().startsWith("Quota ")) -> AppError.Quota
        code in 400..499 -> AppError.Validation(message)
        else -> AppError.Unreachable
      }
    }

    /** `merge-policy.ts` and `merge-error-code.ts` of the server. */
    private val MERGE_CODES = setOf("cross_owner_merge_blocked", "cross_owner_merge_confirmation_required", "merge_not_accessible", "merge_conflict")

    private fun codeOf(body: String): String? = (parseObject(body)?.get("code") as? JsonPrimitive)?.contentOrNull

    private fun message(body: String): String? {
      return when (val message = parseObject(body)?.get("message")) {
        is JsonPrimitive -> message.contentOrNull
        is JsonArray -> message.take(20).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
        else -> null
      }.let(ServerText::lines)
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
internal class Answer(val code: Int, val body: String, val foreign: Boolean, val redirect: HttpUrl?, private val isNumbered: Boolean) {
  /** Null for anything but a JSON object of the server's. */
  val json: JsonObject? by lazy { if (foreign) null else parseObject(body) }

  /**
   * A 401 of the server itself, which numbers every answer (`config.repository.ts`, `global-exception.filter.ts`), under
   * another name before Gallery 5 and Immich 3. One of a gateway in front of it may be JSON with a message, too.
   */
  val isServersRefusal get() = code == 401 && isNumbered && json?.text("message") != null
}

private fun Response.answer(most: Long) = use {
  val redirect = if (isRedirect) header("Location")?.let(request.url::resolve) else null
  // What is said with a refusal is not worth failing for.
  val text = if (code in 200..299) text(most) else refusal()
  Answer(code, text, with(HttpTransport) { isForeign() }, redirect, NUMBERS.any { header(it) != null })
}

private val NUMBERS = listOf("X-Correlation-ID", "x-immich-cid")

internal fun Call.answerBlocking(most: Long = Most.ONE): Answer = execute().answer(most)

/** Reads the body on OkHttp's thread, so cancelling the coroutine also stops a download that is under way. */
internal suspend fun Call.answer(most: Long = Most.ONE): Answer = read { answer(most) }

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

internal fun parseObject(body: String): JsonObject? = ServerJson.parseOrNull(body) as? JsonObject

internal fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
