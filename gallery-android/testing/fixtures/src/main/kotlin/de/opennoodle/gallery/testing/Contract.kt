package de.opennoodle.gallery.testing

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import org.junit.rules.ExternalResource
import java.io.File

/**
 * One recorded request and the response the real server gave (`mobile/test/fixtures/{search,cleanup}_contract/README.md`).
 * [body] is null when the file has no `body` key; a JSON null body is [kotlinx.serialization.json.JsonNull], a different thing.
 */
data class ContractFixture(
  val name: String,
  val method: String,
  val path: String,
  val query: Map<String, List<String>>?,
  val body: JsonElement?,
  val status: Int,
  val responseBody: JsonElement?,
)

object ContractFixtures {
  /** Every `*.json` in [dir], in file-name order (the order a script fixture set is meant to be served in). */
  fun load(dir: File, include: (String) -> Boolean = { true }): List<ContractFixture> =
    (dir.listFiles { f -> f.isFile && f.extension == "json" } ?: error("no contract fixtures in $dir"))
      .sortedBy { it.name }
      .filter { include(it.nameWithoutExtension) }
      .map { file ->
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        val request = root.getValue("request").jsonObject
        val response = root.getValue("response").jsonObject
        ContractFixture(
          name = file.nameWithoutExtension,
          method = request.getValue("method").jsonPrimitive.content,
          path = request.getValue("path").jsonPrimitive.content,
          query = request["query"]?.jsonObject?.mapValues { (_, v) -> if (v is JsonArray) v.map(::text) else listOf(text(v)) },
          body = request["body"],
          status = response.getValue("status").jsonPrimitive.int,
          responseBody = response["body"],
        )
      }

  // Dart interpolates `'$v'`: a number or bool reads as its JSON text.
  private fun text(v: JsonElement): String = (v as JsonPrimitive).content
}

/** The strict matching rule of the README, the same as the Dart loopback servers' `ContractFixture.matches`. */
object ContractMatch {
  /** [requestBody] is null when the request carried none. */
  fun matches(
    fixture: ContractFixture,
    method: String,
    path: String,
    query: Map<String, List<String>>,
    requestBody: JsonElement?,
  ): Boolean {
    if (method != fixture.method || path != fixture.path) return false
    if (query != (fixture.query ?: emptyMap<String, List<String>>())) return false
    // A fixture with a body needs a request with one (a JSON null is a body); a fixture without one needs none.
    if (fixture.body == null) return requestBody == null
    return requestBody != null && jsonEquals(requestBody, fixture.body)
  }

  /** Deep equality as Dart's `DeepCollectionEquality`: object key order is free, array order is not, `1` equals `1.0`. */
  fun jsonEquals(a: JsonElement, b: JsonElement): Boolean = when {
    a is JsonObject && b is JsonObject -> a.keys == b.keys && a.all { (k, v) -> jsonEquals(v, b.getValue(k)) }
    a is JsonArray && b is JsonArray -> a.size == b.size && a.indices.all { jsonEquals(a[it], b[it]) }
    a is JsonNull || b is JsonNull -> a is JsonNull && b is JsonNull
    a is JsonPrimitive && b is JsonPrimitive -> when {
      a.isString || b.isString -> a.isString && b.isString && a.content == b.content
      else -> {
        val x = a.content.toBigDecimalOrNull()
        val y = b.content.toBigDecimalOrNull()
        if (x != null && y != null) x.compareTo(y) == 0 else a.content == b.content
      }
    }
    else -> false
  }
}

/**
 * Answers only what a fixture recorded. [once] is the cleanup rule (a fixture answers one request, in file order); without
 * it the first matching file answers every time (search). A request nothing matches gets 599 and is listed in [unmatched].
 */
class ContractDispatcher(private val fixtures: List<ContractFixture>, private val once: Boolean) : Dispatcher() {
  private val lock = Any()
  private val used = mutableSetOf<ContractFixture>()
  private val _requests = mutableListOf<String>()
  private val _unmatched = mutableListOf<String>()
  private val _served = mutableListOf<String>()

  /** Every request received, as `METHOD /path`. */
  val requests: List<String> get() = synchronized(lock) { _requests.toList() }

  /** Requests no (unserved) fixture matched, with their query and body. */
  val unmatched: List<String> get() = synchronized(lock) { _unmatched.toList() }

  /** Names of the fixtures served, in order. */
  val served: List<String> get() = synchronized(lock) { _served.toList() }

  override fun dispatch(request: RecordedRequest): MockResponse {
    val url = request.url
    val query = linkedMapOf<String, MutableList<String>>()
    for (i in 0 until url.querySize) {
      val name = url.queryParameterName(i)
      val value = url.queryParameterValue(i)
      // Dart's query parser skips an empty segment (`?`, `a=1&&b=2`); OkHttp reports it as a nameless pair.
      if (name.isEmpty() && value == null) continue
      query.getOrPut(name) { mutableListOf() }.add(value ?: "")
    }
    val path = url.encodedPath
    val raw = request.body?.utf8().orEmpty()
    var invalid = false
    val body: JsonElement? = if (raw.isEmpty()) null else try {
      Json.parseToJsonElement(raw)
    } catch (_: SerializationException) {
      invalid = true // the Dart servers leave such a request hanging; here it is unmatched, so the test fails
      null
    }
    synchronized(lock) {
      _requests += "${request.method} $path"
      val fixture = if (invalid) null else fixtures.firstOrNull { (!once || it !in used) && ContractMatch.matches(it, request.method, path, query, body) }
      if (fixture == null) {
        _unmatched += "${request.method} $path query=$query body=${if (invalid) "not JSON: $raw" else raw}"
        return MockResponse(599, Headers.EMPTY, "")
      }
      used += fixture
      _served += fixture.name
      // A 204 has no body; every other answer is the recorded JSON.
      if (fixture.status == 204) return MockResponse(204, Headers.EMPTY, "")
      return MockResponse(fixture.status, Headers.headersOf("Content-Type", "application/json; charset=utf-8"), (fixture.responseBody ?: JsonNull).toString())
    }
  }

  /** Fails when a request went unmatched. */
  fun verify() {
    val u = unmatched
    if (u.isNotEmpty()) throw AssertionError("${u.size} request(s) matched no contract fixture:\n" + u.joinToString("\n") { "  $it" })
  }
}

/** A running contract server; as a rule it also fails the test after it if any request went unmatched. */
class ContractServer(fixtures: List<ContractFixture>, once: Boolean) : ExternalResource() {
  val dispatcher = ContractDispatcher(fixtures, once)
  private val server = MockWebServer()

  /** `http://127.0.0.1:port/api`, the base the apps' endpoint carries; fixture paths include the `/api` prefix. */
  val endpoint: String get() = server.url("/api").toString().removeSuffix("/")

  fun start() {
    server.dispatcher = dispatcher
    server.start()
  }

  override fun before() = start()

  /** Stops the server without judging the requests; [after] is stop plus [ContractDispatcher.verify]. */
  fun stop() = server.close()

  override fun after() {
    stop()
    dispatcher.verify()
  }

  companion object {
    private val dir: File get() = File(requireNotNull(System.getProperty("gallery.contracts.dir")) { "gallery.contracts.dir is not set" })

    fun search(include: (String) -> Boolean = { true }) =
      ContractServer(ContractFixtures.load(File(dir, "search_contract"), include), once = false)

    fun cleanup(include: (String) -> Boolean = { true }) =
      ContractServer(ContractFixtures.load(File(dir, "cleanup_contract"), include), once = true)
  }
}
