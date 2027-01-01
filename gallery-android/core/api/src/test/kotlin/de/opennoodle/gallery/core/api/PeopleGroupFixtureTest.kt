package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.FixtureStep
import de.opennoodle.gallery.testing.Fixtures
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

@RunWith(Parameterized::class)
class PeopleGroupFixtureTest(private val scenario: FixtureCase) {
  @Test
  fun replay() {
    scenario.steps.forEachIndexed { index, step ->
      assertEquals("canCreatePeopleCollection", step.fn)
      val ids = step.input.getValue("personIds").ids()
      val name = step.input.getValue("name").jsonPrimitive.content
      val allowed = step.expected.jsonObject.getValue("allowed").jsonPrimitive.boolean
      assertEquals("${scenario.id} step $index", allowed, canCreatePeopleGroup(existingGroups(step), ids, name))
    }
  }

  private fun JsonElement.ids(): List<String> = jsonArray.map { it.jsonPrimitive.content }

  private fun existingGroups(step: FixtureStep): List<PeopleGroup>? {
    val existing = step.input.getValue("existing")
    if (existing == JsonNull) return null
    val count = step.input["existingCount"]?.jsonPrimitive?.int ?: 0
    return existing.jsonArray.map { PeopleGroup("Saved", it.ids()) } + List(count) { index ->
      val member = "dddd0000-0000-4000-8000-${index.toString().padStart(12, '0')}"
      PeopleGroup("Saved $index", listOf("dddd1111-1111-4111-8111-111111111111", member))
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> {
      val dir = File(requireNotNull(System.getProperty("gallery.fixtures")))
      return Fixtures.load(dir).single { it.suite == "people_collections" }.cases.orEmpty().also { check(it.isNotEmpty()) }
    }
  }
}
