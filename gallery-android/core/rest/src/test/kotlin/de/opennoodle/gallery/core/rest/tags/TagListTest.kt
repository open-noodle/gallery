package de.opennoodle.gallery.core.rest.tags

import de.opennoodle.gallery.core.api.TagEntry
import de.opennoodle.gallery.core.model.RemoteId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Tags page's tree, and what a search of it finds (iOS `TagListTests`). */
class TagListTest {
  private fun id(n: Long) = RemoteId(0, n)
  private val list = TagList(
    listOf(
      TagEntry("trips/Ski", listOf(id(3)), 2), TagEntry("Work", listOf(id(1)), 9), TagEntry("trips", listOf(id(2)), 5),
      TagEntry("trips/Åre", listOf(id(4)), 3), TagEntry("Trips abroad", listOf(id(5)), 0),
    ),
  )

  private fun List<TagEntry>.values() = map { it.value }

  @Test
  fun `each level is its own tags by name`() {
    assertEquals(listOf("trips", "Trips abroad", "Work"), list.level().values())
    assertEquals(listOf("Åre", "Ski"), list.level("trips").map { it.name })
    assertTrue(list.level("Work").isEmpty())
    assertEquals("trips", list["trips/Ski"]?.parent)
    assertNull(list["trips"]!!.parent)
  }

  @Test
  fun `a search finds every level under the page by the whole path`() {
    assertEquals(listOf("trips/Ski"), list.matching("ski").values())
    assertEquals(setOf("trips", "trips/Ski", "trips/Åre", "Trips abroad"), list.matching("trips").values().toSet())
    assertEquals(setOf("trips/Ski", "trips/Åre"), list.matching("trips", "trips").values().toSet())
    assertTrue(list.matching("work", "trips").isEmpty())
    assertEquals(list.level("trips"), list.matching(" ", "trips"))
  }

  /** An older server lists somebody else's `Pets/Dogs` without its `Pets`. */
  @Test
  fun `a level nobody listed stands for the tags under it`() {
    val list = TagList(listOf(TagEntry("Pets/Dogs/Rex", listOf(id(1))), TagEntry("Pets/Cats", listOf(id(2)))))
    assertEquals(listOf("Pets"), list.level().values())
    assertEquals(setOf(id(1), id(2)), list["Pets"]!!.ids.toSet())
    assertEquals(listOf(id(1)), list["Pets/Dogs"]!!.ids)
    assertNull(list["Pets"]!!.count)
  }

  @Test
  fun `Library shows the first level with the most photos first`() {
    assertEquals(listOf("Work", "trips"), list.top(2).values())
    assertEquals("by name without counts", listOf("a", "b"), TagList(listOf(TagEntry("b", emptyList()), TagEntry("a", emptyList()))).top(9).values())
  }
}
