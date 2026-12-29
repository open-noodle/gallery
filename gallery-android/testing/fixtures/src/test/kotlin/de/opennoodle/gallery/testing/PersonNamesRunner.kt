package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.isSameName
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Replays `fixtures/person_names`. */
object PersonNamesRunner : SuiteRunner {
  override val suite = "person_names"
  override val functions = setOf("isSameName")

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "isSameName" -> buildJsonObject { put("same", isSameName(input.getValue("a").jsonPrimitive.content, input.getValue("b").jsonPrimitive.content)) }
    else -> error("unknown function $fn")
  }
}
