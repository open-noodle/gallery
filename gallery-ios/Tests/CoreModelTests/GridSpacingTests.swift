import Foundation
import Testing
@testable import CoreModel

/// Where the rows and columns of a page that spaces its bands itself go (the Collections page, #1425): its bands are today's
/// shelves, which carry their own space above their titles, while its cells are cards that carry none.
struct GridSpacingTests {
  private let spacing = GridSpacing(cell: 57, gap: 9, bandGap: 0, lead: 26, inset: 18)

  /// Given a first row of cells, then it starts `lead` below the top: a card does not bring a shelf's space above it.
  @Test func aFirstCellRowStartsALeadDown() {
    #expect(spacing.tops(heights: [57, 57], isBand: [false, false]) == [26, 26 + 57 + 9])
  }

  /// Given a cell row right after a band, then `lead` stands between them; given cells under cells, `gap`.
  @Test func cellsUnderABandStandALeadBelowIt() {
    #expect(spacing.tops(heights: [100, 57, 57], isBand: [true, false, false]) == [0, 126, 126 + 57 + 9])
  }

  /// Given a band after cells, then `bandGap` stands above it.
  @Test func aBandUnderCellsStandsBandGapBelowThem() {
    let spaced = GridSpacing(cell: 57, gap: 9, bandGap: 4, lead: 26)
    #expect(spaced.tops(heights: [57, 80], isBand: [false, true]) == [26, 26 + 57 + 4])
  }

  /// Given only bands (the untouched page), then each starts where the one above ends: today's stack.
  @Test func bandsAloneStackAsToday() {
    #expect(spacing.tops(heights: [120, 0, 104, 200], isBand: [true, true, true, true]) == [0, 120, 120, 224])
  }

  /// Given an inset, then cells stand that far in from each side and share the rest by columns; a band spans the whole width.
  @Test func cellsStandInsideTheInsetAndBandsSpanTheWidth() {
    // 393 wide: 357 for four columns with three gaps of 9, so 82.5 each.
    #expect(spacing.x(column: 0, of: 4, width: 393) == 18)
    #expect(spacing.x(column: 2, of: 4, width: 393) == 18 + 2 * (82.5 + 9))
    #expect(spacing.width(columns: 2, of: 4, width: 393) == 82.5 * 2 + 9)
    #expect(spacing.width(columns: 4, of: 4, width: 393) == 357)
    #expect(spacing.bandWidth(393) == 393)
    #expect(spacing.bandX == 0)
  }

  /// Given no inset and no lead (the defaults), then cells fill the width from its edge, as the Filters page places them.
  @Test func withoutInsetCellsFillTheWidth() {
    let plain = GridSpacing(cell: 57, gap: 9, bandGap: 0)
    #expect(plain.x(column: 1, of: 4, width: 357) == 82.5 + 9)
    #expect(plain.tops(heights: [57, 57], isBand: [false, false]) == [0, 66])
  }
}
