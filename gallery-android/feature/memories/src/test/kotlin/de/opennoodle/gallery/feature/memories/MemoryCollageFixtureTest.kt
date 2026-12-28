package de.opennoodle.gallery.feature.memories

import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/** One test per case of `fixtures/memory_collage`, which the web and iOS run too. */
@RunWith(Parameterized::class)
class MemoryCollageFixtureTest(private val case: FixtureCase) {
  private fun JsonElement.value(key: String) = jsonObject.getValue(key).jsonPrimitive

  @Test
  fun replay() = case.steps.forEach { (fn, input, expected) ->
    val shape = input.value("shape").double
    val photos = input.getValue("photos").jsonArray.map { CollagePhoto(it.value("width").intOrNull, it.value("height").intOrNull, it.value("isVideo").boolean, it.value("at").long) }
    when (fn) {
      "pages" -> assertEquals(expected.jsonArray.map { CollagePage(it.value("start").int, it.value("count").int) }, CollagePage.pages(photos, shape))
      "places" -> {
        val places = CollagePlace.places(photos, shape)
        assertEquals(expected.jsonArray.size, places.size)
        for ((place, wanted) in places.zip(expected.jsonArray)) {
          assertEquals("x", wanted.value("x").double, place.x, .001)
          assertEquals("y", wanted.value("y").double, place.y, .001)
          assertEquals("width", wanted.value("width").double, place.width, .001)
          assertEquals("height", wanted.value("height").double, place.height, .001)
        }
      }
      else -> error("nothing runs $fn")
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun cases(): List<FixtureCase> {
      val dir = File(requireNotNull(System.getProperty("gallery.fixtures.dir")) { "gallery.fixtures.dir is not set" })
      return Fixtures.load(dir).filter { it.suite == "memory_collage" }.flatMap { it.cases.orEmpty() }.also { check(it.isNotEmpty()) }
    }
  }
}
