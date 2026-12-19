package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import okhttp3.Interceptor
import okhttp3.Response
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Who this app says it is. `x-gallery-app` makes a Gallery server answer as Gallery and not as the Immich it is based on
 * (`server/src/gallery/utils/client-version.ts`); the user agent has the form the server reads the app version from; the
 * device headers fill the sessions list.
 */
data class ClientIdentity(val version: String, val deviceModel: String) {
  val headers: List<Pair<String, String>> = listOf(
    "x-gallery-app" to version,
    "User-Agent" to "immich-android/$version",
    "deviceModel" to deviceModel.filter { it in ' '..'~' }.trim().ifEmpty { "Unknown" },
    "deviceType" to "Android",
  )

  internal val interceptor = Interceptor { chain ->
    val request = chain.request().newBuilder()
    for ((name, value) in headers) request.header(name, value)
    chain.proceed(request.build())
  }
}

/** Method, path and outcome. Never a host, a header, a query or a body. */
internal class RequestLog(private val log: FileLog) : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val request = chain.request()
    val what = "${request.method} ${request.url.encodedPath}"
    val start = System.nanoTime()
    fun millis() = (System.nanoTime() - start) / 1_000_000
    val response = try {
      chain.proceed(request)
    } catch (e: Exception) {
      log.write(LogLevel.Warning, "http", "$what failed after ${millis()} ms: ${e.causes()}")
      throw e
    }
    val level = if (response.isSuccessful) LogLevel.Debug else LogLevel.Warning
    log.write(level, "http", "$what ${response.code} ${millis()} ms")
    return response
  }
}

/**
 * What went wrong, down to the reason that says it. A failure is usually wrapped: a call's deadline closes the socket and
 * leaves a `SocketException: Socket closed` on top, while the cause is the timeout that did it. Naming only the outermost
 * one reports our own cancellation as though the server had closed the connection, which is what made #1456 unreadable.
 *
 * The chain is walked with [Throwable.cause] rather than `stackTraceToString`: a stack names frames of this app, and the
 * reason is a sentence. A cycle stops it, and [CAUSE_LIMIT] keeps a long chain to one line.
 *
 * A wrapper that only repeats its cause is left out, cause and all: OkHttp wraps a `ConnectException` in one carrying the
 * same sentence, and a line that says it twice reads as two failures rather than one.
 */
internal fun Throwable.causes(limit: Int = CAUSE_LIMIT): String = buildString {
  val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
  val said = HashSet<String>()
  var current: Throwable? = this@causes
  var depth = 0
  while (current != null && depth < limit && seen.add(current)) {
    val message = current.message?.takeIf { it.isNotBlank() }
    // Only a message repeated is left out: two causes with none are two different failures, each named.
    if (message == null || said.add(message)) {
      if (isNotEmpty()) append(": ")
      append(current.javaClass.simpleName)
      message?.let { append(": ").append(it) }
    }
    current = current.cause
    depth++
  }
}

internal const val CAUSE_LIMIT = 5
