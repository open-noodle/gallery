package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.core.rest.search.text
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.abs

/** One test per case of `fixtures/portrait`: what the web computes and the server draws of the same photos and depth maps. */
@RunWith(Parameterized::class)
class PortraitFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn}"
    assertTrue(where, step.fn in PortraitRunner.functions && case.tags.all { it in PortraitRunner.supportedTags })
    val actual = PortraitRunner.run(step.fn, step.input)
    if (step.fn != "drawPortrait") return@forEachIndexed assertEquals(where, step.expected, actual)
    val drawn = actual.jsonArray.map { it.jsonPrimitive.int }
    val expected = step.expected.jsonArray.map { it.jsonPrimitive.int }
    assertEquals(where, expected.size, drawn.size)
    // A shade can round the other way.
    assertTrue("$where: ${drawn.zip(expected).maxOf { (a, b) -> abs(a - b) }}", drawn.zip(expected).all { (a, b) -> abs(a - b) <= 1 })
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("portrait")
  }
}

/** Maps a `portrait` step onto the Kotlin code; the formats are in `fixtures/README.md`. */
object PortraitRunner : SuiteRunner {
  override val suite = "portrait"
  override val supportedTags = setOf("fork")
  override val functions = setOf("drawPortrait", "findAim", "depthAt", "unstraightened", "aperture")

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "drawPortrait" -> draw(input)
    "findAim" -> {
      val faces = input.getValue("faces").jsonArray.map { face ->
        val (left, top, right, bottom) = face.jsonArray.map { it.jsonPrimitive.double / 100 }
        CropBox(left, top, right, bottom)
      }
      val aim = PortraitAim.of(depth(input), faces)
      JsonArray(listOf(JsonPrimitive(aim.focus.toInt()), whole(aim.lightX), whole(aim.lightY), whole(aim.lightSize)))
    }
    "depthAt" -> JsonPrimitive(depth(input).near(input.number("x"), input.number("y")).toInt())
    "unstraightened" -> {
      val (x, y) = Straighten.undo(input.number("x"), input.number("y"), input.number("width"), input.number("height"), input.number("degrees"))
      JsonArray(listOf(whole(x), whole(y)))
    }
    "aperture" -> JsonPrimitive(Portrait.aperture(input.number("blur")))
    else -> error("no function $fn")
  }

  private fun draw(input: JsonObject): JsonArray {
    val photo = input.getValue("photo").jsonObject
    val width = photo.number("width").toInt()
    val height = photo.number("height").toInt()
    val pixels = photo.getValue("runs").jsonArray.flatMap { run ->
      val (r, g, b, count) = run.jsonArray.map { it.jsonPrimitive.int }
      List(count) { (0xff shl 24) or (r shl 16) or (g shl 8) or b }
    }.toIntArray()
    val wanted = input.getValue("portrait").jsonObject
    val portrait = Portrait(
      wanted.number("blur"), wanted.number("backdrop"), wanted.number("focus"), PortraitLight.of(wanted.getValue("light").text())!!, wanted.number("lightStrength"),
      wanted.number("lightX"), wanted.number("lightY"), wanted.number("lightSize"),
    )
    if (portrait.isActive) {
      val work = PortraitWork(pixels, width, height, depth(input), input.number("degrees"))
      val blurs = if (portrait.blur > 0) runBlocking(Dispatchers.Default) { work.blurs(portrait.blur, portrait.focus) } else null
      val from = pixels.copyOf()
      // In two parts, as the app draws them on several cores.
      work.paint(portrait, blurs, from, pixels, 0 until height / 2)
      work.paint(portrait, blurs, from, pixels, height / 2 until height)
    }
    return JsonArray(pixels.indices.step(23).flatMap { i -> listOf(16, 8, 0).map { JsonPrimitive(pixels[i] ushr it and 0xff) } })
  }

  private fun depth(input: JsonObject): DepthMap {
    val map = input.getValue("depth").jsonObject
    val values = map.getValue("values").jsonArray
    return DepthMap(ByteArray(values.size) { values[it].jsonPrimitive.int.toByte() }, map.number("width").toInt(), map.number("height").toInt())
  }

  private fun JsonObject.number(name: String) = getValue(name).jsonPrimitive.double

  /** In millionths, halves up. */
  private fun whole(value: Double) = JsonPrimitive(webRound(value * 1_000_000).toInt())
}
