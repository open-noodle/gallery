import Foundation
import Testing
@testable import CoreModel

/// The widget grid's engine beyond what the Filters page uses (#1425): bands, which stand on a row of their own at the height
/// they measure and are a barrier to the packer; the row tops they make; inserting and removing an entry; and ids the page
/// does not know.
struct WidgetGridLayoutTests {
  /// A page of letters: `b` and `d` are bands at Row, the others cells. `p…` stands for a pin: any text after it.
  enum Letter: GridID {
    case a, b, c, d, e
    case pin(String)

    init?(rawValue: String) {
      switch rawValue {
      case "a": self = .a
      case "b": self = .b
      case "c": self = .c
      case "d": self = .d
      case "e": self = .e
      default:
        guard rawValue.hasPrefix("pin:") else { return nil }
        self = .pin(String(rawValue.dropFirst(4)))
      }
    }

    var rawValue: String {
      switch self {
      case .a: "a"
      case .b: "b"
      case .c: "c"
      case .d: "d"
      case .e: "e"
      case let .pin(text): "pin:\(text)"
      }
    }

    var grid: GridWidget {
      switch self {
      case .b, .d:
        GridWidget(sizes: [.small, .row], defaultSize: .row, bands: [.row], name: rawValue, icon: "rectangle")
      case .pin:
        GridWidget(sizes: [.tile, .strip, .small], defaultSize: .tile, removal: .remove, name: "pin", icon: "pin")
      default:
        GridWidget(sizes: [.tile, .strip, .small, .medium], defaultSize: .tile, name: rawValue, icon: "square")
      }
    }
  }

  private typealias Layout = WidgetGridLayout<Letter>
  private let all: (Letter) -> Bool = { _ in true }

  private func places(_ entries: [GridEntry<Letter>], columns: Int = 4) -> [String] {
    Layout.pack(entries, columns: columns).map {
      "\($0.id.rawValue) \($0.row),\($0.column) \($0.columns)×\($0.rows)\($0.isBand ? " band" : "")"
    }
  }

  private func ids(_ layout: Layout) -> [String] { layout.drawn(all).map(\.id.rawValue) }

  // MARK: Bands

  /// Given a tile, a band and a tile on 4 columns, when packed, then the band has a row of its own across the grid, and the
  /// tile after it stands below it: it never fills the hole beside the first tile.
  @Test func aBandIsABarrier() {
    let entries = [GridEntry(Letter.a, .tile), GridEntry(.b, .row), GridEntry(.c, .tile)]
    #expect(places(entries) == ["a 0,0 1×1", "b 1,0 4×1 band", "c 2,0 1×1"])
  }

  /// Given cells before and after two bands in a row, then each run of cells packs first-fit on its own, below the band before
  /// it, and two bands follow each other.
  @Test func cellsPackFirstFitBetweenBands() {
    let entries = [
      GridEntry(Letter.a, .small), GridEntry(.c, .tile), GridEntry(.b, .row), GridEntry(.d, .row), GridEntry(.e, .strip),
      GridEntry(.pin("x"), .small), GridEntry(.pin("y"), .tile),
    ]
    #expect(places(entries) == [
      "a 0,0 2×2", "c 0,2 1×1", "b 2,0 4×1 band", "d 3,0 4×1 band", "e 4,0 2×1", "pin:x 4,2 2×2", "pin:y 5,0 1×1",
    ])
    // At two columns a band is still the whole width.
    #expect(places(entries, columns: 2).filter { $0.hasSuffix("band") } == ["b 3,0 2×1 band", "d 4,0 2×1 band"])
  }

  /// Given a band first, then it stands on row 0.
  @Test func aBandFirstStandsOnTheFirstRow() {
    #expect(places([GridEntry(Letter.b, .row), GridEntry(.a, .tile)]) == ["b 0,0 4×1 band", "a 1,0 1×1"])
  }

  /// Given a band's widget at a size that is not a band, then it is a cell like any other.
  @Test func aBandWidgetAtACellSizeIsACell() {
    #expect(places([GridEntry(Letter.a, .tile), GridEntry(.b, .small), GridEntry(.c, .tile)])
      == ["a 0,0 1×1", "b 0,1 2×2", "c 0,3 1×1"])
  }

  /// Given entries without bands, then the packer places them exactly as the Filters page's packer did.
  @Test func withoutBandsThePackerIsUnchanged() {
    for seed in 0..<200 {
      var n = seed
      let entries = SearchWidgetID.allCases.map { id -> WidgetEntry in
        n = (n &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
        return WidgetEntry(id, id.descriptor.sizes[n % id.descriptor.sizes.count])
      }
      for columns in [2, 4, 8, 12] {
        let packed = WidgetGridLayout<SearchWidgetID>.pack(entries, columns: columns)
        #expect(packed == Self.firstFit(entries, columns: columns), "seed \(seed) at \(columns)")
        #expect(packed.allSatisfy { !$0.isBand })
      }
    }
  }

  /// The Filters packer as it was before bands, kept here to compare with.
  static func firstFit(_ entries: [WidgetEntry], columns grid: Int) -> [PackedWidget] {
    var taken: [[Bool]] = []
    func isFree(_ row: Int, _ column: Int, _ w: Int, _ h: Int) -> Bool {
      for r in row..<(row + h) where r < taken.count {
        for c in column..<(column + w) where taken[r][c] { return false }
      }
      return true
    }
    return entries.map { entry in
      let (w, h) = entry.size.span(columns: grid)
      var row = 0
      while true {
        for column in 0...(grid - w) where isFree(row, column, w, h) {
          while taken.count < row + h { taken.append(Array(repeating: false, count: grid)) }
          for r in row..<(row + h) { for c in column..<(column + w) { taken[r][c] = true } }
          return PackedWidget(id: entry.id, size: entry.size, row: row, column: column, columns: w, rows: h)
        }
        row += 1
      }
    }
  }

  /// Given a tile after a band, when the list is put in packed order, then it stays after the band.
  @Test func thePackedOrderKeepsTheBarrier() {
    let layout = Layout(entries: [GridEntry(.a, .tile), GridEntry(.b, .row), GridEntry(.c, .tile)])
    #expect(layout.inPackedOrder(all).widgets.map(\.id) == ["a", "b", "c"])
  }

  // MARK: Row tops

  /// Given rows of heights [cell, 200, cell], then their tops are 0, cell + gap, and cell + gap + 200 + gap.
  @Test func rowTopsFollowTheRowHeights() {
    let g = GridGeometry(width: 358, columns: 4, cell: 57, gap: 9, rowHeights: [57, 200, 57])
    #expect(g.rowTops == [0, 66, 275])
    let band = PackedGridItem(id: Letter.b, size: .row, row: 1, column: 0, columns: 4, rows: 1, isBand: true)
    #expect(g.origin(band).y == 66)
    #expect(g.size(band).y == 200)
    let after = PackedGridItem(id: Letter.c, size: .small, row: 2, column: 2, columns: 2, rows: 2)
    #expect(g.origin(after).y == 275)
    #expect(g.size(after).y == 123)
  }

  /// Given no bands, then each row's top is exactly row × (cell + gap), at any cell height.
  @Test func withoutBandsRowTopsAreUniform() {
    for cell in [57.0, 61.333333333333336, 70.1] {
      let g = GridGeometry(width: 358, columns: 4, cell: cell, gap: 9, rowHeights: Array(repeating: cell, count: 40))
      for r in 0..<40 { #expect(g.rowTops[r] == Double(r) * (cell + 9)) }
      #expect(GridGeometry(width: 358, columns: 4, cell: cell, gap: 9).top(23) == 23 * (cell + 9))
    }
  }

  /// Given a band measured 200 pt high, when a tile is lifted, then the landed centres below the band are lower by its height.
  @Test func landedCentresGoThroughTheRowTops() {
    let g = GridGeometry(width: 358, columns: 4, cell: 57, gap: 9)
    let entries = [GridEntry(Letter.a, .tile), GridEntry(.b, .row), GridEntry(.c, .tile)]
    let centres = g.landedCentres(entries, lifted: 0, bandHeights: [.b: 200])
    // a at the start; after b, below the 200 pt band on row 0: 200 + 9, plus half a cell.
    #expect(centres.map(\.y) == [28.5, 237.5, 237.5])
  }

  // MARK: Insert and remove

  /// Given [a, b], when c is inserted as a tile at 1, then the drawn order is [a, c, b], the layout is edited and in packed order.
  @Test func insertPlacesAmongTheDrawn() {
    var layout = Layout(entries: [GridEntry(.a, .tile), GridEntry(.b, .row)])
    layout.insert(.c, size: .tile, at: 1, all)
    #expect(ids(layout) == ["a", "c", "b"])
    #expect(layout.widgets.map(\.size) == ["tile", "tile", "row"])
    #expect(layout.isEdited)
    #expect(layout.inPackedOrder(all) == layout)
  }

  /// Given an entry this app does not draw after a, when c is inserted at 1, then it stays after a, and a pin inserted past
  /// the end goes last.
  @Test func insertKeepsUndrawnEntriesWithTheirWidget() {
    var layout = Layout(widgets: [.init(id: "a", size: "tile"), .init(id: "zz", size: "tile"), .init(id: "b", size: "row")], hidden: ["c"])
    layout.insert(.c, size: .strip, at: 1, all)
    #expect(layout.widgets.map(\.id) == ["a", "zz", "c", "b"])
    #expect(layout.hidden.isEmpty, "out of Hidden")
    layout.insert(.pin("x"), size: .tile, at: 99, all)
    #expect(layout.widgets.map(\.id).last == "pin:x")
  }

  /// Given an entry already drawn, when it is inserted elsewhere, then it moves there at the new size, once.
  @Test func insertOfADrawnEntryMovesIt() {
    var layout = Layout(entries: [GridEntry(.a, .tile), GridEntry(.c, .tile), GridEntry(.e, .tile)])
    layout.insert(.e, size: .strip, at: 0, all)
    #expect(layout.drawn(all).map { "\($0.id.rawValue):\($0.size.rawValue)" } == ["e:strip", "a:tile", "c:tile"])
  }

  /// Given [a, b], when b is removed, then its entry is gone and it is not in Hidden.
  @Test func removeDeletesTheEntry() {
    var layout = Layout(entries: [GridEntry(.a, .tile), GridEntry(.pin("x"), .small), GridEntry(.b, .row)])
    layout.remove(.pin("x"), all)
    #expect(layout.widgets.map(\.id) == ["a", "b"])
    #expect(layout.hidden.isEmpty)
    #expect(layout.isEdited)
    layout.remove(.b, all)
    #expect(layout.widgets.map(\.id) == ["a"])
    #expect(layout.hiddenIds(all).isEmpty)
  }

  // MARK: Every edit across bands

  /// Given cells around two bands, when each edit of the editor runs in turn, then the drawn order, sizes and Hidden are those
  /// the packer gives with the band barrier: VoiceOver's moves, a resize that turns a band into cells, the handle's next
  /// size, hide, restore, a drop with sizes, and reset.
  @Test func everyEditWorksAcrossBands() {
    func drawn(_ l: Layout) -> [String] { l.drawn(all).map { "\($0.id.rawValue):\($0.size.rawValue)" } }
    var layout = Layout(entries: [GridEntry(.a, .tile), GridEntry(.b, .row), GridEntry(.c, .strip), GridEntry(.d, .row), GridEntry(.e, .tile)])
    #expect(layout.position(of: .c, all) == GridPosition(index: 3, count: 5))
    let moved1 = layout.moveEarlier(.c, all)
    #expect(moved1)
    #expect(ids(layout) == ["a", "c", "b", "d", "e"])
    #expect(layout.position(of: .c, all) == GridPosition(index: 2, count: 5))
    let moved2 = layout.moveToEnd(.a, all)
    #expect(moved2)
    #expect(ids(layout) == ["c", "b", "d", "e", "a"])
    layout.resize(.b, to: .small, all)
    #expect(drawn(layout) == ["c:strip", "b:small", "d:row", "e:tile", "a:tile"])
    #expect(layout.nextSize(of: .b, all) == .row)
    layout.hide(.d, all)
    #expect(ids(layout) == ["c", "b", "e", "a"])
    #expect(layout.hiddenIds(all) == [.d])
    layout.restore(.d, all)
    #expect(drawn(layout) == ["c:strip", "b:small", "e:tile", "a:tile", "d:row"])
    let moved3 = layout.moveLater(.e, all)
    #expect(moved3)
    #expect(ids(layout) == ["c", "b", "a", "e", "d"])
    let moved4 = layout.moveToStart(.d, all)
    #expect(moved4)
    #expect(ids(layout) == ["d", "c", "b", "a", "e"])
    let moved5 = layout.moveEarlier(.d, all)
    #expect(!moved5)
    layout.arrange([GridEntry(.e, .medium), GridEntry(.d, .row), GridEntry(.c, .strip), GridEntry(.b, .small), GridEntry(.a, .tile)], all)
    #expect(places(layout.drawn(all)) == ["e 0,0 4×2", "d 2,0 4×1 band", "c 3,0 2×1", "b 3,2 2×2", "a 4,0 1×1"])
    layout.reset(Layout(entries: [GridEntry(.a, .tile), GridEntry(.b, .row)]))
    #expect(layout.widgets.map { "\($0.id):\($0.size)" } == ["a:tile", "b:row"])
    #expect(layout.hidden.isEmpty && layout.isEdited)
  }

  /// Given a widget that does not offer the stored size, then it is drawn at the nearest it offers, the default on a tie or
  /// for a size this app does not know.
  @Test func aSizeNotOfferedIsDrawnAtTheNearest() {
    #expect(Letter.b.grid.drawnSize("medium") == .row)
    #expect(Letter.b.grid.drawnSize("tile") == .small)
    #expect(Letter.b.grid.drawnSize("giant") == .row)
    #expect(Letter.a.grid.drawnSize("large") == .medium)
    #expect(Letter.a.grid.drawnSize("row") == .medium)
  }

  /// Given two columns, then wide sizes fold to two columns and keep their rows; at four and more each size is itself.
  @Test func theTwoColumnMapping() {
    let spans = { (columns: Int) in WidgetSize.allCases.map { s in s.span(columns: columns) }.map { "\($0.columns)x\($0.rows)" } }
    #expect(spans(2) == ["1x1", "2x1", "2x2", "2x1", "2x2", "2x4", "2x10"])
    #expect(spans(4) == ["1x1", "2x1", "2x2", "4x1", "4x2", "4x4", "4x10"])
    #expect(spans(12) == spans(4))
  }

  /// A section of the Collections page: small, medium as a band, large and extra large.
  private let section = GridWidget(sizes: [.small, .medium, .large, .xlarge], defaultSize: .medium, bands: [.medium], name: "s", icon: "s")

  /// Given a section at large, when its handle is dragged down past halfway to ten rows (and the favour its size has), then it
  /// is extra large; dragged back up as far, it is large again; a row's drag keeps large. On two columns the same.
  @Test func aHandleDragReachesExtraLargeAndBack() {
    let pitch = GridPoint(x: 93.75, y: 66)
    func drag(_ from: WidgetSize, _ rows: Double, columns: Int = 4) -> WidgetSize {
      section.resized(
        from: from, current: from, moved: GridPoint(x: 0, y: rows * pitch.y), pitch: pitch, columns: columns, nearRightEdge: false,
        bias: 0.45)
    }
    #expect(drag(.large, 3.5) == .xlarge)
    #expect(drag(.large, 6) == .xlarge, "as far as ten rows")
    #expect(drag(.large, 1) == .large)
    #expect(drag(.xlarge, -3.5) == .large)
    #expect(drag(.large, 3.5, columns: 2) == .xlarge)
  }

  /// Given the Filters page's widgets, then none offers extra large: it is the Collections page's alone.
  @Test func noFiltersWidgetOffersExtraLarge() {
    #expect(SearchWidgetID.allCases.allSatisfy { !$0.grid.sizes.contains(.xlarge) })
  }

  /// Given a stored extra large on a widget that does not offer it, then it is drawn at its nearest offered size.
  @Test func extraLargeNotOfferedIsDrawnAtTheNearest() {
    #expect(Letter.a.grid.drawnSize("xlarge") == .medium)
    #expect(section.drawnSize("xlarge") == .xlarge)
    #expect(GridWidget(sizes: [.small, .large], defaultSize: .small, name: "x", icon: "x").drawnSize("xlarge") == .large)
  }

  // MARK: Ids

  /// Given stored ids, then a known one reads back as itself and an unknown one gives nil: its entry stays where it is,
  /// undrawn.
  @Test func idsRoundTripAndUnknownOnesStayUndrawn() {
    for id in [Letter.a, .d, .pin("{\"album\":\"x\"}")] { #expect(Letter(rawValue: id.rawValue) == id) }
    #expect(Letter(rawValue: "lens") == nil)
    var layout = Layout(widgets: [.init(id: "lens", size: "huge"), .init(id: "c", size: "tile"), .init(id: "a", size: "tile")], hidden: [])
    #expect(ids(layout) == ["c", "a"])
    layout.move(.a, to: 0, all)
    #expect(layout.widgets.map(\.id) == ["lens", "a", "c"])
    #expect(layout.widgets.first?.size == "huge")
  }

  /// Given a widget that is removed rather than hidden, then its descriptor says so.
  @Test func removalIsTheDescriptors() {
    #expect(Letter.pin("x").grid.removal == .remove)
    #expect(Letter.a.grid.removal == .hide)
    #expect(SearchWidgetID.allCases.allSatisfy { id in id.grid.removal == .hide && id.grid.sizes.allSatisfy { id.grid.height($0) == .cells } })
  }
}
