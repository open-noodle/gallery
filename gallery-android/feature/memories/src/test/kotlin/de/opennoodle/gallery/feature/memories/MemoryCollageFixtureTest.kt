package de.opennoodle.gallery.feature.memories

import de.opennoodle.gallery.testing.FixtureCase
import de.opennoodle.gallery.testing.Fixtures
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.util.Base64

/** One test per case of `fixtures/memory_collage`, which the web and iOS run too. */
@RunWith(Parameterized::class)
class MemoryCollageFixtureTest(private val case: FixtureCase) {
  private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull

  private fun photos(input: JsonObject) = input.getValue("photos").jsonArray.map { it.jsonObject }.map {
    CollagePhoto(it["width"]?.jsonPrimitive?.intOrNull, it["height"]?.jsonPrimitive?.intOrNull, it.getValue("isVideo").jsonPrimitive.boolean, it.getValue("at").jsonPrimitive.long)
  }

  private fun kind(name: String) = CollagePage.Kind.entries.single { it.name.equals(name, ignoreCase = true) }

  private fun look(input: JsonObject) = MusicLook.of(input.text("thumbhash")?.let { Base64.getDecoder().decode(it) })

  private fun JsonElement.number(key: String) = jsonObject.getValue(key).jsonPrimitive.double

  @Test
  fun replay() = case.steps.forEach { (fn, input, expected) ->
    when (fn) {
      "pages" -> assertEquals(
        expected.jsonArray.map { it.jsonObject }.map { CollagePage(kind(it.text("kind")!!), it.getValue("start").jsonPrimitive.int, it.getValue("count").jsonPrimitive.int) },
        CollagePage.pages(photos(input)),
      )
      "places" -> {
        val places = CollagePlace.places(kind(input.text("kind")!!), photos(input), input.number("shape"))
        assertEquals(expected.jsonArray.size, places.size)
        for ((place, wanted) in places.zip(expected.jsonArray)) {
          assertEquals("x", wanted.number("x"), place.x, .001)
          assertEquals("y", wanted.number("y"), place.y, .001)
          assertEquals("width", wanted.number("width"), place.width, .001)
          assertEquals("height", wanted.number("height"), place.height, .001)
          assertEquals("turn", wanted.number("turn"), place.turn, .001)
        }
      }
      "stay" -> {
        val photo = input.getValue("photo").jsonPrimitive.int
        assertEquals(expected.jsonPrimitive.float, CollagePage.pages(photos(input)).single { photo in it.photos }.stay(photo), 0f)
      }
      "music" -> {
        val photos = input.getValue("photos").jsonArray.map { it.jsonObject }.map { MusicFacts.Photo(it.getValue("isVideo").jsonPrimitive.boolean, it.getValue("at").jsonPrimitive.long, (it["taken"] ?: it.getValue("at")).jsonPrimitive.long, look(it)) }
        val facts = MusicFacts(input.text("type") == "birthday", input.text("rule"), input.text("theme"), input.text("season"), input.text("region"), photos, input.getValue("now").jsonPrimitive.long)
        assertEquals(expected.jsonPrimitive.content, facts.track)
      }
      "look" -> {
        val look = look(input)
        if (expected is JsonNull) assertNull(look) else {
          assertEquals("light", expected.number("light"), look!!.light, .001)
          assertEquals("colour", expected.number("colour"), look.colour, .001)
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
