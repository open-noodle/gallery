package de.opennoodle.gallery.core.model.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Edit mode's geometry on a page that spaces its bands itself (the Collections page, #1425), the resize handle's wider reach, and how a
 * widget's items share its card: iOS `GridGeometrySpacingTests`, `HandleReachTests` and `TileFitTests`, with their numbers.
 */
class GridEditingNumbersTest {
  private data class L(override val wire: String, override val grid: GridWidget) : GridId

  private val cells = GridWidget(listOf(WidgetSize.Tile, WidgetSize.Strip, WidgetSize.Small, WidgetSize.Medium), WidgetSize.Tile, name = "x", icon = "x")
  private val bands = GridWidget(listOf(WidgetSize.Small, WidgetSize.Row), WidgetSize.Row, bands = setOf(WidgetSize.Row), name = "x", icon = "x")
  private val a = L("a", cells)
  private val c = L("c", cells)
  private val b = L("b", bands)
  private val d = L("d", bands)
  private val spacing = GridSpacing(cell = 57.0, gap = 9.0, bandGap = 0.0, lead = 26.0, inset = 18.0)

  private fun geometry(entries: List<GridEntry<L>>, heights: Map<L, Double>, width: Double = 393.0): GridGeometry =
    GridGeometry(width, 4, 57.0, 9.0, spacing = spacing).rows(WidgetGridLayout.pack(entries, 4), heights)

  /** Given a band, two rows of cells and another band, then each row starts where `GridSpacing` puts it. */
  @Test
  fun rowTopsAreTheSpacingsTops() {
    val entries = listOf(GridEntry(b, WidgetSize.Row), GridEntry(a, WidgetSize.Small), GridEntry(d, WidgetSize.Row))
    val g = geometry(entries, mapOf(b to 120.0, d to 200.0))
    val tops = spacing.tops(listOf(120.0, 57.0, 57.0, 200.0), listOf(true, false, false, true))
    assertEquals(tops, g.rowTops)
    assertEquals(listOf(0.0, 146.0, 212.0, 269.0), tops)
    val packed = WidgetGridLayout.pack(entries, 4)
    assertEquals(listOf(0.0, 146.0, 269.0), packed.map { g.origin(it).y })
    assertEquals("a small cell spans its two rows and the gap between them", listOf(120.0, 123.0, 200.0), packed.map { g.size(it).y })
  }

  /** Given cells, then they stand inside the inset and share the rest by columns; a band spans the whole width from its edge. */
  @Test
  fun cellsStandInsideTheInsetAndBandsSpanTheWidth() {
    val entries = listOf(GridEntry(b, WidgetSize.Row), GridEntry(a, WidgetSize.Tile), GridEntry(c, WidgetSize.Strip))
    val g = geometry(entries, mapOf(b to 120.0))
    val packed = WidgetGridLayout.pack(entries, 4)
    assertEquals(listOf(0.0, 18.0, 18 + 82.5 + 9), packed.map { g.origin(it).x })
    assertEquals(listOf(393.0, 82.5, 82.5 * 2 + 9), packed.map { g.size(it).x })
    assertEquals("a column and its gap, inside the inset", 82.5 + 9, g.pitchX, 1e-9)
  }

  /** Given a tile lifted under a band, then where it would land after the band is a lead under it, inside the inset. */
  @Test
  fun landedCentresFollowTheSpacing() {
    val entries = listOf(GridEntry(b, WidgetSize.Row), GridEntry(d, WidgetSize.Row), GridEntry(a, WidgetSize.Tile))
    val packed = WidgetGridLayout.pack(entries, 4)
    val g = GridGeometry(393.0, 4, 57.0, 9.0, spacing = spacing)
    val heights = mapOf(b to 120.0, d to 80.0)
    val centres = g.landedCentres(entries, 2, heights)
    assertEquals(listOf(54.5, 174.5, 254.5), centres.map { it.y })
    assertTrue(centres.all { it.x == 59.25 })
    assertEquals(centres[2], g.rows(packed, heights).centre(packed[2]))
  }

  /** Given a row past those measured, then its top goes on by the same rule. */
  @Test
  fun aRowPastTheMeasuredOnesGoesOnByTheRule() {
    val g = geometry(listOf(GridEntry(b, WidgetSize.Row)), mapOf(b to 120.0))
    assertEquals(120.0 + 26, g.top(1), 1e-9)
    assertEquals(120.0 + 26 + 57 + 9, g.top(2), 1e-9)
  }

  /** Given no spacing, then nothing of the Filters page's geometry changes. */
  @Test
  fun withoutSpacingTheGeometryIsTheFiltersPages() {
    val plain = GridGeometry(358.0, 4, 57.0, 9.0)
    val tile = PackedGridItem(a, WidgetSize.Tile, 3, 2, 1, 1)
    assertEquals(GridPoint(2 * (367.0 / 4), 3.0 * 66), plain.origin(tile))
    assertEquals(plain, plain.rows(listOf(tile), emptyMap()))
  }

  // ---- HandleReach

  private fun more(w: Double, h: Double) = HandleReach.more(
    HandleReach.Box(w - 27, h - 27, w + 17, h + 17), HandleReach.Box(0.0, 0.0, w, h), reach = 16.0, badge = 44.0, inside = 5.0, gap = 9.0,
  )

  /** Given a large widget, then its handle takes touches 16 further in, but for the strips where a neighbour's − reaches in. */
  @Test
  fun aLargeWidgetsHandleReachesSixteenFurtherIn() {
    assertEquals(HandleReach.Box(257.0, 257.0, 292.0, 292.0), more(300.0, 300.0))
  }

  /** Given every widget size, then what the handle gains stays inside the widget, clear of every −, and no further than 16. */
  @Test
  fun itNeverReachesAMinusNorFurtherOut() {
    var w = 57.0
    while (w <= 420) {
      var h = 57.0
      while (h <= 700) {
        more(w, h)?.let { m ->
          assertFalse("$w×$h", m.meets(HandleReach.Box(-17.0, -17.0, 27.0, 27.0)))
          assertTrue("$w×$h: clear of the neighbours' −s", m.maxX <= w - 8 && m.maxY <= h - 8)
          assertTrue("$w×$h: 16 at most", m.minX >= w - 43 && m.minY >= h - 43)
        }
        h += 7
      }
      w += 3
    }
  }

  /** Given a tile, then its handle gains only what lies beside its own −. */
  @Test
  fun aTileGainsOnlyWhatIsBesideItsMinus() {
    assertEquals(HandleReach.Box(27.0, 27.0, 49.0, 49.0), more(57.0, 57.0))
  }

  // ---- TileFit

  private fun fit(count: Int, columns: Int, rows: Int, aspect: Double, stretch: Boolean) =
    TileFit.rows(count, columns, rows, width = 335.0, height = 205.0, gap = 8.0, aspect = aspect, stretch = stretch)

  /** Given four faces in a widget that holds twelve, then two rows of two larger ones. */
  @Test
  fun fewFacesAreLarger() {
    assertEquals(listOf(2, 2), fit(4, 4, 3, .8, false))
    assertEquals(listOf(4, 4, 4), fit(12, 4, 3, .8, false))
  }

  /** Given few covers, then they stretch to share the widget's width. */
  @Test
  fun fewCoversShareTheWidth() {
    assertEquals(listOf(2, 2), fit(4, 3, 2, 4.0 / 3, true))
    assertEquals(listOf(2), fit(2, 3, 2, 4.0 / 3, true))
  }

  /** Given four covers on the iPad's large Albums card, then two by two, never three and one cover stretched across its row. */
  @Test
  fun fourCoversOnAWideCardNeverStretchOne() {
    assertEquals(listOf(2, 2), TileFit.rows(4, 3, 2, width = 491.0, height = 218.0, gap = 12.0, aspect = 1.3, stretch = true))
  }

  /**
   * Given four faces on a wide, tall card where a face reaches its largest (160 and its name: 147.2 at 0.8) in one row or in two, then
   * two by two: past its largest a face grows no more. Without the cap, the single row's taller places win.
   */
  @Test
  fun facesAtTheirLargestShareTheCardInRows() {
    assertEquals(listOf(2, 2), TileFit.rows(4, 4, 2, width = 996.0, height = 412.0, gap = 12.0, aspect = .8, stretch = false, largest = 147.2))
    assertEquals(listOf(4), TileFit.rows(4, 4, 2, width = 996.0, height = 412.0, gap = 12.0, aspect = .8, stretch = false))
  }

  /** Given four faces on a half-width tablet card (493 by 218), then one row: no face reaches its largest, and a row's are larger. */
  @Test
  fun facesShortOfTheirLargestKeepTheLargerRow() {
    assertEquals(listOf(4), TileFit.rows(4, 4, 2, width = 493.5, height = 218.5, gap = 12.0, aspect = .8, stretch = false, largest = 147.2))
  }

  /** Given three faces on a phone's extra large card, every arrangement at their largest, then one above another: no place empty. */
  @Test
  fun threeFacesAtTheirLargestLeaveNoPlaceEmpty() {
    assertEquals(listOf(1, 1, 1), TileFit.rows(3, 3, 4, width = 366.0, height = 614.7, gap = 12.0, aspect = .8, stretch = false, largest = 147.2))
  }

  /** Given memories, then two then one stretched; one alone fills the widget; more than it holds fill it; none is nothing. */
  @Test
  fun whatIsThereFillsTheWidget() {
    assertEquals(listOf(2, 1), fit(3, 2, 2, .75, true))
    assertEquals(listOf(1), fit(1, 4, 3, .8, false))
    assertEquals(listOf(1), fit(1, 3, 2, 4.0 / 3, true))
    assertEquals(listOf(3, 3), fit(20, 3, 2, 4.0 / 3, true))
    assertEquals(emptyList<Int>(), fit(0, 3, 2, 4.0 / 3, true))
  }
}
