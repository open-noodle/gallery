package de.opennoodle.gallery.core.model.create

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.Route
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** What outlives the process comes back as it was. */
class CreateKeptTest {
  private val photos = (1L..8).map { CreatePhoto(RemoteId(7, it), 4000, 3000, thumbHash = "abc=") }

  @Test
  fun `a collage in the making`() {
    val maker = CollageMaker.of(photos, 4, "Iceland")!!.withLayout(CollageLayout.Prints).let { it.with(it.design.copy(background = 0x18191C, corners = 12.5)) }
      .zoom(0, 2.5).drag(0, 30.0, -12.0).select(2)
    assertEquals(maker, Json.decodeFromString(CollageMaker.serializer(), Json.encodeToString(CollageMaker.serializer(), maker)))
  }

  @Test
  fun `what a sentence found`() {
    val found = Described("Ben", listOf(DescribedPart(DescribedKind.Person, "Ben", "Ben", isUsed = false, options = listOf("Ben Meyer", "Ben Roth"))), photos)
    assertEquals(found, Json.decodeFromString(Described.serializer(), Json.encodeToString(Described.serializer(), found)))
  }

  @Test
  fun `the pages`() {
    for (route in listOf(Route.Create, Route.Collage(photos, "Iceland", 4), Route.Film(photos, "Iceland"), Route.Film(photos, "Iceland", RemoteId(7, 1)), Route.Creations(RemoteId(7, 1)), Route.Creations(), Route.CreationRules)) {
      assertEquals(route, Json.decodeFromString(Route.serializer(), Json.encodeToString(Route.serializer(), route)))
    }
  }
}
