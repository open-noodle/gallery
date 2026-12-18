import Foundation
import Testing
@testable import CoreModel

/// Edit mode's geometry on a page that spaces its bands itself (the Collections page, #1425): where a lifted widget's copy,
/// its gap and its drop land must be where `WidgetGrid` draws the rows, `GridSpacing`'s rule, not the Filters page's uniform
/// rows. A page without spacing keeps the Filters page's geometry exactly (`SearchLayoutGoldenTests`, `WidgetGridLayoutTests`).
struct GridGeometrySpacingTests {
  private typealias Letter = WidgetGridLayoutTests.Letter
  private let spacing = GridSpacing(cell: 57, gap: 9, bandGap: 0, lead: 26, inset: 18)

  private func geometry(_ entries: [GridEntry<Letter>], bands: [Letter: Double], width: Double = 393) -> GridGeometry {
    let packed = WidgetGridLayout<Letter>.pack(entries, columns: 4)
    return GridGeometry(width: width, columns: 4, cell: 57, gap: 9, spacing: spacing).rows(packed, bandHeights: bands)
  }

  /// Given a band, two rows of cells and another band, then each row starts where `GridSpacing` puts it: the first cell row a
  /// lead under the band, the second a gap under that, the band right under the cells.
  @Test func rowTopsAreTheSpacingsTops() {
    let entries = [GridEntry(Letter.b, .row), GridEntry(.a, .small), GridEntry(.d, .row)]
    let g = geometry(entries, bands: [.b: 120, .d: 200])
    let tops = spacing.tops(heights: [120, 57, 57, 200], isBand: [true, false, false, true])
    #expect(g.rowTops == tops)
    #expect(tops == [0, 146, 212, 269])
    let packed = WidgetGridLayout<Letter>.pack(entries, columns: 4)
    #expect(packed.map { g.origin($0).y } == [0, 146, 269])
    #expect(packed.map { g.size($0).y } == [120, 123, 200], "a small cell spans its two rows and the gap between them")
  }

  /// Given cells, then they stand inside the inset and share the rest by columns; a band spans the whole width from its edge.
  @Test func cellsStandInsideTheInsetAndBandsSpanTheWidth() {
    let entries = [GridEntry(Letter.b, .row), GridEntry(.a, .tile), GridEntry(.c, .strip)]
    let g = geometry(entries, bands: [.b: 120])
    let packed = WidgetGridLayout<Letter>.pack(entries, columns: 4)
    #expect(packed.map { g.origin($0).x } == [0, 18, 18 + 82.5 + 9])
    #expect(packed.map { g.size($0).x } == [393, 82.5, 82.5 * 2 + 9])
    #expect(g.pitchX == 82.5 + 9, "a column and its gap, inside the inset: the handle's resize steps")
  }

  /// Given a tile lifted under a band, then where it would land after the band is a lead under it (not a gap), its centre
  /// half a cell lower, inside the inset.
  @Test func landedCentresFollowTheSpacing() {
    let entries = [GridEntry(Letter.b, .row), GridEntry(.d, .row), GridEntry(.a, .tile)]
    let packed = WidgetGridLayout<Letter>.pack(entries, columns: 4)
    let g = GridGeometry(width: 393, columns: 4, cell: 57, gap: 9, spacing: spacing)
    let centres = g.landedCentres(entries, lifted: 2, bandHeights: [.b: 120, .d: 80])
    // Before b: a cell row first, a lead down; between the bands: a lead under b; last: a lead under d.
    let ys: [Double] = [54.5, 174.5, 254.5]
    #expect(centres.map(\.y) == ys)
    #expect(centres.allSatisfy { $0.x == 59.25 })
    #expect(g.rows(packed, bandHeights: [.b: 120, .d: 80]).centre(packed[2]) == centres[2])
  }

  /// Given a row past those measured (a widget carried in below the last), then its top goes on by the same rule.
  @Test func aRowPastTheMeasuredOnesGoesOnByTheRule() {
    let g = geometry([GridEntry(Letter.b, .row)], bands: [.b: 120])
    #expect(g.top(1) == 120 + 26)
    #expect(g.top(2) == 120 + 26 + 57 + 9)
  }

  /// Given no spacing, then nothing of the Filters page's geometry changes: uniform rows, cells from the edge.
  @Test func withoutSpacingTheGeometryIsTheFiltersPages() {
    let plain = GridGeometry(width: 358, columns: 4, cell: 57, gap: 9)
    let tile = PackedGridItem(id: Letter.a, size: .tile, row: 3, column: 2, columns: 1, rows: 1)
    #expect(plain.origin(tile) == GridPoint(x: 2 * (367.0 / 4), y: 3 * 66))
    #expect(plain.rows([tile], bandHeights: [:]) == plain)
  }
}
