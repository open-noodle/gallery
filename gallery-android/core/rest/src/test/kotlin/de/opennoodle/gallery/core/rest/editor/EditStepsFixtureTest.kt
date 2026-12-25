package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/edit_steps`: what the History list calls a step, the same in both apps. */
@RunWith(Parameterized::class)
class EditStepsFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn}"
    assertTrue(where, step.fn in EditStepsRunner.functions && case.tags.all { it in EditStepsRunner.supportedTags })
    assertEquals(where, step.expected, EditStepsRunner.run(step.fn, step.input))
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("edit_steps")
  }
}

object EditStepsRunner : SuiteRunner {
  override val suite = "edit_steps"
  override val supportedTags = setOf("fork")
  override val functions = setOf("editStep")

  override fun run(fn: String, input: JsonObject): JsonElement =
    wire(EditStep.of(draft(input.getValue("before").jsonObject), draft(input.getValue("after").jsonObject)))

  private fun look(value: JsonElement) = value.jsonArray.let { (name, strength) ->
    AppliedLook(Look.entries.single { it.name.lowercase() == name.jsonPrimitive.content }, strength.jsonPrimitive.double)
  }

  private fun draft(input: JsonObject): EditDraft {
    fun list(name: String) = input[name]?.jsonArray.orEmpty().map { it.jsonPrimitive }
    val applied = input["look"]?.let(::look)
    val colours = applied ?: input["lookColours"]?.let(::look)
    var adjust = colours?.let { it.look.adjust(it.strength) } ?: Adjust()
    for ((name, value) in input["adjust"]?.jsonObject.orEmpty()) {
      adjust = when (name) {
        "invert" -> adjust.copy(invert = true)
        "straighten" -> adjust.copy(straighten = value.jsonPrimitive.double)
        else -> adjust.with(Amount.entries.single { it.wire == name }, value.jsonPrimitive.double)
      }
    }
    input["portrait"]?.jsonObject?.let { p ->
      fun part(name: String, otherwise: Double) = p[name]?.jsonPrimitive?.double ?: otherwise
      adjust = adjust.portrayed(
        Portrait(
          part("blur", 0.0), part("backdrop", 0.0), part("focus", 0.0), PortraitLight.of(p["light"]?.jsonPrimitive?.content) ?: PortraitLight.Natural,
          part("lightStrength", 0.0), part("lightX", 0.5),
        ),
      )
    }
    val turn = list("turn").fold(Orientation()) { sum, name ->
      when (name.content) {
        "left" -> sum.turned(-1)
        "right" -> sum.turned(1)
        "flipH" -> sum.flippedHorizontally()
        "flipV" -> sum.flippedVertically()
        else -> error("no turn $name")
      }
    }
    val crop = list("crop").map { it.double }.takeIf { it.isNotEmpty() }?.let { (x, y, w, h) -> CropBox(x, y, x + w, y + h) } ?: CropBox.Whole
    val marks = list("marks").map { mark ->
      val kind = mark.content.substringBefore(':')
      if (kind == "sticker") MarkupMark(MarkupKind.Text, listOf(.5, .5), "#ffffff", text = "🎉")
      else if (kind == "picture") MarkupMark(MarkupKind.Picture, listOf(.5, .5), "#ffffff", picture = "one")
      else if (kind == "lens") mark.content.split(':').let { parts ->
        MarkupMark(MarkupKind.Lens, if ("moved" in parts) listOf(.3, .3, .5, .3) else listOf(.4, .4, .6, .4), "#ffffff", lens = LensId.of(parts[1])!!)
      }
      else MarkupKind.entries.single { it.wire == kind }.let { MarkupMark(it, listOf(.1, .1, .5, .5), "#ffffff", text = if (it == MarkupKind.Text) mark.content.substringAfter(':') else null) }
    }
    return EditDraft(
      TransformEdits(crop, turn), input["ratio"]?.jsonPrimitive?.content.let { name -> CropRatio.entries.firstOrNull { name(it) == name && name != null } ?: CropRatio.Free },
      adjust, list("trim").map { (it.double * 1000).toLong() }.takeIf { it.isNotEmpty() }?.let { (start, end) -> Trim(start, end, 10_000) }, applied,
      cleared = input["reset"]?.jsonPrimitive?.boolean == true, marks = marks,
    )
  }

  private fun name(ratio: CropRatio): String? = if (ratio == CropRatio.Free || ratio == CropRatio.Original) null else "${ratio.width}:${ratio.height}"

  private fun wire(step: EditStep): JsonObject {
    fun made(name: String, of: String? = null, value: Double? = null) = buildJsonObject {
      put("step", name)
      if (of != null) put("of", of)
      // As JavaScript writes it: 3, not 3.0.
      if (value != null) put("value", if (value == webRound(value)) JsonPrimitive(value.toInt()) else JsonPrimitive(value))
    }
    return when (step) {
      EditStep.Reset -> made("reset")
      EditStep.Auto -> made("auto")
      EditStep.Original -> made("original")
      is EditStep.Looked -> made("look", step.look.look.name.lowercase(), step.look.strength)
      is EditStep.Amounted -> made("amount", step.amount.wire, step.value)
      EditStep.Inverted -> made("invert")
      is EditStep.Straightened -> made("straighten", value = step.degrees)
      is EditStep.Rotated -> made(if (step.clockwise) "rotateRight" else "rotateLeft")
      is EditStep.Flipped -> made(if (step.horizontally) "flipHorizontal" else "flipVertical")
      is EditStep.Cropped -> made("crop", name(step.ratio))
      EditStep.Trimmed -> made("trim")
      is EditStep.Marked -> made("mark", step.kind.wire)
      EditStep.Sticker -> made("mark", "sticker")
      EditStep.MarkChanged -> made("markChanged")
      EditStep.MarkErased -> made("markErased")
      is EditStep.Lit -> made("light", step.light.wire)
      is EditStep.LightStrength -> made("lightStrength", value = step.value)
      is EditStep.Blurred -> made("blur", value = step.value)
      is EditStep.Backdrop -> made("backdrop", value = step.value)
      is EditStep.Focused -> made("focus", value = step.value)
    }
  }
}
