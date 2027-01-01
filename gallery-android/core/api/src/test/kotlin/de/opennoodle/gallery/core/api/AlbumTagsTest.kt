package de.opennoodle.gallery.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS has the same cases in `AlbumTagsTests`. */
class AlbumTagsTest {
  private fun tag(value: String, vararg albums: String) = AlbumTag(id(value), value, albums.mapTo(HashSet(), ::id))

  @Test
  fun `a tag finds its own albums and those of the tags below it`() {
    val tags = AlbumTags(listOf(tag("Trips/Ski", "alps"), tag("Trips", "lisbon"), tag("Trips/Ski/2024", "zermatt"), tag("Tripsy", "other")))
    fun found(tag: String) = listOf("alps", "lisbon", "zermatt", "other").filter { tags.finds(id(tag), id(it)) }
    assertEquals(listOf("alps", "lisbon", "zermatt"), found("Trips"))
    assertEquals(listOf("alps", "zermatt"), found("Trips/Ski"))
    assertEquals("a name that only begins the same is another tag", listOf("other"), found("Tripsy"))
    assertEquals("only what was put on it is shown on an album", listOf("Trips/Ski"), tags.on(id("alps")).map { it.value })
  }

  @Test
  fun `only tags that find an album of the list are offered`() {
    val tags = AlbumTags(listOf(tag("Trips"), tag("Trips/Ski", "alps"), tag("Garden"), tag("Old", "gone")))
    assertEquals(listOf("Trips", "Trips/Ski"), tags.choices(setOf(id("alps"), id("lisbon"))).map { it.value })
  }

  @Test
  fun `a change adds, takes off and knows a new tag`() {
    val before = listOf(tag("Trips", "alps"), tag("Garden", "alps", "home"))
    val now = AlbumTags(before.changing(id("alps"), listOf(Tag(id("Trips"), "Trips"), Tag(id("New"), "New")), setOf(id("Garden"))))
    assertEquals(listOf("New", "Trips"), now.on(id("alps")).map { it.value })
    assertTrue(now.finds(id("Garden"), id("home")))
    assertFalse(now.finds(id("Garden"), id("alps")))
  }
}
