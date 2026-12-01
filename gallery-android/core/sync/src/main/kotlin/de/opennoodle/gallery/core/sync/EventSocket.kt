package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** [data] is what the server sent along: its first argument. */
internal class ServerEvent(val name: String, val data: JsonElement?)

/**
 * The server's events. As much of Socket.IO 4 over Engine.IO 4 as it speaks: a websocket from the start, the main namespace,
 * text. Who this app is goes in the headers of the handshake, like on every request.
 */
internal class EventSocket(private val connection: ServerConnection) {
  /** Events until the connection ends, first of all [CONNECTED]. The caller opens the next one. */
  fun events(session: Session): Flow<ServerEvent> = callbackFlow {
    val listener = object : WebSocketListener() {
      @Volatile private var heard = 0L
      @Volatile private var greeted = false

      override fun onMessage(webSocket: WebSocket, text: String) {
        heard = System.nanoTime()
        when (text.firstOrNull()) {
          OPEN -> if (!greeted) {
            greeted = true
            webSocket.send("$MESSAGE$CONNECT")
            launch { watch(webSocket, patience(text.drop(1))) }
          }
          // Only the ping of a probe has a text, and that is a word.
          PING -> if (text.length <= LONGEST_PING) webSocket.send("$PONG" + text.drop(1)) else webSocket.send("$PONG")
          CLOSE -> webSocket.cancel()
          MESSAGE -> when (text.getOrNull(1)) {
            CONNECT -> deliver(webSocket, ServerEvent(CONNECTED, null))
            EVENT -> event(text.drop(2))?.let { deliver(webSocket, it) }
            DISCONNECT, CONNECT_ERROR -> webSocket.cancel()
          }
        }
      }

      // Too many to keep up with: what is lost here, the sync after the next connection brings.
      private fun deliver(webSocket: WebSocket, event: ServerEvent) {
        if (trySend(event).isFailure) webSocket.cancel()
      }

      private suspend fun watch(webSocket: WebSocket, patience: Long) {
        while (true) {
          val before = heard
          delay(patience)
          if (heard == before) return webSocket.cancel()
        }
      }

      override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(code, null)
      }

      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        close()
      }

      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        close()
      }
    }
    val socket = connection.openSocket(session, listOf("socket.io", ""), listOf("EIO" to "4", "transport" to "websocket"), listener)
    awaitClose { socket.cancel() }
  }.buffer(KEPT)

  companion object {
    const val CONNECTED = "connect"
    private const val KEPT = 512
    private const val LONGEST_PING = 20

    private const val OPEN = '0'
    private const val CLOSE = '1'
    private const val PING = '2'
    private const val PONG = '3'
    private const val MESSAGE = '4'
    private const val CONNECT = '0'
    private const val DISCONNECT = '1'
    private const val EVENT = '2'
    private const val CONNECT_ERROR = '4'

    /** How long a silent connection may still be one: the server pings. */
    private fun patience(handshake: String): Long {
      val json = ServerJson.parseOrNull(handshake) as? JsonObject
      fun millis(name: String, default: Long) = (json?.get(name) as? JsonPrimitive)?.longOrNull ?: default
      return millis("pingInterval", 25_000) + millis("pingTimeout", 20_000)
    }

    /** `["name", …]`, perhaps after the number of an acknowledgement nobody waits for. */
    private fun event(text: String): ServerEvent? {
      val array = ServerJson.parseOrNull(text.dropWhile { it.isDigit() }) as? JsonArray ?: return null
      val name = (array.firstOrNull() as? JsonPrimitive)?.contentOrNull ?: return null
      return ServerEvent(name, array.getOrNull(1))
    }
  }
}
