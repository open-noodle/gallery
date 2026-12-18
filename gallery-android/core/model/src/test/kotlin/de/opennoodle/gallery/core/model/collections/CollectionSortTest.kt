package de.opennoodle.gallery.core.model.collections

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

/**
 * What the shared fixture (`fixtures/collection_sort`, replayed in the fixtures module) cannot tell apart: its data never
 * has a present zero next to an absent count, an album with only one photo date, or names that differ in case alone. Each
 * test below was written after a mutation of the implementation survived the fixture.
 */
class CollectionSortTest {
  private fun day(d: Int): Instant = Instant.parse("2026-01-%02dT00:00:00Z".format(d))

  private fun album(id: String, name: String, start: Int? = null, end: Int? = null) = SpaceAlbumItem(
    id = id, name = name, description = null, assetCount = 0, linkedAt = day(1), updatedAt = day(1), createdAt = day(1),
    startDate = start?.let(::day), endDate = end?.let(::day),
  )

  private fun space(id: String, name: String, members: Int? = null, photos: Int? = null, updated: Int? = null, active: Int? = null) = SpaceItem(
    id = id, name = name, createdAt = day(1), updatedAt = updated?.let(::day), lastActivityAt = active?.let(::day),
    memberCount = members, assetCount = photos,
  )

  private fun ids(items: List<SpaceItem>) = items.map { it.id }

  @Test
  fun `a space with no member count ties with one that has zero, so the name decides`() {
    val items = listOf(space("z", "Zed", members = 0), space("a", "Ann"), space("m", "Mid", members = 1))
    assertEquals(listOf("m", "a", "z"), ids(filterAndSortSpaces(items, "", SpaceSortMode.Members, false)))
    // Reversed flips the count, not the tie-break: the name still reads A to Z.
    assertEquals(listOf("a", "z", "m"), ids(filterAndSortSpaces(items, "", SpaceSortMode.Members, true)))
  }

  @Test
  fun `a space with no photo count ties with one that has zero, and sorts below one that has photos`() {
    val items = listOf(space("z", "Zed", photos = 0), space("a", "Ann"), space("m", "Mid", photos = 1))
    assertEquals(listOf("m", "a", "z"), ids(filterAndSortSpaces(items, "", SpaceSortMode.Photos, false)))
  }

  @Test
  fun `recent activity falls back to updatedAt before createdAt`() {
    val items = listOf(
      space("created", "Created only", updated = null),
      space("updated", "Updated", updated = 5),
      space("active", "Active", updated = 2, active = 9),
    )
    assertEquals(listOf("active", "updated", "created"), ids(filterAndSortSpaces(items, "", SpaceSortMode.RecentActivity, false)))
  }

  @Test
  fun `names that differ in case only sort together, not capitals first`() {
    val items = listOf(space("1", "alpha"), space("2", "Bravo"), space("3", "charlie"))
    assertEquals(listOf("1", "2", "3"), ids(filterAndSortSpaces(items, "", SpaceSortMode.Name, false)))
  }

  @Test
  fun `albums with no photo dates sort last in both directions among several that have them`() {
    val items = listOf(album("e1", "E1"), album("a", "A", 1, 10), album("e2", "E2"), album("b", "B", 2, 20))
    for (mode in listOf(SpaceAlbumSortMode.MostRecentPhoto, SpaceAlbumSortMode.OldestPhoto)) {
      for (reverse in listOf(false, true)) {
        val out = filterAndSortSpaceAlbums(items, "", mode, reverse).map { it.id }
        assertEquals("$mode $reverse", setOf("e1", "e2"), out.takeLast(2).toSet())
      }
    }
  }

  @Test
  fun `a photo-date sort asks only its own field, so an album with a start but no end is not unknown to Oldest`() {
    val items = listOf(album("both", "Both", 5, 9), album("startOnly", "StartOnly", start = 1, end = null))
    assertEquals(
      listOf("both", "startOnly"),
      filterAndSortSpaceAlbums(items, "", SpaceAlbumSortMode.MostRecentPhoto, false).map { it.id },
    )
    assertEquals(
      listOf("startOnly", "both"),
      filterAndSortSpaceAlbums(items, "", SpaceAlbumSortMode.OldestPhoto, true).map { it.id },
    )
    // Oldest, default (descending): the later start first, the album with the earlier start second; neither is unknown.
    assertEquals(
      listOf("both", "startOnly"),
      filterAndSortSpaceAlbums(items, "", SpaceAlbumSortMode.OldestPhoto, false).map { it.id },
    )
  }

  @Test
  fun `the query is trimmed with Dart's rules, so a byte order mark and a next-line character count as blanks`() {
    val items = listOf(album("a", "Alpha"), album("b", "Bravo"))
    assertEquals(2, filterAndSortSpaceAlbums(items, "﻿\u0085  ", SpaceAlbumSortMode.Name, false).size)
    assertEquals(listOf("a"), filterAndSortSpaceAlbums(items, "\u0085alph　", SpaceAlbumSortMode.Name, false).map { it.id })
  }
}
