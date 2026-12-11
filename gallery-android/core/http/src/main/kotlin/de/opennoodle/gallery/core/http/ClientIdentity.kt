package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import okhttp3.Interceptor
import okhttp3.Response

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
      log.write(LogLevel.Warning, "http", "$what failed after ${millis()} ms: ${e.javaClass.simpleName}: ${e.message}")
      throw e
    }
    val level = if (response.isSuccessful) LogLevel.Debug else LogLevel.Warning
    log.write(level, "http", "$what ${response.code} ${millis()} ms")
    return response
  }
}
