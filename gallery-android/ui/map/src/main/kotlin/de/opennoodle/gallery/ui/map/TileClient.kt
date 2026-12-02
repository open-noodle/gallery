package de.opennoodle.gallery.ui.map

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.IOException
import okio.Source
import okio.buffer
import java.util.concurrent.TimeUnit

/**
 * How tiles, styles and fonts are fetched: from whatever address the server's style names, so without anything of the session's, and
 * with a limit to what an answer may hold (4.6). The account's server, its headers and its certificate are none of their business.
 */
internal fun tileClient(userAgent: String, most: Long = 16L shl 20): OkHttpClient = OkHttpClient.Builder()
  .connectTimeout(10, TimeUnit.SECONDS)
  .readTimeout(20, TimeUnit.SECONDS)
  .callTimeout(60, TimeUnit.SECONDS)
  .addInterceptor(Interceptor { chain ->
    val response = chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build())
    response.limitedTo(most)
  })
  .build()

private fun Response.limitedTo(most: Long): Response {
  if (body.contentLength() > most) {
    close()
    throw IOException("a tile of more than $most bytes")
  }
  return newBuilder().body(limited(body, most)).build()
}

private fun limited(body: ResponseBody, most: Long): ResponseBody {
  val source: Source = object : ForwardingSource(body.source()) {
    private var read = 0L
    override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).also {
      if (it > 0) read += it
      if (read > most) throw IOException("a tile of more than $most bytes")
    }
  }
  return source.buffer().asResponseBody(body.contentType(), body.contentLength())
}
