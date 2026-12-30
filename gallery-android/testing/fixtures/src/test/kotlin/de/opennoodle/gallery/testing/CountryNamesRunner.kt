package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.CountryNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

/** Replays `fixtures/country_names`. */
object CountryNamesRunner : SuiteRunner {
  override val suite = "country_names"
  override val functions = setOf("codes", "untranslated", "shown", "placeLabel")

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

  private fun JsonObject.locale() = Locale.forLanguageTag(text("locale"))

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "codes" -> JsonObject(CountryNames.codes.mapValues { JsonPrimitive(it.value) })
    // Kept as it is stored, though it has a code.
    "untranslated" -> JsonArray(CountryNames.codes.keys.filter { it !in CountryNames.names(input.locale()) }.map(::JsonPrimitive))
    "shown" -> JsonPrimitive(CountryNames.shown(input.text("name"), input.locale()))
    "placeLabel" -> JsonPrimitive(CountryNames.placeLabel(input.text("label"), input.locale()))
    else -> error("unknown function $fn")
  }
}
