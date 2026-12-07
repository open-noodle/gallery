import Foundation
import Testing
@testable import CoreModel

/// The Filters page's layout (search spec 6.6 "The layout model" and "Kept"): one first-fit packer places an ordered list of
/// (widget, size); the list is kept in packed reading order; `searchLayout` is read with its versioning rules.
struct SearchLayoutTests {
  /// Row, column, columns × rows of each entry, in the order given.
  private func places(_ entries: [WidgetEntry], columns: Int = 4) -> [String] {
    SearchLayout.pack(entries, columns: columns).map { "\($0.id.rawValue) \($0.row),\($0.column) \($0.columns)×\($0.rows)" }
  }

  // MARK: The packer

  /// Given the first-run layout, then each widget stands where the mockup's `pack(DEF_TILES)` puts it.
  @Test func theFirstRunLayoutPacksAsTheMockup() {
    #expect(places(SearchWidget.defaultLayout) == [
      "people 0,0 2×2", "when 0,2 2×2", "places 2,0 4×2", "favorites 4,0 1×1", "mediaType 4,1 2×1", "archived 4,3 1×1",
      "rating 5,0 4×1", "tags 6,0 2×1", "camera 6,2 2×1", "text 7,0 4×1", "albums 8,0 1×1", "untagged 8,1 1×1",
    ])
  }

  /// Given a tile, a Row and a tile, then the Row wraps to the next row whole, and the second tile takes the first free cell
  /// in reading order, beside the first: the packer fills only by first fit.
  @Test func aWideWidgetNeverLandsMidRow() {
    let entries = [WidgetEntry(.favorites, .tile), WidgetEntry(.rating, .row), WidgetEntry(.archived, .tile)]
    #expect(places(entries) == ["favorites 0,0 1×1", "rating 1,0 4×1", "archived 0,1 1×1"])
    // Every widget four columns wide starts at the first column, after any order of narrower ones.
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

  /// Given entries out of reading order, then the packed order is the order they are seen in: row by row, left to right.
  @Test func thePackedOrderIsTheReadingOrder() {
    let layout = SearchLayout(entries: [
      WidgetEntry(.favorites, .tile), WidgetEntry(.rating, .row), WidgetEntry(.archived, .tile), WidgetEntry(.tags, .strip),
    ])
    #expect(layout.inPackedOrder { _ in true }.widgets.map(\.id) == ["favorites", "archived", "tags", "rating"])
    // Already in reading order, nothing moves.
    let first = SearchLayout.defaults
    #expect(first.inPackedOrder { _ in true } == first)
  }

  /// Given an entry that is not drawn (unknown to this app, or gated here), then it keeps its place after the drawn entry
  /// before it while the drawn ones are re-sorted.
  @Test func undrawnEntriesKeepTheirPlaceAfterTheDrawnOneBeforeThem() throws {
    let text = #"{"v":1,"widgets":[{"id":"favorites","size":"tile"},{"id":"lens","size":"small"},{"id":"rating","size":"row"},{"id":"camera","size":"strip"},{"id":"archived","size":"tile"}],"hidden":[],"quick":[]}"#
    let layout = SearchLayout.read(text, catalogue: [SearchWidgetID.favorites, .rating, .camera, .archived].map(\.descriptor))
    // Camera is gated here: favorites 0,0; rating 1,0; archived 0,1.
    let sorted = layout.inPackedOrder { $0 != .camera }
    #expect(sorted.widgets.map(\.id) == ["favorites", "lens", "archived", "rating", "camera"])
  }

  /// Given accessibility text sizes, then two columns: Tile 1×1, Strip and Row 2×1, Small and Medium 2×2, Large 2×4, and the
  /// saved sizes do not change.
  @Test func largeTextPacksInTwoColumns() {
    #expect(WidgetSize.allCases.map { "\($0.span(columns: 2).columns)×\($0.span(columns: 2).rows)" } == [
      "1×1", "2×1", "2×2", "2×1", "2×2", "2×4",
    ])
    #expect(places(Array(SearchWidget.defaultLayout.prefix(6)), columns: 2) == [
      "people 0,0 2×2", "when 2,0 2×2", "places 4,0 2×2", "favorites 6,0 1×1", "mediaType 7,0 2×1", "archived 6,1 1×1",
    ])
  }

  /// Given the page's width (U12), then a phone has four columns, or two at accessibility text sizes; a wider screen has as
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

  // MARK: Reading `searchLayout`

  /// Given nothing stored, then the first-run layout and the default quick filters.
  @Test func nothingStoredIsTheFirstRun() {
    let layout = SearchLayout.read(nil)
    #expect(layout.isReadable)
    #expect(layout.drawn { _ in true } == SearchWidget.defaultLayout)
    #expect(layout.quickIds == SearchWidget.defaultQuick)
    #expect(layout.hiddenIds { _ in true }.isEmpty)
    // What it writes reads back the same.
    let back = SearchLayout.read(layout.text)
    #expect(back.widgets == layout.widgets && back.hidden == layout.hidden && back.quick == layout.quick && back.isReadable)
  }

  /// Given a stored layout, then its order, sizes, hidden widgets and quick filters are what is drawn.
  @Test func aStoredLayoutIsDrawnAsStored() {
    let text = #"{"v":1,"widgets":[{"id":"tags","size":"medium"},{"id":"people","size":"large"}],"hidden":["when"],"quick":["tags","favorites"]}"#
    let layout = SearchLayout.read(text, catalogue: [SearchWidgetID.people, .when, .tags, .favorites].map(\.descriptor))
    #expect(layout.drawn { _ in true } == [WidgetEntry(.tags, .medium), WidgetEntry(.people, .large), WidgetEntry(.favorites, .tile)])
    #expect(layout.hiddenIds { _ in true } == [.when])
    #expect(layout.quickIds == [.tags, .favorites])
  }

  /// Given ids a newer app wrote, in the widgets, Hidden and the quick list, then they are not drawn, and written back
  /// unchanged where they stood.
  @Test func unknownIdsAreKeptInPlaceAndWrittenBack() throws {
    let text = #"{"v":1,"widgets":[{"id":"people","size":"small"},{"id":"lens","size":"small"},{"id":"when","size":"huge"}],"hidden":["screenshots"],"quick":["lens","people"]}"#
    let layout = SearchLayout.read(text, catalogue: [SearchWidgetID.people, .when].map(\.descriptor))
    #expect(layout.drawn { _ in true } == [WidgetEntry(.people, .small), WidgetEntry(.when, .small)])
    #expect(layout.hiddenIds { _ in true } == [])
    #expect(layout.quickIds == [.people])
    let back = try #require(JSONSerialization.jsonObject(with: Data(layout.text.utf8)) as? [String: Any])
    let widgets = try #require(back["widgets"] as? [[String: String]])
    #expect(widgets == [["id": "people", "size": "small"], ["id": "lens", "size": "small"], ["id": "when", "size": "huge"]])
    #expect(back["hidden"] as? [String] == ["screenshots"])
    #expect(back["quick"] as? [String] == ["lens", "people"])
    #expect(back["v"] as? Int == 1)
  }

  /// Given widgets the stored layout has never seen, then one introduced `.shown` is appended at its default size, one
  /// introduced `.hidden` goes to Hidden marked new, and neither enters the quick bar.
  @Test func newIdsArePlacedByTheirIntroducedRule() {
    let text = #"{"v":1,"widgets":[{"id":"people","size":"tile"}],"hidden":[],"quick":["people"]}"#
    let catalogue = [SearchWidgetID.people.descriptor, SearchWidgetID.tags.descriptor, SearchWidgetID.camera.descriptor.introduced(.hidden)]
    let layout = SearchLayout.read(text, catalogue: catalogue)
    #expect(layout.drawn { _ in true } == [WidgetEntry(.people, .tile), WidgetEntry(.tags, .strip)])
    #expect(layout.hiddenIds { _ in true } == [.camera])
    #expect(layout.isNew == [.camera])
    #expect(layout.quickIds == [.people])
  }

  /// Given a size a widget no longer offers, then it is drawn at the nearest offered size by the resize distance, the default
  /// on a tie, and the stored size stays.
  @Test func aSizeNoLongerOfferedIsDrawnAtTheNearest() throws {
    let text = #"{"v":1,"widgets":[{"id":"tags","size":"large"},{"id":"camera","size":"row"},{"id":"people","size":"strip"},{"id":"places","size":"row"}],"hidden":[],"quick":[]}"#
    let layout = SearchLayout.read(text, catalogue: [SearchWidgetID.tags, .camera, .people, .places].map(\.descriptor))
    // Tags: Medium (4×2) is 2 from Large, Small 2.8. Camera: Strip is 2 from Row, Small 2.2. People: Tile and Small are both
    // 1 from Strip, and Small is its default. Places: Tile 3, Small 2.2, Medium 1: Medium.
    #expect(layout.drawn { _ in true } == [
      WidgetEntry(.tags, .medium), WidgetEntry(.camera, .strip), WidgetEntry(.people, .small), WidgetEntry(.places, .medium),
    ])
    #expect(layout.text.contains(#"{"id":"tags","size":"large"}"#))
  }

  /// Given widgets the server or the page gates off, then they are neither drawn nor listed in Hidden, and keep their place
  /// and their quick slot.
  @Test func gatedEntriesKeepTheirSlots() {
    let layout = SearchLayout.read(nil)
    let here = { (id: SearchWidgetID) in id != .albums && id != .people }
    #expect(!layout.drawn(here).contains { $0.id == .albums || $0.id == .people })
    #expect(layout.hiddenIds(here).isEmpty)
    #expect(layout.quickIds == [.people, .when, .places])
    // A hidden widget gated off here is not listed in Hidden either.
    var hiding = layout
    hiding.hidden = ["albums", "tags"]
    #expect(hiding.hiddenIds(here) == [.tags])
    // People stays first though When now packs where it stood and the tiles fill beside it; Albums stays after Text.
    #expect(layout.inPackedOrder(here).widgets.map(\.id) == [
      "people", "when", "favorites", "archived", "mediaType", "places", "rating", "tags", "camera", "text", "albums", "untagged",
    ])
  }

  /// Given seven quick filters stored, one of which the page gates off, then the bar draws the first five of the others: the
  /// gated one does not count, and the sixth stays stored.
  @Test func theQuickBarDrawsFiveWithoutCountingGatedOnes() {
    let text = #"{"v":1,"widgets":[],"hidden":[],"quick":["albums","favorites","archived","untagged","people","when","tags"]}"#
    let layout = SearchLayout.read(text)
    let bar = SearchQuickBar(
      layout.quickIds, state: SearchState(), scope: .album(SearchStateTests.photo), server: SearchQuickBarTests.server,
      options: SearchQuickBarTests.loaded, wholeScope: SearchListsTests.everything)
    #expect(bar.filters.map(\.id) == [.favorites, .archived, .untagged, .people, .when])
  }

  /// Given a stored text this version cannot read (damaged, or another `v`), then the first-run layout, marked unreadable so
  /// that nothing overwrites the stored text until the user edits.
  @Test func anUnreadableLayoutFallsBackWithoutOverwriting() {
    for text in ["{", #"{"v":2,"widgets":[],"hidden":[],"quick":[]}"#, #"{"widgets":[]}"#, #"{"v":1,"widgets":[{"id":3}],"hidden":[],"quick":[]}"#] {
      let layout = SearchLayout.read(text)
      #expect(!layout.isReadable, "\(text)")
      #expect(layout.drawn { _ in true } == SearchWidget.defaultLayout)
      #expect(layout.quickIds == SearchWidget.defaultQuick)
      #expect(layout.toStore == text, "reading alone keeps the stored text")
      var edited = layout
      edited.isEdited = true
      #expect(edited.toStore == SearchLayout.defaults.text, "an edit writes the layout")
    }
    #expect(SearchLayout.read(nil).toStore == nil)
  }
}
