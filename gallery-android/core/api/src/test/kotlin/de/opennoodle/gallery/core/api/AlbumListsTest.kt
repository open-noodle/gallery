package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.api.Given.album
import de.opennoodle.gallery.core.api.Given.id
import de.opennoodle.gallery.core.api.Given.spaceAlbum
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.SpaceRole
import de.opennoodle.gallery.core.model.collections.SortOrder
import de.opennoodle.gallery.core.model.collections.SpaceAlbumSortMode
import de.opennoodle.gallery.core.model.collections.SpaceSortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumListsTest {
  // Three albums of which every order is another one, and one without photos.
  private val trip = album("Trip", photos = 3, created = "2026-03-01", updated = "2026-04-01", first = "2020-01-01", last = "2024-01-01")
  private val alps = album("alps", photos = 9, created = "2026-01-01", updated = "2026-06-01", first = "2022-01-01", last = "2022-02-01")
  private val zoo = album("Zoo", photos = 5, created = "2026-02-01", updated = "2026-05-01", first = "2018-01-01", last = "2025-01-01")
  private val empty = album("Empty", created = "2026-05-01", updated = "2026-01-01")
  private val all = listOf(zoo, empty, alps, trip)

  private fun order(mode: AlbumSortMode, reverse: Boolean = false) = sortAlbums(all, mode, reverse).map { it.name }

  @Test
  fun `the six orders, each with its own direction`() {
    assertEquals(
      mapOf(
        AlbumSortMode.Title to listOf("alps", "Empty", "Trip", "Zoo"),
        AlbumSortMode.PhotoCount to listOf("alps", "Zoo", "Trip", "Empty"),
        AlbumSortMode.LastModified to listOf("alps", "Zoo", "Trip", "Empty"),
        AlbumSortMode.Created to listOf("Empty", "Trip", "Zoo", "alps"),
        AlbumSortMode.MostRecent to listOf("Zoo", "Trip", "alps", "Empty"),
        AlbumSortMode.Oldest to listOf("Zoo", "Trip", "alps", "Empty"),
      ),
      AlbumSortMode.entries.associateWith { order(it) },
    )
  }

  @Test
  fun `reversed they are the other way round, and an album without photos stays last`() {
    for (mode in listOf(AlbumSortMode.Title, AlbumSortMode.PhotoCount, AlbumSortMode.LastModified, AlbumSortMode.Created)) {
      assertEquals("$mode", order(mode).reversed(), order(mode, reverse = true))
    }
    for (mode in listOf(AlbumSortMode.MostRecent, AlbumSortMode.Oldest)) assertEquals("$mode", listOf("alps", "Trip", "Zoo", "Empty"), order(mode, reverse = true))
  }

  @Test
  fun `equal ones are by name, however they came`() {
    val same = listOf("b", "C", "a").map { album(it) }
    for (mode in AlbumSortMode.entries) if (mode != AlbumSortMode.Title) for (reverse in listOf(true, false)) {
      assertEquals("$mode", listOf("a", "b", "C"), sortAlbums(same, mode, reverse).map { it.name })
      assertEquals("$mode", listOf("a", "b", "C"), sortAlbums(same.reversed(), mode, reverse).map { it.name })
    }
    val twins = listOf(album("x"), album("x"))
    assertEquals(2, sortAlbums(twins, AlbumSortMode.Title).size)
  }

  @Test
  fun `what a setting stores never changes`() {
    assertEquals(listOf(1, 4, 3, 0, 2, 5), AlbumSortMode.entries.map { it.storeIndex })
    assertEquals(
      listOf(SortOrder.Asc, SortOrder.Desc, SortOrder.Desc, SortOrder.Desc, SortOrder.Desc, SortOrder.Asc), AlbumSortMode.entries.map { it.defaultOrder },
    )
    for (mode in AlbumSortMode.entries) assertEquals(mode.defaultOrder.reversed(), mode.effectiveOrder(true))
  }

  @Test
  fun `a search is of names and descriptions, and a filter of owners`() {
    val albums = listOf(album("Summer", description = "Lake"), album("Winter", "ben"), album("Unknown", null))
    fun found(query: String, filter: AlbumFilter = AlbumFilter.All, viewer: String? = "me") = filterAlbums(albums, query, filter, viewer?.let(::id)).map { it.name }
    assertEquals(listOf("Summer", "Winter", "Unknown"), found(""))
    assertEquals(listOf("Summer"), found(" sum"))
    assertEquals(listOf("Summer"), found("LAKE"))
    assertEquals(listOf("Summer"), found("", AlbumFilter.Mine))
    assertEquals(listOf("Winter", "Unknown"), found("", AlbumFilter.SharedWithMe))
    assertEquals(emptyList<String>(), found("win", AlbumFilter.Mine))
    assertEquals("nobody to filter for", listOf("Summer", "Winter", "Unknown"), found("", AlbumFilter.Mine, null))
  }

  @Test
  fun `spaces and their albums are ordered as the fixtures say`() {
    val spaces = listOf("b", "A").map { Given.space(it, SpaceRole.Viewer) }
    assertEquals(listOf("A", "b"), sortSpaces(spaces, "", SpaceSortMode.Name).map { it.name })
    assertEquals(listOf("b"), sortSpaces(spaces, "B", SpaceSortMode.Name).map { it.name })
    val albums = listOf(spaceAlbum("old", last = "2020-01-01"), spaceAlbum("none"), spaceAlbum("new", last = "2024-01-01", description = "Lake"))
    assertEquals(listOf("new", "old", "none"), sortSpaceAlbums(albums, "", SpaceAlbumSortMode.MostRecentPhoto).map { it.name })
    assertEquals(listOf("old", "new", "none"), sortSpaceAlbums(albums, "", SpaceAlbumSortMode.MostRecentPhoto, reverse = true).map { it.name })
    assertEquals(listOf("new"), sortSpaceAlbums(albums, "lake", SpaceAlbumSortMode.Name).map { it.name })
  }

  @Test
  fun `the server's sentences about folders`() {
    fun problem(message: String?) = folderProblem(AppError.Validation(message))
    // As recorded: contracts/collections/gallery.
    assertEquals(FolderProblem.NameTaken, problem("A folder with that name already exists here"))
    assertEquals(FolderProblem.TooDeep, problem("Folder nesting is limited to 10 levels (this would be 11)"))
    assertEquals(FolderProblem.TooMany, problem("A space is limited to 500 folders"))
    assertNull(problem("Folder not found"))
    assertNull(problem(null))
    for (other in listOf(null, AppError.Unreachable, AppError.Forbidden, AppError.Bug(null))) assertNull(folderProblem(other))
  }

  @Test
  fun `what the server said of a space is added to what was synced, and takes nothing away`() {
    val members = listOf(Given.member("ben", SpaceRole.Editor), Given.member("new here", SpaceRole.Viewer))
    val space = Given.space("Family", SpaceRole.Editor, members = members)
    val management = ServerManagement(canAddMembers = true)
    val server = ServerSpace(space.id, "Old name", id("somebody"), newPhotos = 12, lastContributor = "Anna", photos = 4, management = ServerManagement())
    val merged = space.with(server, listOf(ServerMember(id("ben"), "Ben", role = "owner", contributions = 7, lastActiveAt = 5)), server.copy(management = management))
    assertEquals("Family", merged.name)
    assertEquals(0, merged.photos)
    assertEquals(12, merged.newPhotos)
    assertEquals("Anna", merged.lastContributor)
    assertTrue("the space's own answer is newer than the list's", merged.management!!.canAddMembers)
    assertEquals(listOf(SpaceRole.Editor, SpaceRole.Viewer), merged.members.map { it.role })
    assertEquals(listOf(7, null), merged.members.map { it.contributions })
    val alone = space.with(null)
    assertNull(alone.newPhotos)
    assertNull(alone.management)
    assertEquals(2, alone.members.size)
  }

  @Test
  fun `a space that has not been synced is as the server has it`() {
    val server = ServerSpace(
      id("s"), "Family", id("ben"), members = listOf(ServerMember(id("me"), "Me", role = "editor", showsInTimeline = false)), photos = 9, albums = 2, newPhotos = 3,
    )
    val space = server.unsynced(id("me"))
    assertEquals(SpaceRole.Editor, space.role)
    assertEquals(listOf(9, 2, 3), listOf(space.photos, space.albums, space.newPhotos))
    assertEquals(false, space.showsInTimeline)
    assertEquals(null, server.unsynced(id("a stranger")).role)
    assertEquals(SpaceRole.Owner, server.unsynced(id("ben")).role)
  }
}
