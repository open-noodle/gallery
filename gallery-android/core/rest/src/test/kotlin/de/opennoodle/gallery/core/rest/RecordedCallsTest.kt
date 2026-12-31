package de.opennoodle.gallery.core.rest

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every call recorded from a Gallery server (`contracts/`) against the description of the server in this repository. An Immich update that
 * takes away an address, a field the app sends or reads, or asks for a new one fails here with the operation's name. The answers are
 * read by hand, so nothing else would say so. Both apps make these calls.
 */
class RecordedCallsTest {
  private val spec = Json.parseToJsonElement(File(System.getProperty("gallery.openapi")).readText()).jsonObject
  private val schemas = spec.getValue("components").jsonObject.getValue("schemas").jsonObject

  /** The differences there are, and why each does no harm. One that no longer occurs has to go. */
  private val reviewed = listOf(
    // Immich 4 pins albums, and a server that has pinning always says it. Read as "no" where it is absent.
    listOf("GET /albums/{id}", "PATCH /albums/{id}", "POST /albums", "PUT /albums/{id}/users", "GET /shared-links [].album").map { "$it is answered now: isPinned" },
    // Gone with Immich 4; neither app reads them.
    listOf(
      "GET /assets/{id}", "GET /view/folder []", "POST /search/metadata .assets.items[]", "GET /shared-links [].assets[]", "POST /shared-links .assets[]",
      "PATCH /shared-links/{id} .assets[]",
    ).map { "$it is answered no more: resized" },
    listOf("GET /server/features is answered no more: backups"),
    // Part of a picture's address so that a picture made again is not taken from a cache. The server ignores them.
    listOf("c", "v").map { "GET /assets/{id}/depth is not taken: ?$it" },
  ).flatten().toSet()

  @Test
  fun `the server still has every recorded call, with the fields it had`() {
    val calls = File(System.getProperty("gallery.contracts")).walkTopDown()
      .filter { it.extension == "json" && it.parentFile.name == "gallery" && it.name != "world.json" }
      .map { Json.parseToJsonElement(it.readText()).jsonObject }.toList()
    assertTrue("${calls.size} recorded", calls.size > 200)
    val found = calls.flatMap(::differences).toSortedSet()
    assertEquals("not reviewed", "", (found - reviewed).joinToString("\n"))
    assertEquals("reviewed, and not found any more", emptyList<String>(), (reviewed - found).toList())
  }

  private fun differences(call: JsonObject): Set<String> {
    val request = call.getValue("request").jsonObject
    val response = call.getValue("response").jsonObject
    val method = request.getValue("method").jsonPrimitive.content
    val sent = request.getValue("path").jsonPrimitive.content.removePrefix("/api")
    val (path, operation) = find(method, sent) ?: return setOf("$method ${sent.replace(ID, "{id}")} is gone")
    // What a server refused says nothing about its fields.
    if (response.getValue("status").jsonPrimitive.content.toInt() !in 200..299) return emptySet()
    val found = LinkedHashSet<String>()
    val query = operation["parameters"]?.jsonArray.orEmpty().map { it.jsonObject }.filter { it.getValue("in").jsonPrimitive.content == "query" }
    val asked = (request["query"] as? JsonObject)?.keys.orEmpty()
    fun name(parameter: JsonObject) = parameter.getValue("name").jsonPrimitive.content
    (asked - query.map(::name).toSet()).forEach { found += "is not taken: ?$it" }
    query.filter { it["required"]?.jsonPrimitive?.content == "true" && name(it) !in asked }.forEach { found += "has to be sent now: ?${name(it)}" }
    val body = request["body"]
    if (body is JsonObject) schemaOf(operation["requestBody"])?.let { compare(it, body, "", found, gone = "is not taken", new = "has to be sent now") }
    val answer = operation.getValue("responses").jsonObject.filterKeys { it.startsWith("2") }.values.firstNotNullOfOrNull(::schemaOf)
    response["body"]?.takeIf { it !is JsonNull }?.let { if (answer != null) compare(answer, it, "", found, gone = "is answered no more", new = "is answered now") }
    return found.mapTo(LinkedHashSet()) { "$method $path $it" }
  }

  /** The most literal of the paths that fit, with its operation. */
  private fun find(method: String, sent: String): Pair<String, JsonObject>? {
    val parts = sent.trim('/').split('/')
    return spec.getValue("paths").jsonObject.entries.mapNotNull { (path, methods) ->
      val names = path.trim('/').split('/')
      val fits = names.size == parts.size && names.zip(parts).all { (name, part) -> name == part || name.startsWith("{") }
      methods.jsonObject[method.lowercase()]?.takeIf { fits }?.let { path to it.jsonObject }
    }.minByOrNull { (path, _) -> path.count { it == '{' } }
  }

  private fun schemaOf(content: JsonElement?): JsonObject? =
    ((((content as? JsonObject)?.get("content") as? JsonObject)?.get("application/json") as? JsonObject)?.get("schema") as? JsonObject)

  /** Through references and "or null": the one thing it may be, or each of several. */
  private fun kinds(schema: JsonObject): List<JsonObject> {
    schema["\$ref"]?.let { return kinds(schemas.getValue(it.jsonPrimitive.content.substringAfterLast('/')).jsonObject) }
    for (list in listOf("allOf", "anyOf", "oneOf")) {
      val some = schema[list]?.jsonArray?.map { it.jsonObject }?.filter { it["type"]?.toString() != "\"null\"" } ?: continue
      check(list != "allOf" || some.size == 1) { "a schema of several parts, which this does not put together: $schema" }
      return some.flatMap(::kinds)
    }
    return listOf(schema)
  }

  /** Of several kinds, the one [value] differs from least. */
  private fun compare(schema: JsonObject, value: JsonElement, at: String, found: MutableSet<String>, gone: String, new: String) {
    found += kinds(schema).map { kind -> LinkedHashSet<String>().also { compareTo(kind, value, at, it, gone, new) } }.minByOrNull { it.size }.orEmpty()
  }

  private fun compareTo(schema: JsonObject, value: JsonElement, at: String, found: MutableSet<String>, gone: String, new: String) {
    if (value is JsonArray) {
      val items = schema["items"] as? JsonObject ?: return
      for (item in value) compare(items, item, "$at[]", found, gone, new)
    }
    if (value !is JsonObject) return
    val fields = schema["properties"]?.jsonObject ?: return
    for ((name, inner) in value) {
      val field = fields[name]
      if (field == null) found += "$at $gone: $name".trim() else compare(field.jsonObject, inner, "$at.$name", found, gone, new)
    }
    for (name in schema["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }) if (name !in value) found += "$at $new: $name".trim()
  }

  private companion object {
    val ID = Regex("[0-9a-f]{8}-[0-9a-f-]{27}")
  }
}
