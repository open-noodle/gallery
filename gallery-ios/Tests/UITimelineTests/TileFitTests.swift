import Foundation
import Testing
@testable import UITimeline

/// How a widget's few items fill its card (#1425): a large People card with four people, a large Albums card with four
/// albums. The answer is how many items each row holds.
struct TileFitTests {
  /// A large widget's room on a phone, inside its card: about 335 by 205 points.
  private func fit(_ count: Int, columns: Int, rows: Int, aspect: Double, stretch: Bool) -> [Int] {
    TileFit.rows(count: count, maxColumns: columns, maxRows: rows, width: 335, height: 205, gap: 8, aspect: aspect, stretch: stretch)
  }

  /// Given four faces of a card that holds twelve, then two rows of two: the largest faces, no empty rows below.
  @Test func fewFacesGrowIntoTheCard() {
    #expect(fit(4, columns: 4, rows: 3, aspect: 0.8, stretch: false) == [2, 2])
  }

  /// Given as many faces as the card holds, then its whole grid, as before.
  @Test func aFullCardKeepsItsGrid() {
    #expect(fit(12, columns: 4, rows: 3, aspect: 0.8, stretch: false) == [4, 4, 4])
  }

  /// Given four covers of a card that holds six, then two by two, every place filled.
  @Test func fourCoversFillTwoByTwo() {
    #expect(fit(4, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) == [2, 2])
  }

  /// Given four covers on the iPad's large Albums card (about 491 by 218 points, three columns allowed), then two by two:
  /// never three and one cover stretched across the whole row, the place furthest from a cover's shape.
  @Test func fourCoversOnAWideCardNeverStretchOne() {
    #expect(
      TileFit.rows(count: 4, maxColumns: 3, maxRows: 2, width: 491, height: 218, gap: 12, aspect: 1.3, stretch: true) == [2, 2])
  }

  /// Given two covers, then side by side, each as tall as the card.
  @Test func twoCoversStandSideBySide() {
    #expect(fit(2, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) == [2])
  }

  /// Given three memories of a card that holds four, then two above and one below that takes the whole row.
  @Test func anOddLastItemTakesItsRow() {
    #expect(fit(3, columns: 2, rows: 2, aspect: 0.75, stretch: true) == [2, 1])
  }

  /// Given one item, then one place, the whole card.
  @Test func oneItemIsTheWholeCard() {
    #expect(fit(1, columns: 4, rows: 3, aspect: 0.8, stretch: false) == [1])
    #expect(fit(1, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) == [1])
  }

  /// Given more items than places, then the card's full grid and no more; none, nothing.
  @Test func moreThanTheCardHoldsIsItsGrid() {
    #expect(fit(20, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) == [3, 3])
    #expect(fit(0, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) == [])
  }

  /// Given four faces on a wide, tall card where a face reaches its largest (160 points and its name: 145.6 at 0.8) in one row
  /// or in two, then two by two: past its largest a face grows no more, so the single row only leaves the card empty below.
  /// Without the cap the single row's taller places win.
  @Test func facesAtTheirLargestShareTheCardInRows() {
    #expect(
      TileFit.rows(
        count: 4, maxColumns: 4, maxRows: 2, width: 996, height: 412, gap: 12, aspect: 0.8, stretch: false, largest: 145.6)
        == [2, 2])
    #expect(TileFit.rows(count: 4, maxColumns: 4, maxRows: 2, width: 996, height: 412, gap: 12, aspect: 0.8, stretch: false) == [4])
  }

  /// Given four faces on the iPad's large People card (about 493 by 218 points), then one row: no face reaches its largest,
  /// and a row's faces (about 106 points) are larger than two rows' (about 81).
  @Test func facesShortOfTheirLargestKeepTheLargerRow() {
    #expect(
      TileFit.rows(
        count: 4, maxColumns: 4, maxRows: 2, width: 493.5, height: 218.5, gap: 12, aspect: 0.8, stretch: false, largest: 145.6)
        == [4])
  }

  /// Given three faces on the phone's extra large People card (about 366 by 615 points), where every arrangement draws them at
  /// their largest, then one above another: no empty place, and the card's height filled.
  @Test func threeFacesAtTheirLargestLeaveNoPlaceEmpty() {
    #expect(
      TileFit.rows(
        count: 3, maxColumns: 3, maxRows: 4, width: 366, height: 614.7, gap: 12, aspect: 0.8, stretch: false, largest: 145.6)
        == [1, 1, 1])
  }
}
