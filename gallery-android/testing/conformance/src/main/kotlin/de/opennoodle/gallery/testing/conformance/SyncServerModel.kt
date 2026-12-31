package de.opennoodle.gallery.testing.conformance

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.Buffer
import okio.BufferedSink
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Longer than anything takes, however busy the machine is: to be at its end is to have failed. In milliseconds. */
const val LONG = 120_000L

/** For a whole test. */
const val LONGEST = 5 * LONG

/** As much of the server as a sync talks to. What it streams is [Script]ed or comes from a [Model]. */
class SyncServerModel(val userId: String = id("viewer")) : Dispatcher(), AutoCloseable {
  val web = MockWebServer().also { it.dispatcher = this }
  var version = Triple(5, 12, 0)

  /** Null: the server does not declare its types. */
  var syncRequestTypes: List<String>? = null

  /** What makes it a Gallery, whatever the value, where it declares nothing. Null: a stock Immich. */
  var peopleStatistics: Boolean? = false
  var streams: Streams = Model()
  var features: () -> MockResponse = {
    json(
      JsonObject(
        listOfNotNull(
          syncRequestTypes?.let { "syncRequestTypes" to JsonArray(it.map(::JsonPrimitive)) }, peopleStatistics?.let { "peopleStatistics" to JsonPrimitive(it) },
        ).toMap(),
      ),
    )
  }

  val alive: () -> MockResponse = { json(JsonObject(mapOf("res" to JsonPrimitive("pong")))) }
  var ping: () -> MockResponse = alive

  /** Every other request. */
  var other: (RecordedRequest) -> MockResponse = { json(JsonObject(mapOf("message" to JsonPrimitive("Cannot ${it.method} ${it.url.encodedPath}"))), 404) }
  var beforeAck: (List<String>) -> MockResponse? = { null }
  val requests = CopyOnWriteArrayList<RecordedRequest>()

  @Volatile private var hold: CountDownLatch? = null
  private val holding = AtomicInteger()

  /** How many streams are open and silent. */
  val held: Int get() = holding.get()

  /** Streams opened from now on say nothing until the latch is open. */
  fun holdStreams(latch: CountDownLatch? = CountDownLatch(1)): CountDownLatch = (latch ?: CountDownLatch(0)).also { hold = latch }

  fun release() {
    hold?.countDown()
  }

  /** Open event sockets. */
  val sockets = CopyOnWriteArrayList<WebSocket>()

  fun emit(event: String, data: JsonElement) =
    sockets.forEach { it.send("42${JsonArray(listOf(JsonPrimitive(event), data))}") }

  fun dropSockets() = sockets.forEach { it.close(1011, "restarting") }

  var handshake = """{"sid":"1","upgrades":[],"pingInterval":25000,"pingTimeout":20000}"""
  val received = CopyOnWriteArrayList<String>()

  /** What a connect to the namespace is answered with instead of yes, such as `44{…}` (an error) or `41` (gone). */
  @Volatile var refuseConnect: String? = null

  /** When each connect to the namespace, and each stream, was asked for: System.nanoTime(). */
  val connectsAt = CopyOnWriteArrayList<Long>()
  val streamsAt = CopyOnWriteArrayList<Long>()

  private val socket = object : WebSocketListener() {
    override fun onOpen(webSocket: WebSocket, response: Response) {
      webSocket.send("0$handshake")
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
      received += text
      if (text.startsWith("40")) {
        connectsAt += System.nanoTime()
        val refusal = refuseConnect
        if (refusal != null) {
          webSocket.send(refusal)
          return
        }
        webSocket.send("40{\"sid\":\"2\"}")
        sockets += webSocket
      }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
      sockets -= webSocket
      webSocket.close(code, null)
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
      sockets -= webSocket
    }
  }

  fun start(): SyncServerModel = apply { web.start() }

  val address: HttpUrl get() = web.url("/api")

  interface Streams {
    fun stream(types: List<String>, reset: Boolean): MockResponse

    fun acked(acks: List<String>)
  }

  override fun dispatch(request: RecordedRequest): MockResponse {
    requests += request
    return when (request.url.encodedPath) {
      "/api/server/ping" -> ping()
      "/api/users/me" -> json(JsonObject(mapOf("id" to JsonPrimitive(userId))))
      "/api/server/version" -> json(
        JsonObject(mapOf("major" to JsonPrimitive(version.first), "minor" to JsonPrimitive(version.second), "patch" to JsonPrimitive(version.third))),
      )
      "/api/server/features" -> features()
      "/api/socket.io/" -> MockResponse.Builder().webSocketUpgrade(socket).build()
      "/api/sync/stream" -> {
        streamsAt += System.nanoTime()
        val body = body(request)
        val answer = streams.stream(
          body.getValue("types").jsonArray.map { it.jsonPrimitive.content }, body["reset"]?.jsonPrimitive?.content == "true",
        )
        hold?.let { held(answer, it) } ?: answer
      }
      "/api/sync/ack" -> {
        val acks = body(request).getValue("acks").jsonArray.map { it.jsonPrimitive.content }
        beforeAck(acks) ?: MockResponse.Builder().code(204).build().also { streams.acked(acks) }
      }
      else -> other(request)
    }
  }

  private fun held(answer: MockResponse, latch: CountDownLatch) = MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json")
    .body(object : MockResponseBody {
      override val contentLength = -1L

      override fun writeTo(sink: BufferedSink) {
        sink.writeUtf8("\n")
        sink.flush()
        holding.incrementAndGet()
        try {
          latch.await(LONGEST, TimeUnit.MILLISECONDS)
        } finally {
          holding.decrementAndGet()
        }
        // As it was when the stream was opened. Sent unchunked: the connection ends with it.
        val whole = Buffer()
        answer.body!!.writeTo(whole)
        sink.writeUtf8(unchunked(whole))
        sink.flush()
      }
    }).onResponseEnd(SocketEffect.CloseSocket()).build()

  private fun unchunked(body: Buffer): String {
    val out = Buffer()
    while (true) {
      val size = body.readUtf8LineStrict().toLong(16)
      if (size == 0L) return out.readUtf8()
      out.write(body, size)
      body.readUtf8LineStrict()
    }
  }

  override fun close() {
    super.close()
    release()
    web.close()
  }

  /** Bodies in the order they are asked for. */
  class Script(bodies: List<MockResponse>) : Streams {
    class Asked(val types: List<String>, val reset: Boolean) {
      val acks = CopyOnWriteArrayList<String>()
    }

    private val left = ArrayDeque(bodies)
    val asked = CopyOnWriteArrayList<Asked>()

    override fun stream(types: List<String>, reset: Boolean): MockResponse {
      asked += Asked(types, reset)
      return left.removeFirstOrNull() ?: json(JsonObject(mapOf("message" to JsonPrimitive("no more streams"))), 500)
    }

    override fun acked(acks: List<String>) {
      asked.last().acks += acks
    }
  }

  /**
   * The server's bookkeeping: every row has a number that grows, a session has one checkpoint per entity type, a stream is
   * what lies behind the checkpoints. Of one session, unless who asks says of which.
   */
  class Model : Streams {
    private class Row(val type: String, val key: String, val data: JsonObject, val number: Int)

    private val rows = ArrayList<Row>()
    private var next = 1
    val checkpoints = LinkedHashMap<String, Int>()
    private val sessions = HashMap<String, LinkedHashMap<String, Int>>().apply { put("", checkpoints) }
    var pendingReset = false

    /** As if the last acknowledged end of a sync were always more than 30 days ago. */
    var endsAreTooOld = false
    val streamed = CopyOnWriteArrayList<List<String>>()

    /** Given a body, what is really sent. */
    var transmit: (String) -> MockResponse = { lines(it) }

    @Synchronized
    fun rows(): List<JsonObject> = rows.map { it.data }

    @Synchronized
    fun put(type: String, data: JsonObject, vararg key: String) {
      val named = key.ifEmpty { arrayOf("id") }.joinToString("|") { data.getValue(it).jsonPrimitive.content }
      rows.removeAll { it.type == type && it.key == named }
      rows += Row(type, named, data, next++)
    }

    /** [of] are the rows that are gone with it. */
    @Synchronized
    fun remove(type: String, data: JsonObject, of: (type: String, data: JsonObject) -> Boolean) {
      rows.removeAll { of(it.type, it.data) }
      rows += Row(type, "deletion ${next}", data, next++)
    }

    /** As if the session had begun anew, after whatever was deleted has been forgotten. */
    @Synchronized
    fun forgetDeletions() {
      rows.removeAll { it.key.startsWith("deletion ") }
    }

    override fun stream(types: List<String>, reset: Boolean): MockResponse = stream("", reset)

    override fun acked(acks: List<String>) = acked("", acks)

    @Synchronized
    fun stream(session: String, reset: Boolean): MockResponse {
      val checkpoints = sessions.getOrPut(session, ::LinkedHashMap)
      if (reset) {
        checkpoints.clear()
        pendingReset = false
      }
      val body = if (pendingReset || (endsAreTooOld && "SyncCompleteV1" in checkpoints)) listOf(line("SyncResetV1", JsonObject(emptyMap()), "SyncResetV1|0")) else {
        rows.filter { it.number > (checkpoints[it.type] ?: 0) }.map { line(it.type, it.data, "${it.type}|${it.number}") } +
          line("SyncCompleteV1", JsonObject(emptyMap()), "SyncCompleteV1|$next")
      }
      streamed += body
      return transmit(body.joinToString(""))
    }

    @Synchronized
    fun acked(session: String, acks: List<String>) {
      val checkpoints = sessions.getOrPut(session, ::LinkedHashMap)
      for (ack in acks) {
        val (type, number) = ack.split('|')
        if (type == "SyncResetV1") {
          checkpoints.clear()
          pendingReset = false
          return
        }
        checkpoints[type] = number.toInt()
      }
    }
  }

  companion object {
    fun id(name: String): String = UUID.nameUUIDFromBytes(name.toByteArray()).toString()

    fun json(body: JsonElement, code: Int = 200): MockResponse =
      MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body.toString()).build()

    fun lines(body: String): MockResponse =
      MockResponse.Builder().addHeader("Content-Type", "application/jsonlines+json").chunkedBody(body, 37).build()

    fun line(type: String, data: JsonObject, ack: String) =
      "${JsonObject(mapOf("type" to JsonPrimitive(type), "data" to data, "ack" to JsonPrimitive(ack)))}\n"

    fun data(vararg values: Pair<String, Any?>): JsonObject = JsonObject(
      values.associate { (name, value) ->
        name to when (value) {
          is JsonElement -> value
          is Boolean -> JsonPrimitive(value)
          is Number -> JsonPrimitive(value)
          else -> JsonPrimitive(value as String?)
        }
      },
    )

    private fun body(request: RecordedRequest) = Json.parseToJsonElement(request.body!!.utf8()).jsonObject
  }
}
