package de.opennoodle.gallery.core.model.grid

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Where the rows and columns of a page that spaces its bands itself go (the Collections page, #1425): its bands are today's shelves,
 * which carry their own space above their titles, while its cells are cards that carry none. Ported from the iOS build's
 * `GridSpacingTests`, with its numbers.
 */
class GridSpacingTest {
  private val spacing = GridSpacing(cell = 57.0, gap = 9.0, bandGap = 0.0, lead = 26.0, inset = 18.0)

  /** Given a first row of cells, then it starts `lead` below the top: a card does not bring a shelf's space above it. */
  @Test
  fun aFirstCellRowStartsALeadDown() {
    assertEquals(listOf(26.0, 26.0 + 57 + 9), spacing.tops(listOf(57.0, 57.0), listOf(false, false)))
  }

  /** Given a cell row right after a band, then `lead` stands between them; given cells under cells, `gap`. */
  @Test
  fun cellsUnderABandStandALeadBelowIt() {
    assertEquals(listOf(0.0, 126.0, 126.0 + 57 + 9), spacing.tops(listOf(100.0, 57.0, 57.0), listOf(true, false, false)))
  }

  /** Given a band after cells, then `bandGap` stands above it. */
  @Test
  fun aBandUnderCellsStandsBandGapBelowThem() {
    val spaced = GridSpacing(cell = 57.0, gap = 9.0, bandGap = 4.0, lead = 26.0)
    assertEquals(listOf(26.0, 26.0 + 57 + 4), spaced.tops(listOf(57.0, 80.0), listOf(false, true)))
  }

  /** Given only bands (the untouched page), then each starts where the one above ends: today's stack. */
  @Test
  fun bandsAloneStackAsToday() {
    assertEquals(listOf(0.0, 120.0, 120.0, 224.0), spacing.tops(listOf(120.0, 0.0, 104.0, 200.0), listOf(true, true, true, true)))
  }

  /** Given an inset, then cells stand that far in from each side and share the rest by columns; a band spans the whole width. */
  @Test
  fun cellsStandInsideTheInsetAndBandsSpanTheWidth() {
    // 393 wide: 357 for four columns with three gaps of 9, so 82.5 each.
    assertEquals(18.0, spacing.x(0, 4, 393.0), 0.0)
    assertEquals(18.0 + 2 * (82.5 + 9), spacing.x(2, 4, 393.0), 0.0)
    assertEquals(82.5 * 2 + 9, spacing.width(2, 4, 393.0), 0.0)
    assertEquals(357.0, spacing.width(4, 4, 393.0), 0.0)
    assertEquals(393.0, spacing.bandWidth(393.0), 0.0)
    assertEquals(0.0, spacing.bandX, 0.0)
  }

  /** Given no inset and no lead (the defaults), then cells fill the width from its edge, as the Filters page places them. */
  @Test
  fun withoutInsetCellsFillTheWidth() {
    val plain = GridSpacing(cell = 57.0, gap = 9.0, bandGap = 0.0)
    assertEquals(82.5 + 9, plain.x(1, 4, 357.0), 0.0)
    assertEquals(listOf(0.0, 66.0), plain.tops(listOf(57.0, 57.0), listOf(false, false)))
  }

  /**
   * Given a width, then as many columns as the Filters page would have (the iOS build's `SearchLayout.columns`): four on a phone, steps
   * of four on a wider screen up to twelve, two at large text and steps of two.
   */
  @Test
  fun columnsGrowByFourOnWideScreens() {
    fun columns(width: Double, large: Boolean = false) = GridColumns.columns(width, 9.0, large)
    assertEquals(4, columns(320.0))
    assertEquals(4, columns(383.0))
    assertEquals(4, columns(600.0))
    assertEquals(8, columns(700.0))
    assertEquals(12, columns(1072.0))
    assertEquals(12, columns(3000.0))
    assertEquals(2, columns(383.0, large = true))
    assertEquals(4, columns(700.0, large = true))
    assertEquals(4, columns(0.0))
  }
}
