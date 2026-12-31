import Testing
@testable import CoreModel

/// The Filters page's grid over many layouts, and on wide screens. The packer, the stored layout and its edits are the cases of
/// `gallery-android/fixtures/search_layout` (`SearchLayoutFixtureTests`).
struct SearchLayoutTests {
  /// Row, column, columns × rows of each entry, in the order given.
  private func places(_ entries: [WidgetEntry], columns: Int = 4) -> [String] {
    SearchLayout.pack(entries, columns: columns).map { "\($0.id.rawValue) \($0.row),\($0.column) \($0.columns)×\($0.rows)" }
  }

  /// Every widget four columns wide starts at the first column, after any order of narrower ones.
  @Test func aWideWidgetNeverLandsMidRow() {
    for seed in 0..<200 {
      var n = seed
      let layout = SearchWidgetID.allCases.map { id -> WidgetEntry in
        let widget = id.descriptor
        n = (n &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
        return WidgetEntry(id, widget.sizes[n % widget.sizes.count])
      }
      var cells = Set<[Int]>()
      for p in SearchLayout.pack(layout) {
        if p.columns == 4 { #expect(p.column == 0) }
        #expect(p.column + p.columns <= 4)
        for r in p.row..<(p.row + p.rows) {
          for c in p.column..<(p.column + p.columns) { #expect(cells.insert([r, c]).inserted, "\(p.id) overlaps") }
        }
      }
    }
  }

  /// Given the page's width, then a phone has four columns, or two at accessibility text sizes; a wider screen has as
  /// many more as fit at a phone's spacing, four at a time (two at a time at accessibility sizes), up to twelve: an iPad uses
  /// its width rather than a phone's column in the middle.
  @Test func aWideScreenHasMoreColumns() {
    func columns(_ width: Double, large: Bool = false) -> Int { SearchLayout.columns(width: width, gap: 9, isLargeText: large) }
    // The narrowest phone, the widest, and either in landscape.
    #expect([343, 370, 408].map { columns($0) } == [4, 4, 4])
    #expect([343, 408].map { columns($0, large: true) } == [2, 2])
    #expect(columns(800) == 8 && columns(800, large: true) == 4)
    // iPads: mini and 11-inch upright, 11-inch and 13-inch on their side.
    #expect([712, 802, 1162, 1334].map { columns($0) } == [8, 8, 12, 12])
    #expect([802, 1162].map { columns($0, large: true) } == [4, 6])
    #expect(columns(4_000) == 12 && columns(0) == 4 && columns(0, large: true) == 2)
  }

  /// Given eight columns, then the first-run layout packs two wide widgets side by side, none overlapping or past the edge.
  @Test func eightColumnsPackSideBySide() {
    let packed = SearchLayout.pack(SearchWidget.defaultLayout, columns: 8)
    var cells = Set<[Int]>()
    for p in packed {
      #expect(p.column + p.columns <= 8)
      for r in p.row..<(p.row + p.rows) { for c in p.column..<(p.column + p.columns) { #expect(cells.insert([r, c]).inserted) } }
    }
    #expect(places(SearchWidget.defaultLayout, columns: 8).prefix(3) == ["people 0,0 2×2", "when 0,2 2×2", "places 0,4 4×2"])
    #expect((packed.map { $0.row + $0.rows }.max() ?? 0) < (SearchLayout.pack(SearchWidget.defaultLayout).map { $0.row + $0.rows }.max() ?? 0))
  }
}
