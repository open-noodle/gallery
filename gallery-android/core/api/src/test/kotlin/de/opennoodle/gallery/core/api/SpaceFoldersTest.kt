package de.opennoodle.gallery.core.api

import de.opennoodle.gallery.core.api.Given.folder
import de.opennoodle.gallery.core.api.Given.id
import de.opennoodle.gallery.core.api.Given.spaceAlbum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** `space_album_folders_test.dart`, with its numbers. */
class SpaceFoldersTest {
  // Trips > 2026 > Italy, and Family beside Trips.
  private val trips = listOf(folder("Trips"), folder("2026", "Trips"), folder("Italy", "2026"), folder("Family"))

  private fun of(folders: List<SpaceFolder>, vararg albums: SpaceAlbum) = SpaceFolders(folders, albums.toList())
  private fun names(nodes: List<FolderNode>) = nodes.map { it.folder.name }

  /** All of it, and never more than there are: a tree that goes round would not end. */
  private fun count(nodes: List<FolderNode>, budget: Int): Int {
    var seen = 0
    val waiting = ArrayDeque(nodes)
    while (waiting.isNotEmpty()) {
      waiting += waiting.removeFirst().children
      check(++seen <= budget) { "it goes round" }
    }
    return seen
  }

  @Test
  fun `T-01 folders are nested`() {
    val tree = of(trips).tree
    assertEquals(listOf("Trips", "Family"), names(tree))
    assertEquals(listOf("2026"), names(tree[0].children))
    assertEquals(listOf("Italy"), names(tree[0].children[0].children))
  }

  @Test
  fun `T-02 to T-04 what has no place is at the top, and nothing goes round`() {
    assertEquals(setOf("Trips", "Orphan"), names(of(listOf(folder("Trips"), folder("Orphan", "gone"))).tree).toSet())
    assertEquals(listOf("Loop"), names(of(listOf(folder("Loop", "Loop"))).tree))
    for (circle in listOf(
      listOf(folder("A", "B"), folder("B", "A")),
      listOf(folder("A", "B"), folder("B", "C"), folder("C", "A")),
    )) {
      val tree = of(circle).tree
      assertEquals(circle.map { it.name }.toSet(), names(tree).toSet())
      assertEquals(circle.size, count(tree, circle.size))
      assertTrue(tree.all { it.children.isEmpty() })
    }
    val hanging = listOf(folder("A", "B"), folder("B", "C"), folder("C", "A"), folder("D", "B"))
    val tree = of(hanging).tree
    assertEquals(setOf("A", "B", "C"), names(tree).toSet())
    assertEquals(4, count(tree, 4))
    assertEquals(listOf("D"), names(tree.single { it.folder.name == "B" }.children))
  }

  @Test
  fun `T-05 and T-06 the path to a folder`() {
    val folders = of(trips)
    assertEquals(listOf("Trips", "2026", "Italy"), folders.path(id("Italy")).map { it.name })
    assertEquals(emptyList<SpaceFolder>(), folders.path(null))
    assertEquals(emptyList<SpaceFolder>(), folders.path(id("gone")))
    assertEquals(listOf("A"), of(listOf(folder("A", "B"), folder("B", "A"))).path(id("A")).map { it.name })
    assertNull(folders[id("gone")])
    assertEquals("Trips", folders[id("Trips")]?.name)
  }

  @Test
  fun `T-07 and T-08 one level, and an album whose folder has not arrived is at the top`() {
    val folders = of(trips, spaceAlbum("Rome", "2026"), spaceAlbum("Venice", "Italy"), spaceAlbum("Loose"), spaceAlbum("Early", "not synced yet"))
    val year = folders.contents(id("2026"))
    assertEquals(listOf("Italy"), year.folders.map { it.name })
    assertEquals(listOf("Rome"), year.albums.map { it.name })
    val top = folders.contents(null)
    assertEquals(listOf("Trips", "Family"), top.folders.map { it.name })
    assertEquals(listOf("Loose", "Early"), top.albums.map { it.name })
    val gone = folders.contents(id("gone"))
    assertTrue(gone.folders.isEmpty() && gone.albums.isEmpty())
  }

  @Test
  fun `every folder and every album is somewhere exactly once, whatever the parents`() {
    val random = java.util.SplittableRandom(7)
    repeat(300) {
      val names = List(1 + random.nextInt(8)) { "f$it" }
      val all = names.map { name -> folder(name, (names + "gone")[random.nextInt(names.size + 1)].takeIf { random.nextInt(4) > 0 }) }
      val albums = List(5) { spaceAlbum("a$it", (names + "gone")[random.nextInt(names.size + 1)].takeIf { random.nextInt(3) > 0 }) }
      val folders = SpaceFolders(all, albums)
      val levels = listOf(null) + all.map { it.id }
      assertEquals("$it", names.sorted(), levels.flatMap { level -> folders.contents(level).folders }.map { it.name }.sorted())
      assertEquals(albums.map { it.name }.sorted(), levels.flatMap { level -> folders.contents(level).albums }.map { it.name }.sorted())
      assertEquals(names.size, count(folders.tree, names.size))
      for (folder in all) for (other in all) if (folders.isBelow(folder.id, other.id)) assertFalse(folders.isBelow(other.id, folder.id))
    }
  }

  @Test
  fun `T-09 albums are counted all the way down`() {
    val folders = of(trips, spaceAlbum("Rome", "2026"), spaceAlbum("Venice", "Italy"), spaceAlbum("Loose"))
    assertEquals(listOf(2, 2, 1, 0), trips.map { folders.summary(it.id).albums })
    assertEquals(trips.map { it.id }.toSet(), folders.summaries.keys)
    assertEquals(2, folders.summaries.getValue(id("Trips")).albums)
    assertEquals("one that is gone", 0, folders.summary(id("gone")).albums)
  }

  private fun previews(vararg albums: SpaceAlbum) = of(trips, *albums).summary(id("Trips")).previews.map { it.name }

  @Test
  fun `T-10 and T-11 the four newest with a cover stand for a folder`() {
    assertEquals(
      listOf("Five", "Four", "Three", "Two"),
      previews(*listOf("One", "Two", "Three", "Four", "Five").mapIndexed { i, name -> spaceAlbum(name, "Trips", "2026-0${i + 1}-01") }.toTypedArray()),
    )
    assertEquals(emptyList<String>(), of(trips).summary(id("Family")).previews.map { it.name })
    assertEquals(
      "without a cover there is nothing to show, however new",
      listOf("c4", "c3", "c2", "c1"),
      previews(
        *(6..9).map { spaceAlbum("n$it", "Trips", "2026-0$it-01", hasCover = false) }.toTypedArray(),
        *(1..4).map { spaceAlbum("c$it", "Trips", "2026-0$it-01") }.toTypedArray(),
      ),
    )
    assertEquals("by the newest photo, not by the last change", listOf("fresh", "stale"), previews(
      spaceAlbum("stale", "Trips", "2026-12-01", "2020-01-01"), spaceAlbum("fresh", "Trips", "2026-01-01", "2026-06-01"),
    ))
  }

  @Test
  fun `T-10 equal dates always come in one order`() {
    val albums = List(40) { spaceAlbum("Album $it", "Trips", "2026-06-01") }
    val first = albums.sortedBy { it.id.toString() }.take(4).map { it.name }
    assertEquals(first, previews(*albums.toTypedArray()))
    assertEquals(first, previews(*albums.reversed().toTypedArray()))
  }

  @Test
  fun `T-12 what is below what, and where a folder can go`() {
    val folders = of(trips)
    assertTrue(folders.isBelow(id("Italy"), id("Trips")))
    for ((folder, other) in listOf("Trips" to "Italy", "Family" to "Trips", "Trips" to "Trips", "ghost" to "Trips", "Italy" to "ghost")) {
      assertFalse("$folder $other", folders.isBelow(id(folder), id(other)))
    }
    assertEquals(listOf("Family"), folders.destinations(id("Trips")).map { it.name })
    assertEquals(listOf("Trips", "Family"), folders.destinations(id("2026")).map { it.name })
    assertEquals("an album goes anywhere", trips.map { it.name }, folders.destinations(null).map { it.name })
  }

  @Test
  fun `T-13 and T-14 a search finds albums anywhere, with where they are`() {
    val folders = of(
      trips, spaceAlbum("Venice", "2026"), spaceAlbum("Ventoux", "Italy"), spaceAlbum("Rome"), spaceAlbum("Nameless", "2026", description = "Iceland road trip"),
    )
    fun hits(query: String) = folders.search(query).associate { it.album.name to it.path }
    assertEquals(mapOf("Venice" to listOf("Trips", "2026"), "Ventoux" to listOf("Trips", "2026", "Italy")), hits("ven"))
    assertEquals(mapOf("Rome" to emptyList<String>()), hits(" ROME "))
    assertEquals(mapOf("Nameless" to listOf("Trips", "2026")), hits("iceland"))
    assertEquals(emptyMap<String, List<String>>(), hits("berlin"))
    for (blank in listOf("", "   ")) assertEquals(emptyMap<String, List<String>>(), hits(blank))
  }
}
