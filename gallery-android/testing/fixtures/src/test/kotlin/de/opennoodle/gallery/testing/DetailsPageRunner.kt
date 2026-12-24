package de.opennoodle.gallery.testing

import de.opennoodle.gallery.core.model.viewer.DetailsPage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToInt

/** Replays `fixtures/details_page`. Every answer in it is a whole number: another one fails, rather than being rounded to it. */
object DetailsPageRunner : SuiteRunner {
  override val suite = "details_page"
  override val functions = setOf("page", "rest")

  private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.float

  private fun whole(value: Float): JsonPrimitive = JsonPrimitive(value.roundToInt()).also { check(abs(value - it.float) < .01f) { "$value is no whole number" } }

  override fun run(fn: String, input: JsonObject): JsonElement {
    val page = DetailsPage(input.number("window"), input.number("picture"))
    // In pixels it is the same page, so many times larger.
    val large = DetailsPage(page.window * PIXELS, page.picture * PIXELS, PIXELS)
    return when (fn) {
      "page" -> buildJsonObject {
        put("begin", whole(page.begin))
        put("stop", whole(page.stop))
        put("least", whole(page.least))
        check(listOf(large.begin, large.stop, large.least) == listOf(page.begin, page.stop, page.least).map { it * PIXELS }) { "$large" }
      }
      "rest" -> buildJsonObject {
        val (at, speed, end) = listOf("at", "speed", "end").map { input.number(it) }
        val rest = page.rest(at, speed, end)
        put("rest", rest?.let(::whole) ?: JsonNull)
        check(large.rest(at * PIXELS, speed * PIXELS, end * PIXELS) == rest?.let { it * PIXELS }) { "$large" }
      }
      else -> error("unknown function $fn")
    }
  }

  private const val PIXELS = 2f
}
