package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.core.rest.search.text
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import kotlin.math.abs

/** One test per case of `fixtures/markup`: where a drawing lies on a photo, as the web computes it and the server magnifies. */
@RunWith(Parameterized::class)
class MarkupFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn}"
    assertTrue(where, step.fn in MarkupRunner.functions && case.tags.all { it in MarkupRunner.supportedTags })
    val actual = MarkupRunner.run(step.fn, step.input)
    if (step.fn != "magnify") return@forEachIndexed assertEquals("$where ${step.input}", numbered(step.expected), numbered(actual))
    val drawn = actual.jsonArray.map { it.jsonPrimitive.int }
    val expected = step.expected.jsonArray.map { it.jsonPrimitive.int }
    assertEquals(where, expected.size, drawn.size)
    // A shade can round the other way.
    assertTrue(where, drawn.zip(expected).all { (a, b) -> abs(a - b) <= 1 })
  }

  /** `280` and `280.0` are the same place. */
  private fun numbered(value: JsonElement): Any? = when (value) {
    is JsonObject -> value.mapValues { numbered(it.value) }
    is JsonArray -> value.map(::numbered)
    JsonNull -> null
    is JsonPrimitive -> if (value.isString) value.content else value.double
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("markup")
  }
}

/** Maps a `markup` step onto the Kotlin code. */
object MarkupRunner : SuiteRunner {
  override val suite = "markup"
  override val supportedTags = setOf("fork")
  override val functions = setOf("toFrame", "toPhoto", "photoMatrix", "unitOf", "cornersFor", "boxOf", "markAt", "freePlace", "neaten", "loupeOf", "magnify")

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "toFrame" -> JsonArray(points(input.getValue("places")).map(view(input)::toFrame).map { whole(1000.0, it.x, it.y) })
    "toPhoto" -> JsonArray(points(input.getValue("places")).map(view(input)::toPhoto).map { whole(100_000.0, it.x, it.y) })
    "photoMatrix" -> whole(1_000_000.0, *view(input).photoMatrix(input.getValue("across").jsonPrimitive.double).toDoubleArray())
    "unitOf" -> whole(1_000_000.0, view(input).unit).single()
    "cornersFor" -> {
      val (x, y, width, height) = numbers(input.getValue("box"))
      whole(100_000.0, *view(input).corners(MarkupBox(x, y, width, height)).toDoubleArray())
    }
    "boxOf" -> canvas(input).box(mark(input.getValue("mark"))).let { whole(1000.0, it.x, it.y, it.width, it.height) }
    "markAt" -> {
      val marks = input.getValue("marks").jsonArray.map(::mark)
      val slack = input.getValue("slack").jsonPrimitive.double
      JsonArray(points(input.getValue("places")).map { JsonPrimitive(canvas(input).indexOf(marks, it, slack) ?: -1) })
    }
    "freePlace" -> {
      val (x, y, width, height) = numbers(input.getValue("box"))
      view(input).freePlace(input.getValue("marks").jsonArray.map(::mark), MarkupBox(x, y, width, height)).let { whole(1000.0, it.x, it.y) }
    }
    "neaten" -> NeatShape.of(points(input.getValue("points")))?.let { shape ->
      buildJsonObject {
        put("kind", JsonPrimitive(shape.kind.wire))
        put("from", JsonArray(listOf(JsonPrimitive(shape.from.x), JsonPrimitive(shape.from.y))))
        put("to", JsonArray(listOf(JsonPrimitive(shape.to.x), JsonPrimitive(shape.to.y))))
      }
    } ?: JsonNull
    "loupeOf" -> {
      val (width, height) = numbers(input.getValue("size"))
      Loupe.of(mark(input.getValue("mark")), width, height)!!.let { whole(1_000_000.0, it.x, it.y, it.radius) }
    }
    "magnify" -> magnify(input)
    else -> error("no function $fn")
  }

  private fun magnify(input: JsonObject): JsonArray {
    val photo = input.getValue("photo").jsonObject
    val width = photo.getValue("width").jsonPrimitive.int
    val height = photo.getValue("height").jsonPrimitive.int
    val colors = photo.getValue("colors").jsonArray.map { it.jsonPrimitive.int }
    val pixels = IntArray(width * height) { (0xff shl 24) or (colors[it * 3] shl 16) or (colors[it * 3 + 1] shl 8) or colors[it * 3 + 2] }
    val loupes = input.getValue("loupes").jsonArray.map { each -> numbers(each).let { (x, y, radius) -> Loupe(x, y, radius) } }
    Loupe.magnify(pixels, width, height, loupes, input.getValue("degrees").jsonPrimitive.double)
    return JsonArray(pixels.flatMap { p -> listOf(16, 8, 0).map { JsonPrimitive(p ushr it and 0xff) } })
  }

  private fun view(input: JsonObject): MarkupView {
    val v = input.getValue("view").jsonArray.map { it.jsonPrimitive }
    return MarkupView(v[0].double, v[1].double, v[2].double, v[3].boolean, v[4].boolean, v[5].int)
  }

  private fun canvas(input: JsonObject) = MarkupCanvas(view(input)) { _, _, _ -> 0.0 }

  private fun mark(value: JsonElement): MarkupMark = value.jsonObject.let {
    MarkupMark(MarkupKind.of(it.getValue("kind").text())!!, numbers(it.getValue("points")), width = it["width"]?.jsonPrimitive?.double ?: 10.0)
  }

  private fun points(value: JsonElement) = value.jsonArray.map { p -> numbers(p).let { (x, y) -> MarkupPoint(x, y) } }

  private fun numbers(value: JsonElement) = value.jsonArray.map { it.jsonPrimitive.double }

  /** In so many parts, halves up. */
  private fun whole(parts: Double, vararg values: Double) = JsonArray(values.map { JsonPrimitive(webRound(it * parts).toInt()) })
}
