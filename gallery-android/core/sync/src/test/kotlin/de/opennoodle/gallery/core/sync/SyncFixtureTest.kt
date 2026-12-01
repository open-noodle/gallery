package de.opennoodle.gallery.core.sync

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.util.Base64

/** Every stream recorded from the Flutter app, into this one: the same requests, acknowledgements and tables (fixtures/sync). */
@RunWith(Parameterized::class)
class SyncFixtureTest(private val scenario: String) {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun replay() = runBlocking {
    val dir = fixtures.resolve(scenario)
    val file = Json.parseToJsonElement(dir.resolve("scenario.json").readText()).jsonObject
    val names = Names()
    val facts = file.getValue("server").jsonObject
    SyncServerModel(names.id(file.getValue("currentUserId").jsonPrimitive.content)).start().use { server ->
      facts.getValue("version").jsonPrimitive.content.split('.').map { it.toInt() }.let { server.version = Triple(it[0], it[1], it[2]) }
      server.syncRequestTypes = (facts["syncRequestTypes"] as? JsonArray)?.map { it.jsonPrimitive.content }
      Rig(folder.root, server.address, RemoteId.parse(server.userId)!!).use { rig ->
        for ((i, sync) in file.getValue("syncs").jsonArray.map { it.jsonObject }.withIndex()) {
          val where = "$scenario, sync ${i + 1}"
          val bodies = sync.getValue("streams").jsonArray.map { names.translate(dir.resolve(it.jsonPrimitive.content).readText()) }
          val script = SyncServerModel.Script(bodies.map(SyncServerModel::lines))
          server.streams = script
          val result = rig.sync()
          val expected = expectation(scenario, i, sync, bodies)
          assertEquals("$where: complete", expected.complete, result is SyncResult.Complete)
          assertEquals("$where: types", expected.requests.map { it.first }, script.asked.map { it.types })
          assertEquals("$where: acks", expected.requests.map { it.second }, script.asked.map { it.acks.toList() })
          // Compared after the next complete sync: the stale rows are still there (4.4, rule 6).
          if (!expected.compareTables) continue
          val tables = rig.tables({ names.of(it) }, names::bytes).mapValues { (_, rows) -> rows.jsonArray.map { it.canonical() } }
          assertEquals("$where: tables", expected.tables.keys, tables.keys)
          for ((table, rows) in expected.tables) assertEquals("$where: $table", rows, tables[table])
        }
      }
    }
  }

  private class Expectation(
    val complete: Boolean,
    val requests: List<Pair<List<String>, List<String>>>,
    val tables: Map<String, List<JsonElement>>,
    val compareTables: Boolean,
  )

  /** What the recording says, changed where a tag of it says this app differs, as fixtures/sync/README.md lists it. */
  private fun expectation(scenario: String, sync: Int, recorded: JsonObject, bodies: List<String>): Expectation {
    val expected = recorded.getValue("expected").jsonObject
    val tags = recorded.getValue("tags").jsonArray.map { it.jsonPrimitive.content }
    val requests = expected.getValue("requests").jsonArray.map { it.jsonObject }.map { request ->
      request.getValue("types").jsonArray.map { it.jsonPrimitive.content } to
        request.getValue("acks").jsonArray.map { it.jsonPrimitive.content }
    }
    val tables = expected.getValue("tables").jsonObject
      .mapValues { (_, table) -> table.jsonObject.getValue("rows").jsonArray.map { it.canonical() } }
      .filterValues { it.isNotEmpty() }
    // Rule 5: no SyncCompleteV1, no success, whatever the recording says.
    val complete = expected.getValue("returned").jsonPrimitive.content == "true" && "\"SyncCompleteV1\"" in bodies.last()
    val plain = Expectation(complete, requests, tables, "flutter-only" !in tags)
    val differs = tags.filter { it == "native-differs" || it == "native-undefined" }
    return when {
      differs.isEmpty() -> plain
      // Rule 2: its memory link is stored, not parked.
      scenario == "incomplete_stream" -> Expectation(false, requests, tables + ("memory_asset" to links("memory-1", "asset-1")), true)
      // Rule 6: the old rows stay.
      scenario == "reset_stream_incomplete" && sync == 1 -> Expectation(false, requests, tables, false)
      // Rule 2: a link is stored as it arrives, with or without its memory.
      scenario == "memory_links_before_memories" ->
        Expectation(true, requests, tables + ("memory_asset" to tables.getValue("memory_asset") + links("memory-never", "asset-1")), true)
      // Rule 3: what this version cannot read is held back and everything else goes on.
      scenario == "unknown_entity_type" -> Expectation(false, listOf(requests.single().first to listOf("AuthUserV2|1", "UserV1|2")), known(scenario), true)
      else -> error("$scenario, sync ${sync + 1} is tagged $differs: say here what this app does instead")
    }
  }

  private fun links(memory: String, asset: String): List<JsonElement> =
    listOf(JsonObject(mapOf("asset_id" to JsonPrimitive(asset), "memory_id" to JsonPrimitive(memory))))

  /** The rows of the lines that can be read, from the scenario that records the same lines and nothing else. */
  private fun known(scenario: String): Map<String, List<JsonElement>> {
    val lines = fixtures.resolve(scenario).resolve("sync-1-stream-1.ndjson").readLines().map { Json.parseToJsonElement(it).jsonObject }
    val users = lines.filter { it.getValue("type").jsonPrimitive.content == "UserV1" }.map { it.getValue("data").jsonObject }
    val basics = Json.parseToJsonElement(fixtures.resolve("fresh_sync_basics/scenario.json").readText()).jsonObject
    val tables = basics.getValue("syncs").jsonArray[0].jsonObject.getValue("expected").jsonObject.getValue("tables").jsonObject
    fun rows(table: String, ids: Set<String>) = tables.getValue(table).jsonObject.getValue("rows").jsonArray
      .filter { it.jsonObject.getValue("id").jsonPrimitive.content in ids }.map { it.canonical() }
    return mapOf("auth_user" to rows("auth_user", setOf("user-1")), "user" to rows("user", users.map { it.getValue("id").jsonPrimitive.content }.toSet()))
  }

  /** Recorded ids are words; here they are UUIDs. So are some checksums, which become bytes that name them. */
  private class Names {
    private val words = HashMap<RemoteId, String>()

    fun id(word: String): String = SyncServerModel.id(word).also { words[RemoteId.parse(it)!!] = word }

    fun of(id: RemoteId) = words[id] ?: "$id"

    fun bytes(bytes: ByteArray) =
      if (bytes[0] == 0.toByte()) String(bytes, 1, bytes.size - 1) else Base64.getEncoder().encodeToString(bytes)

    fun translate(body: String): String = body.lines().filter { it.isNotEmpty() }.joinToString("") { line ->
      val json = Json.parseToJsonElement(line).jsonObject
      val data = json.getValue("data").jsonObject.mapValues { (name, value) ->
        when {
          value !is JsonPrimitive || value is JsonNull || !value.isString -> value
          name == "id" || (name.endsWith("Id") && name != "oauthId") -> JsonPrimitive(id(value.content))
          name == "checksum" || name == "thumbhash" -> JsonPrimitive(base64(value.content))
          else -> value
        }
      }
      "${JsonObject(json + ("data" to JsonObject(data)))}\n"
    }

    private fun base64(text: String) = try {
      Base64.getDecoder().decode(text)
      text
    } catch (_: IllegalArgumentException) {
      Base64.getEncoder().encodeToString(byteArrayOf(0) + text.toByteArray())
    }
  }

  /** Numbers by value and keys in order, so that 1.0 is 1 and a map equals itself. */
  private fun JsonElement.canonical(): JsonElement = when (this) {
    is JsonObject -> JsonObject(toSortedMap().mapValues { it.value.canonical() })
    is JsonArray -> JsonArray(map { it.canonical() })
    is JsonPrimitive -> if (!isString && doubleOrNull != null) JsonPrimitive(double) else this
  }

  companion object {
    private val fixtures = File(System.getProperty("gallery.fixtures"), "sync")

    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun scenarios(): List<Array<Any>> = fixtures.listFiles()!!.filter { it.resolve("scenario.json").exists() }.sorted()
      .map { arrayOf<Any>(it.name) }.also { assertTrue("${it.size} scenarios", it.size >= 21) }
  }
}
