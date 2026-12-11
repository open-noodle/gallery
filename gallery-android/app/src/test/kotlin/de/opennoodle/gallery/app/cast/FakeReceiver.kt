package de.opennoodle.gallery.app.cast

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A television of the test's own: the default media receiver as far as the Flutter app and this one use it, over TLS with a
 * certificate nobody signed, as a real one has. It answers byte by byte, so that a message comes in pieces. With [fetch] it gets
 * what it is told to show, as the real one does, and keeps what the server answered.
 */
class FakeReceiver(private val fetch: Boolean = false) : AutoCloseable {
  private val certificate = HeldCertificate.Builder().commonName("Chromecast").build()
  private val server: ServerSocket = javax.net.ssl.SSLContext.getInstance("TLS").run {
    init(arrayOf(HandshakeCertificates.Builder().heldCertificate(certificate).build().keyManager), null, null)
    serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress())
  }
  val port: Int get() = server.localPort

  /** Everything the phone said, in order: "namespace TYPE to destination". */
  val heard = CopyOnWriteArrayList<String>()
  val payloads = CopyOnWriteArrayList<Pair<String, JsonObject>>()
  val loaded = LinkedBlockingQueue<JsonObject>()
  val fetched = CopyOnWriteArrayList<Pair<Int, String>>()

  /** It answers LAUNCH; a television that cannot does not. */
  var launches = true
  @Volatile var socket: Socket? = null
  private var out: OutputStream? = null
  private val thread = Thread(::serve, "fake-receiver").apply {
    isDaemon = true
    start()
  }

  private fun serve() {
    try {
      while (true) {
        val client = server.accept()
        socket = client
        out = client.getOutputStream()
        val input = DataInputStream(BufferedInputStream(client.getInputStream()))
        try {
          while (true) {
            val message = CastWire.read(input) ?: break
            val payload = Json.parseToJsonElement(message.payload!!).jsonObject
            val type = payload["type"]?.jsonPrimitive?.contentOrNull
            heard += "${message.namespace.substringAfterLast('.')} $type to ${message.destination}"
            payloads += message.namespace to payload
            answer(message, payload, type)
          }
        } catch (_: Exception) {
        }
      }
    } catch (_: Exception) {
    }
  }

  /** What it plays, as a real receiver keeps saying it: a pause stays a pause while the phone asks where the video is. */
  @Volatile private var player = "PLAYING"

  private fun answer(message: CastMessage, payload: JsonObject, type: String?) {
    val requestId = payload["requestId"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
    when (message.namespace to type) {
      HEARTBEAT to "PING" -> say(message.source, "receiver-0", HEARTBEAT, buildJsonObject { put("type", "PONG") })
      RECEIVER to "LAUNCH" -> if (launches) say(message.source, "receiver-0", RECEIVER, status(requestId, running = true))
      RECEIVER to "STOP" -> say(message.source, "receiver-0", RECEIVER, status(requestId, running = false))
      MEDIA to "LOAD" -> {
        val media = payload["media"]!!.jsonObject
        if (fetch) fetched += get(media["contentUrl"]!!.jsonPrimitive.content)
        loaded += media
        player = "PLAYING"
        say(message.source, TRANSPORT, MEDIA, mediaStatus(requestId, player, 0.0))
      }
      MEDIA to "GET_STATUS" -> say(message.source, TRANSPORT, MEDIA, mediaStatus(requestId, player, 7.5))
      MEDIA to "PAUSE" -> {
        player = "PAUSED"
        say(message.source, TRANSPORT, MEDIA, mediaStatus(requestId, player, 7.5))
      }
      MEDIA to "PLAY" -> {
        player = "PLAYING"
        say(message.source, TRANSPORT, MEDIA, mediaStatus(requestId, player, 7.5))
      }
    }
  }

  private fun get(url: String): Pair<Int, String> = OkHttpClient.Builder().followRedirects(true).build()
    .newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body.string() }

  private fun status(requestId: Int, running: Boolean) = buildJsonObject {
    put("type", "RECEIVER_STATUS")
    put("requestId", requestId)
    put("status", buildJsonObject {
      put("applications", buildJsonArray {
        if (running) add(buildJsonObject {
          put("appId", "CC1AD845")
          put("sessionId", SESSION)
          put("transportId", TRANSPORT)
          put("displayName", "Default Media Receiver")
        })
      })
    })
  }

  private fun mediaStatus(requestId: Int, state: String, at: Double) = buildJsonObject {
    put("type", "MEDIA_STATUS")
    put("requestId", requestId)
    put("status", buildJsonArray {
      add(buildJsonObject {
        put("mediaSessionId", 1)
        put("playerState", state)
        put("currentTime", at)
        put("media", buildJsonObject { put("duration", 61.0) })
      })
    })
  }

  /** Byte by byte. */
  @Synchronized
  fun say(to: String, from: String, namespace: String, payload: JsonObject) {
    val stream = out ?: return
    val bytes = java.io.ByteArrayOutputStream().also { CastWire.write(it, CastMessage(from, to, namespace, payload.toString())) }.toByteArray()
    // The phone may have closed already; what it sent before is still read.
    runCatching {
      for (b in bytes) {
        stream.write(b.toInt())
        stream.flush()
      }
    }
  }

  /** The app was stopped on the television, or another phone took it. */
  fun closeApp(to: String) = say(to, "receiver-0", RECEIVER, status(0, running = false))

  /** The television is switched off. */
  fun drop() {
    socket?.close()
  }

  fun waitFor(line: String, seconds: Long = 5): Boolean {
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
    while (System.nanoTime() < until) {
      if (line in heard) return true
      Thread.sleep(10)
    }
    return false
  }

  override fun close() {
    runCatching { socket?.close() }
    runCatching { server.close() }
    thread.interrupt()
  }

  companion object {
    const val SESSION = "session-1"
    const val TRANSPORT = "web-1"
    const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
    const val MEDIA = "urn:x-cast:com.google.cast.media"
  }
}
