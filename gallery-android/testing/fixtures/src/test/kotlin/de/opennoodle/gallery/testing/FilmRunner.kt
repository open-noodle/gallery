package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.create.CollageSize
import de.opennoodle.gallery.core.model.create.Film
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Replays `fixtures/film`, which the web exports: seconds and parts in millionths, as whole numbers. */
object FilmRunner : SuiteRunner {
  override val suite = "film"
  override val functions = setOf("holdFor", "suggestShape", "fillsFrame", "shotsAt", "titleAt", "lightAt", "filmLength", "musicAt", "mostHolds", "clipOf", "linesOf")
  override val supportedTags = setOf("fork")

  private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double

  private fun JsonObject.int(key: String) = getValue(key).jsonPrimitive.int

  private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

  private fun size(value: JsonElement) = value.jsonArray.map { it.jsonPrimitive.double }.let { (width, height) -> CollageSize(width, height) }

  private fun ints(input: JsonObject, key: String) = input.getValue(key).jsonArray.map { it.jsonPrimitive.int }

  private fun film(input: JsonObject) = Film(ints(input, "holds"), input.number("hold"))

  private fun whole(value: Double) = JsonPrimitive(Math.round(value * 1_000_000))

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "holdFor" -> {
      val beat = input["track"]?.jsonObject?.let { Film.Beat(it.number("bpm"), it.int("beats"), it.int("samples")) }
      whole(Film.Pace.entries.first { it.name.lowercase() == input.text("pace") }.hold(beat))
    }
    "suggestShape" -> JsonPrimitive(Film.Shape.suggested(input.getValue("photos").jsonArray.map(::size)).id)
    "fillsFrame" -> JsonPrimitive(Film.fills(size(input.getValue("frame")), size(input.getValue("photo"))))
    "shotsAt" -> JsonArray(film(input).shots(input.number("time")).map { JsonArray(listOf(JsonPrimitive(it.index), whole(it.zoom), whole(it.opacity), whole(it.at))) })
    "titleAt" -> whole(film(input).title(input.number("time")))
    "lightAt" -> whole(film(input).light(input.number("time")))
    "filmLength" -> whole(film(input).length)
    "musicAt" -> whole(film(input).music(input.number("time"), ints(input, "heard")))
    "mostHolds" -> JsonPrimitive(Film.Clip.most(input.number("seconds"), input.number("hold")))
    "clipOf" -> {
      val choice = Film.ClipChoice(input["start"]?.jsonPrimitive?.double, input["chosen"]?.jsonPrimitive?.int)
      val clip = Film.Clip.of(choice, input.number("seconds"), input.number("hold"))
      JsonArray(listOf(whole(clip.start), JsonPrimitive(clip.holds), whole(clip.room)))
    }
    // Every sign is one wide.
    "linesOf" -> JsonArray(
      Film.lines(input.text("text"), input.number("width")) { it.codePointCount(0, it.length).toDouble() }.map(::JsonPrimitive),
    )
    else -> error("unknown function $fn")
  }
}
