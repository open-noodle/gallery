package de.opennoodle.gallery.core.model.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * What the shared fixture (`fixtures/widget_grid`) cannot say as answers: properties of the packer over random layouts, as the iOS
 * build's `WidgetGridLayoutTests` checks them. The answers themselves are `WidgetGridFixtureTest`'s (`testing:fixtures`).
 */
class WidgetGridLayoutTest {
  private data class W(override val wire: String, override val grid: GridWidget) : GridId

  private val cell = GridWidget(listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Small, WidgetSize.Medium, WidgetSize.Large), WidgetSize.Tile, name = "x", icon = "x")
  private val band = GridWidget(listOf(WidgetSize.Small, WidgetSize.Row), WidgetSize.Row, bands = setOf(WidgetSize.Row), name = "x", icon = "x")

  private fun random(seed: Int, bands: Boolean): List<GridEntry<W>> {
    val r = Random(seed)
    return (0 until 4 + r.nextInt(14)).map { k ->
      if (bands && r.nextInt(4) == 0) GridEntry(W("b$k", band), WidgetSize.Row) else GridEntry(W("c$k", cell), cell.sizes[r.nextInt(cell.sizes.size)])
    }
  }

  /** Given 300 random layouts with bands, then a band has a whole row to itself, and nothing on either side of it in the list crosses it. */
  @Test
  fun aBandIsABarrierInEveryLayout() {
    for (seed in 0 until 300) for (columns in listOf(2, 4, 8)) {
      val entries = random(seed, bands = true)
      val packed = WidgetGridLayout.pack(entries, columns)
      assertEquals(entries.map { it.id }, packed.map { it.id })
      val cells = mutableSetOf<Pair<Int, Int>>()
      for (p in packed) for (r in p.row until p.row + p.rows) for (c in p.column until p.column + p.columns) {
        assertTrue("overlap at $r,$c (seed $seed)", cells.add(r to c))
      }
      packed.forEachIndexed { i, b ->
        if (!b.isBand) return@forEachIndexed
        assertEquals(0, b.column)
        assertEquals(columns, b.columns)
        for (before in packed.take(i)) assertTrue("${before.id} after band ${b.id} (seed $seed)", before.row + before.rows <= b.row)
        for (after in packed.drop(i + 1)) assertTrue("${after.id} before band ${b.id} (seed $seed)", after.row > b.row)
      }
    }
  }

  /** Given band-free layouts, then the rows are the first-fit rows, packed from the top: a band-free list is one run. */
  @Test
  fun withoutBandsTheWholeListIsOneRun() {
    for (seed in 0 until 300) {
      val entries = random(seed, bands = false)
      val packed = WidgetGridLayout.pack(entries, 4)
      // Splitting the list at any point and packing the halves in one call must not change where the first half goes.
      val half = entries.size / 2
      assertEquals(WidgetGridLayout.pack(entries.take(half), 4), packed.take(half))
      // Nothing starts below a row that still had room for it when it was placed: the first widget is at the top.
      assertEquals(0, packed.first().row)
    }
  }

  /** Given row heights from a band, then rowTops sum them, and without bands every top is row × (cell + gap) exactly. */
  @Test
  fun rowTopsFollowTheBands() {
    val g = GridGeometry(358.0, 4, 57.0, 9.0)
    val packed = WidgetGridLayout.pack(listOf(GridEntry(W("c", cell), WidgetSize.Tile), GridEntry(W("b", band), WidgetSize.Row), GridEntry(W("d", cell), WidgetSize.Small)), 4)
    val tall = g.rows(packed, mapOf(packed[1].id to 200.0))
    assertEquals(listOf(0.0, 66.0, 275.0, 341.0), tall.rowTops)
    assertEquals(GridPoint(0.0, 275.0), tall.origin(packed[2]))
    assertEquals(123.0, tall.size(packed[2]).y, 0.0)
    assertEquals(g, g.rows(packed, emptyMap()))
    for (row in 0 until 20) assertEquals(row * 66.0, g.top(row), 0.0)
  }
}
