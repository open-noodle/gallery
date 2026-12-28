package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.rest.search.fixtureCases
import de.opennoodle.gallery.core.rest.search.text
import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.SuiteRunner
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** One test per case of `fixtures/stickers`: which texts are stickers, and what an emoji is in each skin tone, as the web has it. */
@RunWith(Parameterized::class)
class StickersFixtureTest(private val case: FixtureCase) {
  @Test
  fun replay() = case.steps.forEachIndexed { index, step ->
    val where = "'${case.id}' step $index ${step.fn}"
    assertTrue(where, step.fn in StickersRunner.functions && case.tags.all { it in StickersRunner.supportedTags })
    assertEquals("$where ${step.input}", step.expected, StickersRunner.run(step.fn, step.input))
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> = fixtureCases("stickers")
  }
}

/** Maps a `stickers` step onto the Kotlin code. */
object StickersRunner : SuiteRunner {
  override val suite = "stickers"
  override val supportedTags = setOf("fork")
  override val functions = setOf("isSticker", "withTone")

  override fun run(fn: String, input: JsonObject): JsonElement = when (fn) {
    "isSticker" -> JsonPrimitive(MarkupMark(MarkupKind.Text, listOf(.5, .5), text = input.getValue("text").text()).isSticker)
    "withTone" -> {
      val emoji = Emoji(input.getValue("emoji").text(), hasTone = input.getValue("hasTone").jsonPrimitive.boolean)
      JsonPrimitive(emoji.with(input.getValue("tone").jsonPrimitive.int))
    }
    else -> error("no function $fn")
  }
}
