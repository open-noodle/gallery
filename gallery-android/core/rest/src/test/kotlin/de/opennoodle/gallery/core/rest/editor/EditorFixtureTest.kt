package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.core.rest.search.text
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import de.opennoodle.gallery.testing.check
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** One test per case of `fixtures/editor`: what the web computes for the same colours, looks, photos and crops. */
@RunWith(Parameterized::class)
class EditorFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = EditorRunner.check(case)

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("editor")
  }
}

/** Maps an `editor` step onto the Kotlin code; the formats are in `fixtures/README.md`. */
object EditorRunner : SuiteRunner {
  override val suite = "editor"
  override val supportedTags = setOf("fork")
  override val functions = setOf("adjustPixels", "look", "autoAdjust", "straightenZoom", "findStraighten", "guide", "tones")

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "adjustPixels" -> {
      val pixels = input.getValue("pixels").jsonArray.map { it.jsonPrimitive.int }.chunked(3) { (r, g, b) -> argb(r, g, b) }.toIntArray()
      val width = input.number("width").toInt()
      val region = input["region"]?.jsonArray?.map { it.jsonPrimitive.double }?.let { (x, y, w, h) -> CropBox(x, y, x + w, y + h) } ?: CropBox.Whole
      AdjustPixels(adjust(input.getValue("adjust").jsonObject), width, pixels.size / width, region).apply(pixels)
      JsonArray(pixels.flatMap { p -> listOf(p ushr 16 and 0xff, p ushr 8 and 0xff, p and 0xff).map(::JsonPrimitive) })
    }
    "look" -> wire(Look.entries.single { it.name.lowercase() == input.getValue("look").text() }.adjust(input.number("strength"), input.flag("invert")))
    "autoAdjust" -> wire(autoAdjust(pixels(input), input.flag("invert")))
    "straightenZoom" -> whole(Straighten.zoom(input.number("width"), input.number("height"), input.number("degrees")) * 1_000_000)
    "findStraighten" -> {
      val picture = input.getValue("picture").jsonObject
      val width = picture.number("width").toInt()
      val height = picture.number("height").toInt()
      Straighten.find(draw(picture.getValue("kind").text(), width, height, picture.number("lean")), width, height)?.let(::plain) ?: JsonNull
    }
    "guide" -> {
      val guide = CropGuide.entries.single { it.wire == input.getValue("guide").text() }
      JsonArray(guide.steps(input.number("width"), input.number("height")).map(::wire))
    }
    "tones" -> {
      val tones = Tones(pixels(input))
      val all = ToneChannel.entries.map { it.name.lowercase() to tones[it] } + ("brightness" to tones.brightness)
      buildJsonObject {
        for ((name, counts) in all) {
          val heights = Tones.heights(counts, Tones.highest(listOf(counts)))
          put(name, JsonArray(counts.indices.filter { counts[it] > 0 }.map { JsonArray(listOf(JsonPrimitive(it), JsonPrimitive(counts[it]), whole(heights[it] * 1000))) }))
        }
      }
    }
    else -> error("no function $fn")
  }

  /** `runs`: red, green, blue and how many of them. */
  private fun pixels(input: JsonObject): IntArray =
    input.getValue("runs").jsonArray.flatMap { run -> run.jsonArray.map { it.jsonPrimitive.int }.let { (r, g, b, n) -> List(n) { argb(r, g, b) } } }.toIntArray()

  private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.double

  private fun JsonObject.flag(name: String) = getValue(name).jsonPrimitive.boolean

  private fun argb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b

  private fun whole(value: Double) = JsonPrimitive(webRound(value).toInt())

  /** As JavaScript writes it: 3, not 3.0. */
  private fun plain(value: Double) = if (value == webRound(value)) JsonPrimitive(value.toInt()) else JsonPrimitive(value)

  private fun adjust(values: JsonObject): Adjust =
    Amount.entries.fold(Adjust(invert = "invert" in values)) { sum, amount -> values[amount.wire]?.let { sum.with(amount, it.jsonPrimitive.double) } ?: sum }

  private fun wire(adjust: Adjust) = buildJsonObject {
    for (amount in Amount.entries) if (adjust[amount] != 0.0) put(amount.wire, plain(adjust[amount]))
    if (adjust.invert) put("invert", true)
  }

  private fun wire(step: GuideStep): JsonArray {
    fun at(op: String, x: Double, y: Double) = JsonArray(listOf(JsonPrimitive(op), whole(x * 1000), whole(y * 1000)))
    return when (step) {
      is GuideStep.Move -> at("M", step.x, step.y)
      is GuideStep.Line -> at("L", step.x, step.y)
      is GuideStep.Arc -> at("A", step.x, step.y)
      GuideStep.Close -> JsonArray(listOf(JsonPrimitive("Z")))
    }
  }

  /** The formula of `draw` in `web/src/lib/gallery/edit/editor-fixture.ts`. */
  private fun draw(kind: String, width: Int, height: Int, lean: Double): IntArray {
    val c = cos(lean * PI / 180)
    val s = sin(lean * PI / 180)
    var noise = 1L
    return IntArray(width * height) { i ->
      noise = noise * 16_807 % 2_147_483_647
      val cx = i % width + 0.5 - width / 2.0
      val cy = i / width + 0.5 - height / 2.0
      val value = when (kind) {
        "horizon" -> 60 + 140 * (cy * c - cx * s + 0.5).coerceIn(0.0, 1.0)
        "walls" -> 60 + 140 * (abs((cx * c + cy * s + 4000) % 40 - 20) - 9.5).coerceIn(0.0, 1.0)
        "texture" -> (noise % 256).toDouble()
        else -> 128.0
      }
      webRound(value).toInt().let { argb(it, it, it) }
    }
  }
}
