package de.opennoodle.gallery.app.cast

import de.opennoodle.gallery.core.api.AssetDetails
import de.opennoodle.gallery.core.api.CastPhase
import de.opennoodle.gallery.core.api.CastPlayer
import de.opennoodle.gallery.core.api.CastReceiver
import de.opennoodle.gallery.core.api.CastShown
import de.opennoodle.gallery.core.api.CastState
import de.opennoodle.gallery.core.api.Casting
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/** A receiver found on this network, and where it listens. */
data class FoundReceiver(val receiver: CastReceiver, val host: String, val port: Int)

/** Looks for receivers for a few seconds (`_googlecast._tcp`), those with a screen only. */
fun interface CastFinder {
  suspend fun find(): List<FoundReceiver>
}

/** Opens the channel to a receiver. Blocking; called off the main thread. */
fun interface CastConnector {
  fun open(host: String, port: Int, timeoutMs: Int): Socket
}

/** What the receiver fetches, from where, and as what. */
data class CastItem(val url: String, val contentType: String, val isVideo: Boolean)

/** Where the receiver fetches a photo, and with what right. */
interface CastMedia {
  /** Null: only this phone has it. Fails with an [AppException] where the right to fetch it cannot be had. */
  suspend fun of(photo: AssetDetails): CastItem?

  /** Casting ended: what the receiver was allowed to fetch with is taken back. */
  suspend fun release()
}

/** How long the steps may take, shorter in tests. */
data class CastTimes(val connectMs: Long = 15_000, val heartbeatMs: Long = 5_000, val silentMs: Long = 20_000, val pollMs: Long = 1_000, val goodbyeMs: Long = 500)

/**
 * Google Cast over its own channel, as the Flutter app does it with the `cast` package (`gcast.repository.dart`, `gcast.service.dart`):
 * no Google library, so it needs no Play services and a build for F-Droid keeps it. It launches the default media receiver,
 * `CC1AD845`, and hands it each photo's address; the receiver fetches it from the server itself.
 */
class CastClient(
  private val scope: CoroutineScope,
  private val finder: CastFinder,
  private val connector: CastConnector,
  private val media: CastMedia,
  private val times: CastTimes = CastTimes(),
  private val io: CoroutineDispatcher = Dispatchers.IO,
  private val now: () -> Long = System::currentTimeMillis,
) : Casting {
  override val isAvailable = true

  private val current = MutableStateFlow(CastState())
  override val state: StateFlow<CastState> = current.asStateFlow()

  private val lock = Mutex()
  @Volatile private var found: Map<String, FoundReceiver> = emptyMap()
  @Volatile private var link: Link? = null

  override suspend fun discover(): List<CastReceiver> {
    val list = try {
      finder.find()
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      throw e
    } catch (e: Exception) {
      throw AppException(AppError.Unreachable, e)
    }
    found = found + list.associateBy { it.receiver.id }
    return list.map { it.receiver }.distinctBy { it.id }
  }

  override suspend fun connect(receiver: CastReceiver): AppError? = lock.withLock {
    end(goodbye = true)
    val where = found[receiver.id] ?: return fail(receiver, AppError.Gone)
    current.value = CastState(CastPhase.Connecting, receiver)
    try {
      withTimeout(times.connectMs) {
        val socket = runInterruptible(io) { connector.open(where.host, where.port, times.connectMs.toInt()) }
        val made = Link(socket, receiver)
        link = made
        made.start()
        made.send(CONNECTION, RECEIVER, "CONNECT")
        made.send(RECEIVER_NS, RECEIVER, "LAUNCH") { put("appId", APP) }
        made.launched.await()
        made.send(CONNECTION, made.transport!!, "CONNECT")
      }
      current.value = CastState(CastPhase.Connected, receiver)
      null
    } catch (e: TimeoutCancellationException) {
      end(goodbye = false)
      fail(receiver, AppError.Unreachable)
    } catch (e: CancellationException) {
      end(goodbye = false)
      current.value = CastState()
      throw e
    } catch (e: Exception) {
      end(goodbye = false)
      fail(receiver, AppError.Unreachable)
    }
  }

  private fun fail(receiver: CastReceiver, error: AppError): AppError {
    current.value = CastState(CastPhase.Idle, receiver, error = error)
    return error
  }

  override suspend fun show(photo: AssetDetails, again: Boolean): CastShown {
    val made = link?.takeIf { current.value.isConnected } ?: return CastShown.NotConnected
    val id = photo.ref.remote
    if (id == null) {
      stop()
      return CastShown.DeviceOnly
    }
    if (!again && current.value.showing == id) return CastShown.Same
    val item = try {
      media.of(photo)
    } catch (e: CancellationException) {
      throw e
    } catch (e: AppException) {
      current.update { it.copy(error = e.error) }
      return CastShown.Failed(e.error)
    } ?: run {
      stop()
      return CastShown.DeviceOnly
    }
    if (link !== made) return CastShown.NotConnected
    made.send(MEDIA, made.transport!!, "LOAD") {
      put("media", buildJsonObject {
        put("contentId", item.url)
        put("contentUrl", item.url)
        put("streamType", "BUFFERED")
        put("contentType", item.contentType)
      })
      put("autoplay", true)
    }
    current.update { it.copy(showing = id, player = CastPlayer.Buffering, positionMs = 0, durationMs = 0, error = null) }
    made.poll(item.isVideo)
    return CastShown.Shown
  }

  override fun play(on: Boolean) {
    val made = link ?: return
    made.send(MEDIA, made.transport ?: return, if (on) "PLAY" else "PAUSE") { made.mediaSession?.let { put("mediaSessionId", it) } }
  }

  override fun seek(toMs: Long) {
    val made = link ?: return
    made.send(MEDIA, made.transport ?: return, "SEEK") {
      made.mediaSession?.let { put("mediaSessionId", it) }
      put("currentTime", toMs / 1000.0)
    }
    current.update { it.copy(positionMs = toMs) }
  }

  override fun stop() {
    val made = link ?: return
    made.poll(false)
    made.send(MEDIA, made.transport ?: return, "STOP") { made.mediaSession?.let { put("mediaSessionId", it) } }
    current.update { it.copy(showing = null, player = CastPlayer.Idle, positionMs = 0, durationMs = 0) }
  }

  override suspend fun disconnect() {
    lock.withLock { end(goodbye = true) }
    current.value = CastState()
  }

  /** Closes the channel; with [goodbye] the receiver is told to close its app first (`gcast.repository.dart`, `disconnect`). */
  private suspend fun end(goodbye: Boolean) {
    val made = link ?: return
    link = null
    made.close(goodbye)
    // Disconnecting returns once the pass is taken back, or left to be asked for again.
    release()
  }

  private suspend fun release() {
    try {
      media.release()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
    }
  }

  /** The receiver went away, or closed our app. */
  private fun dropped(made: Link) {
    if (link !== made) return
    link = null
    scope.launch { made.close(goodbye = false) }
    // At once: the pass is no one's before anybody connects again.
    scope.launch(start = CoroutineStart.UNDISPATCHED) { release() }
    current.update { CastState(CastPhase.Idle, it.receiver) }
  }

  /** One connection to a receiver: a reader, a writer, and the heartbeat. */
  private inner class Link(private val socket: Socket, val receiver: CastReceiver) {
    private val source = "sender-${(1..99_999).random()}"
    private val requests = AtomicInteger(1)
    private val outbox = Channel<CastMessage>(Channel.UNLIMITED)
    private val jobs = ArrayList<Job>()
    private var polling: Job? = null
    val launched = CompletableDeferred<Unit>()

    @Volatile var transport: String? = null
    @Volatile var session: String? = null
    @Volatile var mediaSession: Int? = null
    @Volatile private var heard = now()

    fun start() {
      val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
      val output = BufferedOutputStream(socket.getOutputStream())
      jobs += scope.launch(io) {
        try {
          for (message in outbox) CastWire.write(output, message)
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          dropped(this@Link)
        }
      }
      jobs += scope.launch(io) {
        try {
          while (isActive) {
            val message = CastWire.read(input) ?: break
            heard = now()
            handle(message)
          }
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
        }
        launched.completeExceptionally(java.io.IOException("closed"))
        dropped(this@Link)
      }
      jobs += scope.launch {
        while (isActive) {
          delay(times.heartbeatMs)
          send(HEARTBEAT, RECEIVER, "PING")
          // A receiver that is gone says nothing: no answer for long is the same as a closed channel.
          if (now() - heard > times.silentMs) {
            runCatching { socket.close() }
            dropped(this@Link)
          }
        }
      }
    }

    fun send(namespace: String, destination: String, type: String, fields: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) {
      val payload = buildJsonObject {
        put("type", type)
        if (namespace != HEARTBEAT) put("requestId", requests.getAndIncrement())
        fields()
      }
      outbox.trySend(CastMessage(source, destination, namespace, payload.toString()))
    }

    fun poll(on: Boolean) {
      polling?.cancel()
      polling = null
      if (!on) return
      // The receiver says little by itself while a video plays (`gcast.service.dart` asks every 500 ms).
      polling = scope.launch {
        while (isActive && link === this@Link) {
          delay(times.pollMs)
          send(MEDIA, transport ?: return@launch, "GET_STATUS") { mediaSession?.let { put("mediaSessionId", it) } }
        }
      }
    }

    private fun handle(message: CastMessage) {
      val payload = message.payload?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return
      val type = payload.text("type")
      when (message.namespace) {
        HEARTBEAT -> if (type == "PING") send(HEARTBEAT, message.source, "PONG")
        CONNECTION -> if (type == "CLOSE" && (message.source == transport || message.source == RECEIVER)) {
          launched.completeExceptionally(java.io.IOException("closed"))
          dropped(this)
        }
        RECEIVER_NS -> when (type) {
          "RECEIVER_STATUS" -> receiverStatus(payload)
          "LAUNCH_ERROR" -> launched.completeExceptionally(java.io.IOException("launch failed"))
        }
        MEDIA -> when (type) {
          "MEDIA_STATUS" -> mediaStatus(payload)
          "LOAD_FAILED", "LOAD_CANCELLED", "INVALID_REQUEST" -> current.update { it.copy(player = CastPlayer.Idle, error = AppError.Unsupported) }
        }
      }
    }

    private fun receiverStatus(payload: JsonObject) {
      val apps = runCatching { payload["status"]?.jsonObject?.get("applications")?.jsonArray?.map { it.jsonObject } }.getOrNull().orEmpty()
      val ours = apps.firstOrNull { it.text("appId") == APP }
      if (transport == null) {
        val id = ours?.text("transportId") ?: return
        session = ours.text("sessionId")
        transport = id
        launched.complete(Unit)
      } else if (ours == null || ours.text("sessionId") != session) {
        // Another phone took the screen, or it was stopped there.
        dropped(this)
      }
    }

    private fun mediaStatus(payload: JsonObject) {
      val status = runCatching { payload["status"]?.jsonArray?.firstOrNull()?.jsonObject }.getOrNull() ?: return
      status.number("mediaSessionId")?.toInt()?.let { mediaSession = it }
      val player = when (status.text("playerState")) {
        "PLAYING" -> CastPlayer.Playing
        "PAUSED" -> CastPlayer.Paused
        "BUFFERING" -> CastPlayer.Buffering
        "IDLE" -> CastPlayer.Idle
        else -> null
      }
      if (player == CastPlayer.Idle && status.text("idleReason") == "FINISHED") poll(false)
      val failed = player == CastPlayer.Idle && status.text("idleReason") == "ERROR"
      current.update { now ->
        now.copy(
          player = player ?: now.player,
          positionMs = status.number("currentTime")?.let { (it * 1000).toLong() } ?: now.positionMs,
          durationMs = runCatching { status["media"]?.jsonObject?.number("duration") }.getOrNull()?.let { (it * 1000).toLong() } ?: now.durationMs,
          error = if (failed) AppError.Unsupported else now.error,
        )
      }
    }

    suspend fun close(goodbye: Boolean) {
      polling?.cancel()
      if (goodbye) {
        session?.let { id -> send(RECEIVER_NS, RECEIVER, "STOP") { put("sessionId", id) } }
        transport?.let { send(CONNECTION, it, "CLOSE") }
        send(CONNECTION, RECEIVER, "CLOSE")
      }
      outbox.close()
      // What is said last is written before the socket closes; a receiver that does not read is not waited for long.
      withTimeoutOrNull(times.goodbyeMs) { jobs.first().join() }
      withContext(io) { runCatching { socket.close() } }
      jobs.forEach { it.cancel() }
    }
  }

  private companion object {
    const val APP = "CC1AD845"
    const val RECEIVER = "receiver-0"
    const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    const val RECEIVER_NS = "urn:x-cast:com.google.cast.receiver"
    const val MEDIA = "urn:x-cast:com.google.cast.media"

    fun JsonObject.text(name: String): String? = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun JsonObject.number(name: String): Double? = (get(name) as? JsonPrimitive)?.doubleOrNull
  }
}
