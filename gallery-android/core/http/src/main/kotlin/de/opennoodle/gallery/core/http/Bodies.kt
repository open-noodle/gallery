package de.opennoodle.gallery.core.http

import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.BufferedSource
import okio.ByteString
import okio.ForwardingSource
import okio.Socket
import okio.buffer
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** How much of an answer is read, unpacked. Whatever is larger is nobody's. */
object Most {
  /** An answer about one thing. */
  const val ONE = 1_000_000L

  /** An answer of many, on a phone that has the memory for it. */
  val LIST = minOf(128_000_000L, Runtime.getRuntime().maxMemory() / 8)

  /** The same for a picture. */
  fun picture(most: Long) = minOf(most, Runtime.getRuntime().maxMemory() / 4)
}

internal class TooLarge : IOException("too large an answer")

/** The whole body, if it is at most [most] and does not come in drops. */
internal fun Response.bytes(most: Long, now: () -> Long = System::nanoTime): Buffer {
  if (body.contentLength() > most) throw TooLarge()
  val source = body.source()
  val buffer = Buffer()
  val start = now()
  while (source.read(buffer, CHUNK) != -1L) {
    if (buffer.size > most) throw TooLarge()
    val seconds = (now() - start) / 1_000_000_000
    if (seconds > PATIENCE && buffer.size / seconds < SLOWEST) throw IOException("too slow an answer")
  }
  return buffer
}

/** Fails with an [IOException] where [most] is not enough. */
fun Response.text(most: Long): String = bytes(most).readString(body.contentType()?.charset() ?: Charsets.UTF_8)

/** Enough of it to find out why, when what it says is not worth failing for. */
fun Response.refusal(): String = peekBody(REFUSAL).string()

private const val CHUNK = 64 * 1024L
private const val PATIENCE = 30L
private const val SLOWEST = 256L
private const val REFUSAL = 64 * 1024L

/** What unpacks an answer reads the name in front of it to its end, however far that is. Here it has one. */
internal object PackedHead : Interceptor {
  override fun intercept(chain: Interceptor.Chain): Response {
    val response = chain.proceed(chain.request())
    if (!"gzip".equals(response.header("Content-Encoding"), ignoreCase = true)) return response
    return response.newBuilder().body(Checked(response.body)).build()
  }

  private class Checked(private val body: ResponseBody) : ResponseBody() {
    private val checked = object : ForwardingSource(body.source()) {
      private var begun = false
      override fun read(sink: Buffer, byteCount: Long): Long {
        if (!begun) check(body.source())
        begun = true
        return super.read(sink, byteCount)
      }
    }.buffer()

    override fun contentType(): MediaType? = body.contentType()
    override fun contentLength() = body.contentLength()
    override fun source(): BufferedSource = checked
  }

  /** RFC 1952: flags, then what they announce. */
  private fun check(source: BufferedSource) {
    if (!source.request(10)) return
    val flags = source.buffer[3].toInt()
    var at = 10L
    if (flags and 4 != 0) {
      if (!source.request(12)) return
      at += 2 + (source.buffer[10].toInt() and 255) + (source.buffer[11].toInt() and 255) * 256
    }
    for (text in listOf(8, 16)) {
      if (flags and text == 0) continue
      val end = source.indexOf(0, at, at + LONGEST)
      if (end < 0) throw IOException("a packed answer with too long a head")
      at = end + 1
    }
  }

  private const val LONGEST = 1_024L
}

/** Counts what a socket has received since its last whole message. */
internal class Unread {
  private val bytes = AtomicLong()

  fun listener(to: WebSocketListener) = object : WebSocketListener() {
    override fun onOpen(webSocket: WebSocket, response: Response) = to.onOpen(webSocket, response)
    override fun onMessage(webSocket: WebSocket, text: String) {
      bytes.set(0)
      to.onMessage(webSocket, text)
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
      this@Unread.bytes.set(0)
      to.onMessage(webSocket, bytes)
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = to.onClosing(webSocket, code, reason)
    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = to.onClosed(webSocket, code, reason)
    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = to.onFailure(webSocket, t, response)
  }

  /** The upgraded connection of [response]. Nothing on it is packed, whatever the server says. */
  fun limit(response: Response): Response {
    val socket = response.socket ?: return response
    val limited = object : Socket by socket {
      override val source = object : ForwardingSource(socket.source) {
        override fun read(sink: Buffer, byteCount: Long): Long {
          val read = super.read(sink, byteCount)
          if (read > 0 && bytes.addAndGet(read) > Most.ONE) throw TooLarge()
          return read
        }
      }
    }
    return response.newBuilder().removeHeader(PACKING).socket(limited).build()
  }

  companion object {
    const val PACKING = "Sec-WebSocket-Extensions"
  }
}
