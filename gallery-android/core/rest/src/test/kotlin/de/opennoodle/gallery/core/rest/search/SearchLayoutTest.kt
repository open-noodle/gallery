package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.api.SearchSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.Json

/**
 * What the shared fixture (`fixtures/search_layout`, [SearchLayoutFixtureTest]) cannot hold: the iOS tests' random layouts, which
 * state a property rather than an answer, and the rules Android adds.
 */
class SearchLayoutTest {
  private val all: (SearchWidgetId) -> Boolean = { true }

  /** Swift's `(n &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF` on a 64-bit Int, so the seeds give iOS's layouts. */
  private class Lcg(var n: Long) {
    fun next(): Long {
      n = (n * 1_103_515_245L + 12_345L) and 0x7FFF_FFFFL
      return n
    }
  }

  @Test
  fun `a widget four columns wide starts at the first column, and nothing overlaps, in 200 random layouts`() {
    for (seed in 0 until 200) {
      val lcg = Lcg(seed.toLong())
      val layout = SearchWidgetId.entries.map { id -> id.descriptor.sizes.let { WidgetEntry(id, it[(lcg.next() % it.size).toInt()]) } }
      val cells = mutableSetOf<Pair<Int, Int>>()
      for (p in SearchLayout.pack(layout)) {
        if (p.columns == 4) assertEquals(0, p.column)
        assertTrue(p.column + p.columns <= 4)
        for (r in p.row until p.row + p.rows) for (c in p.column until p.column + p.columns) assertTrue("${p.id} overlaps (seed $seed)", cells.add(r to c))
      }
    }
  }

  @Test
  fun `a drop keeps what the gap showed, in 300 random drags`() {
    for (seed in 0 until 300) {
      val lcg = Lcg(seed.toLong())
      fun random(m: Int) = ((lcg.next() shr 4) % m).toInt()
      val ids = SearchWidgetId.entries.toMutableList()
      for (i in ids.size - 1 downTo 1) {
        val j = ((lcg.next() shr 4) % (i + 1)).toInt()
        ids[i] = ids[j].also { ids[j] = ids[i] }
      }
      val entries = ids.map { id -> id.descriptor.sizes.let { WidgetEntry(id, it[random(it.size)]) } }
      val lifted = random(entries.size)
      val at = random(entries.size)
      val showed = SearchLayout.inserting(entries, lifted, at)
      val layout = SearchLayout(entries.map { SearchLayout.Entry(it.id.wire, it.size.wire) }).arrange(showed, isShown = all)
      fun frames(e: List<WidgetEntry>) = SearchLayout.pack(e).map { "${it.id} ${it.row},${it.column}" }.toSet()
      assertEquals("seed $seed", frames(showed), frames(layout.drawn(all)))
    }
  }

  @Test
  fun `a change that changes nothing is not saved, nor a refused add`() {
    val first = SearchLayout.read(null)
    assertSame(first, first.move(SearchWidgetId.People, 0, isShown = all))
    assertSame(first, first.resize(SearchWidgetId.People, WidgetSize.Small, isShown = all))
    assertSame(first, first.restore(SearchWidgetId.Untagged, isShown = all))
    assertSame(first, first.reset())
    assertSame(first, first.removeQuick(SearchWidgetId.Tags))
    assertSame(first, first.moveQuick(SearchWidgetId.People, 0, all))
    assertNull(first.toStore)
    val full = SearchLayout.read("""{"hidden":[],"quick":["people","when","places","tags","camera"],"v":1,"widgets":[]}""")
    assertNull(full.addQuick(SearchWidgetId.Favorites, all))
    assertNull(full.addQuick(SearchWidgetId.People, all))
    // A real change is.
    assertTrue(first.hide(SearchWidgetId.Tags, isShown = all).isEdited)
  }

  @Test
  fun `an unreadable layout is overwritten by its first edit, even one that leaves the defaults`() {
    val damaged = SearchLayout.read("{")
    assertEquals("{", damaged.toStore)
    assertEquals(SearchLayout.defaults.text, damaged.reset().toStore)
  }

  @Test
  fun `a duplicate is drawn once and an id that is not a string makes it unreadable`() {
    val twice = SearchLayout.read("""{"hidden":[],"quick":[],"v":1,"widgets":[{"id":"tags","size":"tile"},{"id":"tags","size":"medium"}]}""")
    assertEquals(listOf(WidgetEntry(SearchWidgetId.Tags, WidgetSize.Tile)), twice.drawn { it == SearchWidgetId.Tags })
    assertFalse(SearchLayout.read("""{"hidden":[],"quick":[],"v":"1","widgets":[]}""").isReadable)
    assertFalse(SearchLayout.read("""{"hidden":[3],"quick":[],"v":1,"widgets":[]}""").isReadable)
    assertFalse(SearchLayout.read("""[]""").isReadable)
    // Keys this version does not know are left alone, as iOS's Codable does.
    assertTrue(SearchLayout.read("""{"hidden":[],"quick":[],"v":1,"widgets":[],"pinned":true}""").isReadable)
  }

  @Test
  fun `a slash stays unescaped, and other text is escaped as JSON`() {
    val layout = SearchLayout.read("""{"hidden":["a/b"],"quick":["q\"x"],"v":1,"widgets":[]}""")
    assertTrue(layout.text, layout.text.startsWith("""{"hidden":["a/b"],"quick":["q\"x"],"v":1,"widgets":["""))
  }

  // ---- The sections an earlier version hid

  @Test
  fun `the sections an earlier version hid move into the layout's Hidden once`() {
    val old = SearchSettings(oldHidden = linkedSetOf("Tags", "dateRange", "Camera", "Unknown"), peopleByName = true)
    assertTrue(old.needsMigration)
    val moved = old.migrated()
    assertFalse(moved.needsMigration)
    assertEquals(emptySet<String>(), moved.oldHidden)
    assertTrue(moved.peopleByName)
    val layout = SearchLayout.read(moved.searchLayout)
    assertEquals(listOf(SearchWidgetId.Tags, SearchWidgetId.Camera), layout.hiddenIds(all))
    assertEquals(SearchWidget.defaultQuick, layout.quickIds)
    assertEquals(10, layout.drawn(all).size)
    assertSame(moved, moved.migrated())
  }

  @Test
  fun `a layout the user arranged wins over the old sections, and only a date range hidden changes nothing`() {
    val arranged = """{"hidden":[],"quick":[],"v":1,"widgets":[]}"""
    assertEquals(SearchSettings(searchLayout = arranged), SearchSettings(searchLayout = arranged, oldHidden = setOf("Tags")).migrated())
    assertEquals(SearchSettings(), SearchSettings(oldHidden = setOf("dateRange")).migrated())
  }

  @Test
  fun `the searches an earlier version remembered are erased once, and the rest of its settings stays`() {
    val json = Json { ignoreUnknownKeys = true }
    val earlier = json.decodeFromString(
      SearchSettings.serializer(),
      """{"folded":["People"],"hidden":["Tags"],"peopleByName":true,"pane":false,"recent":{"me":["red car"],"you":{"searches":[{"filters":{}}],"opened":[]}}}""",
    )
    assertTrue(earlier.needsMigration)
    val moved = earlier.migrated()
    assertFalse(moved.needsMigration)
    assertTrue(moved.peopleByName)
    assertEquals(listOf(SearchWidgetId.Tags), SearchLayout.read(moved.searchLayout).hiddenIds { true })
    assertFalse("red car" in json.encodeToString(SearchSettings.serializer(), moved))
    // Alone, they leave a layout never arranged as it is.
    val only = json.decodeFromString(SearchSettings.serializer(), """{"recent":{"me":["red car"]}}""")
    assertTrue(only.needsMigration)
    assertEquals(SearchSettings(), only.migrated())
  }
}
