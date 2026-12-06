package de.opennoodle.gallery.feature.search

import de.opennoodle.gallery.core.rest.search.MonthCount
import de.opennoodle.gallery.core.rest.search.PersonPick
import de.opennoodle.gallery.core.rest.search.SearchWidgetId
import de.opennoodle.gallery.core.rest.search.WidgetOption
import de.opennoodle.gallery.core.rest.search.WidgetSize
import de.opennoodle.gallery.core.rest.search.WidgetText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a widget shows of its values at each size (search spec 4.3's row; iOS `WidgetViews.swift`). */
class WidgetValuesTest {
  private fun option(id: String, count: Int? = null, parent: String? = null) = WidgetOption(id, WidgetText.Verbatim(id.substringAfter('\u001F')), count, parent = parent)

  private val tags = listOf("a", "b", "c", "d", "e", "f").map { option(it, 10) }

  @Test
  fun `given a chosen value past the cut, then it takes the first place and the others keep their order`() {
    assertEquals(listOf("e", "a", "b"), WidgetValues.first(tags, setOf("e"), 3)?.map { it.id })
    assertEquals(listOf("a", "b", "c"), WidgetValues.first(tags, setOf("b"), 3)?.map { it.id })
  }

  @Test
  fun `given cities under countries, then a city shows only when chosen`() {
    val places = listOf(option("Japan", 6), option("Japan\u001FKyoto", 2, "Japan"), option("Portugal", 1))
    assertEquals(listOf("Japan", "Portugal"), WidgetValues.first(places, emptySet(), 4)?.map { it.id })
    assertEquals(listOf("Japan\u001FKyoto", "Japan", "Portugal"), WidgetValues.first(places, setOf("Japan\u001FKyoto"), 4)?.map { it.id })
  }

  @Test
  fun `given a list on its way, then nothing is cut and a Large list says View all only past its twelve`() {
    assertNull(WidgetValues.first(null, emptySet(), 4))
    assertFalse(WidgetValues.hasMore(tags, 12))
    assertTrue(WidgetValues.hasMore(List(13) { option("t$it") }, 12))
  }

  @Test
  fun `each size lists as many values as iOS draws, in one or two columns`() {
    assertEquals(listOf(0, 3, 4, 20, 6, 12), WidgetSize.entries.map(WidgetValues::shown))
    assertEquals(listOf(1, 2, 2), listOf(WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large).map(WidgetValues::columns))
  }

  @Test
  fun `a single choice of three or fewer is segments in a row, anything else scrolls its chips`() {
    val media = SearchWidgetId.MediaType.descriptor
    assertTrue(WidgetValues.isSegments(media, media.options(de.opennoodle.gallery.core.rest.search.Options())))
    assertFalse(WidgetValues.isSegments(SearchWidgetId.Tags.descriptor, tags))
    assertFalse(WidgetValues.isSegments(SearchWidgetId.Camera.descriptor, tags))
  }

  @Test
  fun `a tile says its first value and how many more, a toggle its name`() {
    val values = listOf(WidgetText.Verbatim("Anna"), WidgetText.Verbatim("Ben"))
    assertEquals("Anna +1", WidgetValues.short(values, false, { (it as WidgetText.Verbatim).text }, "People"))
    assertEquals("Favorites", WidgetValues.short(listOf(WidgetText.Key("favorites")), true, { "?" }, "Favorites"))
    assertEquals("People", WidgetValues.short(emptyList(), false, { "?" }, "People"))
  }

  @Test
  fun `people show the chosen first, also before the list came, then the most photographed`() {
    val all = listOf(option("person:a", 30), option("person:b", 12), option("person:c", 5))
    val chosen = listOf(PersonPick("person:c", "Cleo"))
    assertEquals(listOf("person:c", "person:a", "person:b"), WidgetValues.people(all, chosen, 4)?.map { it.id })
    assertEquals(listOf("person:c"), WidgetValues.people(null, chosen, 4)?.map { it.id })
    assertNull(WidgetValues.people(null, emptyList(), 4))
    assertEquals(listOf(4, 5, 12, 12), listOf(WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large, WidgetSize.Tile).map(WidgetValues::faces))
  }

  @Test
  fun `When's bars are the newest years, oldest at the start, eight in Small and fourteen otherwise`() {
    val months = (2005..2026).map { MonthCount(it, 1, it - 2000) }
    assertEquals((2019..2026).toList(), WidgetValues.years(months, WidgetSize.Small).map { it.year })
    assertEquals((2013..2026).toList(), WidgetValues.years(months, WidgetSize.Medium).map { it.year })
    assertEquals(26, WidgetValues.years(months, WidgetSize.Large).last().count)
  }

  @Test
  fun `Places Small three countries, Medium six places by count, Large nine with their cities`() {
    val all = listOf(
      option("Japan", 6), option("Japan\u001FTokyo", 4, "Japan"), option("Japan\u001FKyoto", 2, "Japan"),
      option("Portugal", 9), option("Portugal\u001FLisbon", 9, "Portugal"), option("France", 1), option("Chile", 3),
    )
    assertEquals(listOf("Japan", "Portugal", "France"), WidgetValues.places(all, WidgetSize.Small).map { it.id })
    assertEquals(listOf("Portugal", "Portugal\u001FLisbon", "Japan", "Japan\u001FTokyo", "Chile", "Japan\u001FKyoto"), WidgetValues.places(all, WidgetSize.Medium).map { it.id })
    assertEquals(all, WidgetValues.places(all, WidgetSize.Large))
  }
}
