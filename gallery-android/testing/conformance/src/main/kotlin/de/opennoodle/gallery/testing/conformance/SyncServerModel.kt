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
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** As much of the server as a sync talks to. What it streams is [Script]ed or comes from a [Model]. */
class SyncServerModel(val userId: String = id("viewer")) : Dispatcher(), AutoCloseable {
  val web = MockWebServer().also { it.dispatcher = this }
  var version = Triple(5, 12, 0)

  /** Null: the server does not declare its types. */
  var syncRequestTypes: List<String>? = null
  var streams: Streams = Model()
  var features: () -> MockResponse = {
    json(syncRequestTypes?.let { JsonObject(mapOf("syncRequestTypes" to JsonArray(it.map(::JsonPrimitive)))) } ?: JsonObject(emptyMap()))
  }

  var ping: () -> MockResponse = { json(JsonObject(mapOf("res" to JsonPrimitive("pong")))) }

  /** Every other request. */
  var other: (RecordedRequest) -> MockResponse = { json(JsonObject(mapOf("message" to JsonPrimitive("Cannot ${it.method} ${it.url.encodedPath}"))), 404) }
  var beforeAck: (List<String>) -> MockResponse? = { null }
  val requests = CopyOnWriteArrayList<RecordedRequest>()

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
      "/api/sync/stream" -> {
        val body = body(request)
        streams.stream(
          body.getValue("types").jsonArray.map { it.jsonPrimitive.content }, body["reset"]?.jsonPrimitive?.content == "true",
        )
      }
      "/api/sync/ack" -> {
        val acks = body(request).getValue("acks").jsonArray.map { it.jsonPrimitive.content }
        beforeAck(acks) ?: MockResponse.Builder().code(204).build().also { streams.acked(acks) }
      }
      else -> other(request)
    }
  }

  override fun close() {
    super.close()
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
   * what lies behind the checkpoints.
   */
  class Model : Streams {
    private class Row(val type: String, val key: String, val data: JsonObject, val number: Int)

    private val rows = ArrayList<Row>()
    private var next = 1
    val checkpoints = LinkedHashMap<String, Int>()
    var pendingReset = false
    val streamed = CopyOnWriteArrayList<List<String>>()

    /** Given a body, what is really sent. */
    var transmit: (String) -> MockResponse = { lines(it) }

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

    @Synchronized
    override fun stream(types: List<String>, reset: Boolean): MockResponse {
      if (reset) {
        checkpoints.clear()
        pendingReset = false
      }
      val body = if (pendingReset) listOf(line("SyncResetV1", JsonObject(emptyMap()), "SyncResetV1|0")) else {
        rows.filter { it.number > (checkpoints[it.type] ?: 0) }.map { line(it.type, it.data, "${it.type}|${it.number}") } +
          line("SyncCompleteV1", JsonObject(emptyMap()), "SyncCompleteV1|$next")
      }
      streamed += body
      return transmit(body.joinToString(""))
    }

    @Synchronized
    override fun acked(acks: List<String>) {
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
