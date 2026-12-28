package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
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

/** One test per case of `fixtures/lenses`: where a lens lies on a face and what it bends, as the web computes it and the server bends. */
@RunWith(Parameterized::class)
class LensesFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn}"
    assertTrue(where, step.fn in LensesRunner.functions && case.tags.all { it in LensesRunner.supportedTags })
    val actual = LensesRunner.run(step.fn, step.input)
    if (step.fn != "bend") return@forEachIndexed assertEquals("$where ${step.input}", step.expected, actual)
    val drawn = actual.jsonArray.map { it.jsonPrimitive.int }
    val expected = step.expected.jsonArray.map { it.jsonPrimitive.int }
    assertEquals(where, expected.size, drawn.size)
    // A shade can round the other way.
    assertTrue(where, drawn.zip(expected).all { (a, b) -> abs(a - b) <= 1 })
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("lenses")
  }
}

/** Maps a `lenses` step onto the Kotlin code. */
object LensesRunner : SuiteRunner {
  override val suite = "lenses"
  override val supportedTags = setOf("fork")
  override val functions = setOf("boxOf", "belowOf", "bendsOf", "markAt", "chance", "bend")

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "boxOf" -> canvas(input).box(mark(input.getValue("mark"))).let { whole(1000.0, it.x, it.y, it.width, it.height) }
    "belowOf" -> view(input).let { LensFace(mark(input.getValue("mark")), it).below(it) }.let { whole(1000.0, it.place.x, it.place.y, it.size) }
    "bendsOf" -> JsonArray(
      LensBend.of(mark(input.getValue("mark")), view(input)).map { bend ->
        JsonArray(whole(100_000.0, *bend.points.toDoubleArray()) + whole(1_000_000.0, bend.across, bend.down))
      },
    )
    "markAt" -> {
      val marks = input.getValue("marks").jsonArray.map(::mark)
      val slack = input.getValue("slack").jsonPrimitive.double
      val isLenses = input.getValue("isLenses").jsonPrimitive.boolean
      JsonArray(
        input.getValue("places").jsonArray.map { place ->
          val (x, y) = numbers(place)
          JsonPrimitive(canvas(input).indexOf(marks, MarkupPoint(x, y), slack, isLenses) ?: -1)
        },
      )
    }
    "chance" -> JsonArray(
      input.getValue("numbers").jsonArray.map { each ->
        val (i, k) = numbers(each)
        whole(1_000_000.0, Lens.chance(i.toInt(), k.toInt())).single()
      },
    )
    "bend" -> bend(input)
    else -> error("no function $fn")
  }

  private fun bend(input: JsonObject): JsonArray {
    val photo = input.getValue("photo").jsonObject
    val width = photo.getValue("width").jsonPrimitive.int
    val height = photo.getValue("height").jsonPrimitive.int
    val colors = photo.getValue("colors").jsonArray.map { it.jsonPrimitive.int }
    val pixels = IntArray(width * height) { (0xff shl 24) or (colors[it * 3] shl 16) or (colors[it * 3 + 1] shl 8) or colors[it * 3 + 2] }
    val bends = input.getValue("bends").jsonArray.map { each -> numbers(each).let { LensBend(it.take(4), it[4], it[5]) } }
    PhotoPatch.draw(pixels, width, height, bends, input.getValue("degrees").jsonPrimitive.double)
    return JsonArray(pixels.flatMap { p -> listOf(16, 8, 0).map { JsonPrimitive(p ushr it and 0xff) } })
  }

  private fun view(input: JsonObject): MarkupView {
    val v = input.getValue("view").jsonArray.map { it.jsonPrimitive }
    return MarkupView(v[0].double, v[1].double, v[2].double, v[3].boolean, v[4].boolean, v[5].int)
  }

  private fun canvas(input: JsonObject) = MarkupCanvas(view(input)) { _, _, _ -> 0.0 }

  private fun mark(value: JsonElement): MarkupMark = value.jsonObject.let { m ->
    MarkupMark(
      MarkupKind.of(m["kind"]?.jsonPrimitive?.content ?: "lens")!!, numbers(m.getValue("points")), opacity = m["opacity"]?.jsonPrimitive?.double ?: 100.0,
      lens = m["lens"]?.let { LensId.of(it.jsonPrimitive.content)!! },
    )
  }

  private fun numbers(value: JsonElement) = value.jsonArray.map { it.jsonPrimitive.double }

  /** In so many parts, halves up. */
  private fun whole(parts: Double, vararg values: Double) = JsonArray(values.map { JsonPrimitive(webRound(it * parts).toInt()) })
}
