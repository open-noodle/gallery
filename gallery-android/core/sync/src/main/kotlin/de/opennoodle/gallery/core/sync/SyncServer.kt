package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.api.LogLevel
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.http.Most
import de.opennoodle.gallery.core.http.ServerConnection
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.http.ServerUnavailable
import de.opennoodle.gallery.core.http.refusal
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.ServerKind
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.model.Session
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import java.io.IOException
import java.time.Duration

/**
 * Consecutive lines of one type, decoded. Written together, then acknowledged with [acks]: the newest ack of each entity type
 * they name. Empty where the server must not take this as received. [held] are the types that were held back so far in the
 * stream, because a line of theirs could not be read.
 */
internal class Run(val entity: SyncEntity, val changes: List<Change>, val acks: Map<String, String>, val held: Set<String>)

/** The server's side of a sync, for one session. */
internal class SyncServer(
  private val connection: ServerConnection,
  private val session: Session,
  private val log: (LogLevel, String) -> Unit,
  private val limits: Limits = Limits(),
) {
  class Limits(
    /** A run is cut here, so that memory stays bounded and a slow connection makes progress. */
    val lines: Int = 5_000,
    val bytes: Int = 4_000_000,
    /** The server may think for minutes before the next line. After this much silence it is asked whether it is still there. */
    val doubtAfter: Long = 15_000,
  )

  private val transport = connection.transport(session)

  suspend fun version(): JsonObject = get("version")

  suspend fun features(): JsonObject = get("features")

  private suspend fun get(what: String): JsonObject =
    parse(transport.execute(ApiRequest("GET", listOf("server", what), most = Most.ONE))) ?: throw AppException(AppError.Unreachable)

  suspend fun ack(acks: Collection<String>) {
    val body = JsonObject(mapOf("acks" to JsonArray(acks.map(::JsonPrimitive))))
    transport.execute(ApiRequest("POST", listOf("sync", "ack"), body = body.toString()))
  }

  /**
   * One stream. The next run is read while one is being written, and no further: the server waits with us. Ends when the
   * server ends it, and fails with an [IOException] or [AppException], after the runs that arrived whole.
   */
  fun stream(types: List<SyncRequest>, reset: Boolean): Flow<Run> = results(types, reset).map { it.getOrThrow() }

  /** A failure is a last element: a flow that throws cancels its collector, in the middle of the run it was writing. */
  private fun results(types: List<SyncRequest>, reset: Boolean): Flow<Result<Run>> = channelFlow {
    val body = buildJsonObject {
      put("types", JsonArray(types.map { JsonPrimitive(it.name) }))
      if (reset) put("reset", JsonPrimitive(true))
    }
    val request = connection.request(session, listOf("sync", "stream"))
      .header("Accept", "application/jsonlines+json").post(body.toString().toRequestBody(JSON)).build()
    val call = client.newCall(request)
    val silence = Silence(call)
    val watch = launch(start = CoroutineStart.UNDISPATCHED) { silence.watch() }
    try {
      call.execute().use { response ->
        if (!response.isSuccessful) throw AppException(errorFor(response.code, response.refusal()))
        silence.watchReading { read(response.body.source(), it) }
      }
    } catch (e: IOException) {
      ensureActive()
      send(Result.failure(if (e is ServerUnavailable) AppException(e.error, e) else e))
    } catch (e: AppException) {
      send(Result.failure(e))
    } finally {
      watch.cancel()
    }
  }.buffer(Channel.RENDEZVOUS).flowOn(Dispatchers.IO)

  // The pauses between two lines are ours to judge.
  private val client = connection.client.newBuilder().readTimeout(Duration.ZERO).build()

  private inner class Silence(private val call: Call) {
    @Volatile private var since: Long? = null

    /** Ends only by being cancelled, and then ends the call: a blocked read knows nothing of coroutines. */
    suspend fun watch() {
      try {
        while (true) {
          delay(limits.doubtAfter)
          val silent = since?.let { System.nanoTime() / 1_000_000 - it } ?: 0
          if (silent >= limits.doubtAfter && !connection.check()) call.cancel()
        }
      } finally {
        call.cancel()
      }
    }

    suspend fun watchReading(block: suspend (line: (BufferedSource) -> String?) -> Unit) = block { source ->
      since = System.nanoTime() / 1_000_000
      try {
        source.line()
      } finally {
        since = null
      }
    }
  }

  private suspend fun ProducerScope<Result<Run>>.read(source: BufferedSource, next: (BufferedSource) -> String?) {
    val runs = Runs()
    val failure = try {
      while (true) {
        val line = next(source) ?: break
        if (line.isNotEmpty()) runs.add(line)?.let { send(Result.success(it)) }
      }
      null
    } catch (e: IOException) {
      e
    } catch (e: SerializationException) {
      // Not a line of this server's. Whatever follows cannot be trusted either.
      IOException("a line that is no JSON", e)
    }
    // What came whole is kept, or a connection that always breaks would never get anywhere.
    ensureActive()
    runs.take()?.let { send(Result.success(it)) }
    if (failure != null) throw failure
  }

  private inner class Runs {
    private var entity: SyncEntity? = null
    private var changes = ArrayList<Change>()
    private var acks = LinkedHashMap<String, String>()
    private var bytes = 0
    private val held = HashSet<String>()

    /** The run before, when [line] is not part of it. */
    fun add(line: String): Run? {
      if (ServerJson.isTooDeep(line)) return hold(ServerJson.typeOf(line) ?: throw SerializationException("too deep"))
      val json = ServerJson.parse(line) as? JsonObject ?: throw SerializationException("not an object")
      val type = (json["type"] as? JsonPrimitive)?.contentOrNull ?: throw SerializationException("no type")
      val ack = (json["ack"] as? JsonPrimitive)?.contentOrNull
      val entity = SyncEntity.of(type)
      val change = if (entity == null) null else read(entity, json["data"] as? JsonObject ?: JsonObject(emptyMap()))
      if (change == null) return hold(type)
      val done = if (entity != this.entity || changes.size >= limits.lines || bytes >= limits.bytes) take() else null
      this.entity = entity
      changes += change
      bytes += line.length
      val acked = ack?.substringBefore('|')
      // Without every type the sync is not complete for the server: it must not forget the deletes of the held ones.
      if (ack != null && acked !in held && type !in held && (entity != SyncEntity.SyncCompleteV1 || held.isEmpty())) {
        acks.remove(acked)
        acks[acked!!] = ack
      }
      return done
    }

    /** The server keeps it for a version that can read it: nothing of this type is acknowledged from here on. */
    private fun hold(type: String): Run? {
      if (type.length > LONGEST_TYPE || held.size > MOST_TYPES) throw SerializationException("no type of a server's")
      if (held.add(type)) log(LogLevel.Error, "held back: $type")
      return take()
    }

    private fun read(entity: SyncEntity, data: JsonObject): Change? = try {
      entity.read(Payload(data))
    } catch (e: Undecodable) {
      log(LogLevel.Error, "unreadable $entity: ${e.message}")
      null
    }

    fun take(): Run? {
      val run = entity?.let { Run(it, changes, acks, held.toSet()) }
      entity = null
      changes = ArrayList()
      acks = LinkedHashMap()
      bytes = 0
      return run
    }
  }

  companion object {
    private val JSON = "application/json".toMediaType()
    private const val LONGEST_LINE = 16_000_000L
    private const val LONGEST_TYPE = 100
    private const val MOST_TYPES = 200

    /** A line that the end of the stream cut off is no line. */
    private fun BufferedSource.line(): String? {
      val end = indexOf('\n'.code.toByte(), 0, LONGEST_LINE)
      if (end < 0) {
        if (request(LONGEST_LINE)) throw IOException("an endless line")
        return null
      }
      return readUtf8(end).removeSuffix("\r").also { skip(1) }
    }

    fun parse(text: String): JsonObject? = ServerJson.parseOrNull(text) as? JsonObject

    private fun errorFor(code: Int, body: String): AppError = when (code) {
      401 -> AppError.Unauthorized
      403 -> AppError.Forbidden
      in 400..499 -> AppError.Validation(ServerText.lines((parse(body)?.get("message") as? JsonPrimitive)?.contentOrNull))
      else -> AppError.Unreachable
    }

    fun facts(version: JsonObject, features: JsonObject?): SyncServerFacts? {
      fun number(name: String) = (version[name] as? JsonPrimitive)?.intOrNull
      val declared = (features?.get("syncRequestTypes") as? JsonArray)?.mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull }
      return SyncServerFacts(
        number("major") ?: return null, number("minor") ?: return null, number("patch") ?: return null, number("featureLevel") ?: 0, declared,
        ServerKind.of(features != null, declared, (features?.get("peopleStatistics") as? JsonPrimitive)?.booleanOrNull),
      )
    }
  }
}
