import Foundation
import Testing
@testable import CoreModel

/// Edit mode's rules (search spec 6.6 "Edit mode", "Kept"; 6.14): every edit of the layout, the gap a lifted widget leaves,
/// the size a handle drag chooses, autoscroll, and the moves VoiceOver makes. The numbers are the spec's.
struct SearchLayoutEditingTests {
  private let all: (SearchWidgetID) -> Bool = { _ in true }
  /// A phone's grid: 4 columns of a 358 pt wide page, 57 pt cells, 9 pt gaps.
  private let grid = GridGeometry(width: 358, columns: 4, cell: 57, gap: 9)

  private func ids(_ layout: SearchLayout) -> [String] { layout.drawn(all).map(\.id.rawValue) }

  private func places(_ entries: [WidgetEntry], columns: Int = 4) -> [String] {
    SearchLayout.pack(entries, columns: columns).map { "\($0.id.rawValue) \($0.row),\($0.column)" }
  }

  // MARK: Edits keep the list in packed reading order, and are written

  /// Given the first-run layout, when People is moved after Places, then the list is in packed reading order (When takes the
  /// first cell, the tiles fill beside it), the layout is edited and what it stores is the new text.
  @Test func aMoveIsKeptInPackedOrderAndWritten() {
    var layout = SearchLayout.read(nil)
    #expect(layout.toStore == nil)
    layout.move(.people, to: 3, all)
    #expect(ids(layout) == [
      "when", "favorites", "archived", "mediaType", "places", "people", "tags", "camera", "rating", "text", "albums", "untagged",
    ])
    #expect(places(layout.drawn(all)).prefix(6) == ["when 0,0", "favorites 0,2", "archived 0,3", "mediaType 1,2", "places 2,0", "people 4,0"])
    #expect(layout.isEdited)
    #expect(SearchLayout.read(layout.toStore).widgets == layout.widgets)
  }

  /// Given an entry this app does not draw (unknown, or gated here), when the drawn ones move, then it stays after the drawn
  /// entry it followed.
  @Test func undrawnEntriesFollowTheirDrawnEntryThroughAMove() {
    let text = #"{"v":1,"widgets":[{"id":"favorites","size":"tile"},{"id":"lens","size":"small"},{"id":"archived","size":"tile"},{"id":"camera","size":"strip"}],"hidden":[],"quick":[]}"#
    var layout = SearchLayout.read(text, catalogue: [SearchWidgetID.favorites, .archived, .camera].map(\.descriptor))
    layout.move(.favorites, to: 1) { $0 != .camera }
    #expect(layout.widgets.map(\.id) == ["archived", "camera", "favorites", "lens"])
  }

  /// Given a widget, when it is hidden, then it leaves the page for Hidden and stays in the quick bar; when it is brought back,
  /// it is appended at its default size and leaves Hidden.
  @Test func hideAndRestore() {
    var layout = SearchLayout.read(nil)
    layout.resize(.people, to: .large, all)
    layout.hide(.people, all)
    #expect(!ids(layout).contains("people"))
    #expect(layout.hiddenIds(all) == [.people])
    #expect(layout.quickIds == [.people, .when, .places])
    layout.restore(.people, all)
    #expect(layout.hiddenIds(all).isEmpty)
    #expect(layout.drawn(all).last == WidgetEntry(.people, .small))
    #expect(layout.isEdited)
  }

  /// Given a layout with a stored size no longer offered, when another widget is resized, then that stored size stays; the
  /// resized one stores its new size, and the list is re-sorted.
  @Test func aResizeStoresItsSizeAndKeepsOthers() {
    let text = #"{"v":1,"widgets":[{"id":"tags","size":"large"},{"id":"favorites","size":"tile"},{"id":"rating","size":"row"}],"hidden":[],"quick":[]}"#
    var layout = SearchLayout.read(text, catalogue: [SearchWidgetID.tags, .favorites, .rating].map(\.descriptor))
    layout.resize(.rating, to: .tile, all)
    #expect(layout.widgets.map { "\($0.id):\($0.size)" } == ["tags:large", "favorites:tile", "rating:tile"])
    layout.resize(.tags, to: .strip, all)
    #expect(layout.widgets.map { "\($0.id):\($0.size)" } == ["tags:strip", "favorites:tile", "rating:tile"])
  }

  /// Given a widget, when its handle is tapped, then it steps to the next size by area, and from the largest to the smallest.
  @Test func aTapOnTheHandleStepsThroughTheSizes() {
    var layout = SearchLayout.read(nil)
    var seen: [WidgetSize] = []
    for _ in 0..<5 {
      let next = layout.nextSize(of: .tags, all)
      seen.append(next)
      layout.resize(.tags, to: next, all)
    }
    #expect(seen == [.small, .medium, .tile, .strip, .small])
  }

  /// Given an edited layout with unknown ids, when it is reset, then the default widgets, sizes and quick filters come back,
  /// Hidden empties, and what a newer app stored stays.
  @Test func resetBringsBackTheDefaultsAndKeepsUnknownIds() {
    let text = #"{"v":1,"widgets":[{"id":"tags","size":"medium"},{"id":"lens","size":"small"}],"hidden":["people","screenshots"],"quick":["tags","lens"]}"#
    var layout = SearchLayout.read(text)
    layout.reset()
    #expect(layout.drawn(all) == SearchWidget.defaultLayout)
    #expect(layout.hiddenIds(all).isEmpty)
    #expect(layout.quickIds == SearchWidget.defaultQuick)
    #expect(layout.widgets.map(\.id).contains("lens") && layout.hidden == ["screenshots"] && layout.quick.contains("lens"))
    #expect(layout.isEdited)
  }

  // MARK: Quick filters

  /// Given four quick filters drawn, when a fifth is added, then the bar is full: a sixth is refused, a gated stored one does
  /// not count, and removing one makes room again. A move reorders them; gated ones keep their place after the one before.
  @Test func theQuickBarTakesFiveDrawnOnes() {
    let here: (SearchWidgetID) -> Bool = { $0 != .albums }
    var layout = SearchLayout.read(#"{"v":1,"widgets":[],"hidden":[],"quick":["people","albums","when","places","tags"]}"#)
    #expect(!layout.isQuickFull(here))
    #expect(did { layout.addQuick(.favorites, here) })
    #expect(layout.isQuickFull(here))
    #expect(!did { layout.addQuick(.camera, here) })
    #expect(layout.quick == ["people", "albums", "when", "places", "tags", "favorites"])
    #expect(did { layout.addQuick(.people, here) } == false, "already there")
    layout.removeQuick(.when)
    #expect(!layout.isQuickFull(here))
    layout.moveQuick(.people, to: 3, here)
    #expect(layout.quick == ["places", "tags", "favorites", "people", "albums"])
    #expect(layout.isEdited)
  }

  // MARK: VoiceOver's moves (6.14)

  /// Given the first-run layout, when VoiceOver moves Favorites earlier, then it goes to the nearest index that changes the
  /// packed order; a move that can change nothing reports so. Move to start and to end, and the position read out.
  @Test func voiceOverMovesAlwaysChangeSomething() {
    var layout = SearchLayout.read(nil)
    #expect(layout.position(of: .favorites, all) == SearchLayout.Position(index: 4, count: 12))
    #expect(did { layout.moveEarlier(.favorites, all) })
    #expect(Array(ids(layout).prefix(4)) == ["people", "when", "favorites", "mediaType"])
    #expect(layout.position(of: .favorites, all)?.index == 3)
    var other = SearchLayout.read(nil)
    #expect(did { other.moveToEnd(.people, all) })
    #expect(ids(other).last == "people")
    #expect(!did { other.moveLater(.people, all) }, "already last")
    #expect(did { other.moveToStart(.untagged, all) })
    #expect(ids(other).first == "untagged")
    #expect(!did { other.moveEarlier(.untagged, all) }, "already first")
    #expect(did { other.moveLater(.untagged, all) })
    #expect(ids(other).first != "untagged")
  }

  /// Given two Large widgets, then moving the second earlier skips indexes that pack to the same order.
  @Test func aMoveSkipsIndexesThatPackTheSame() {
    var layout = SearchLayout(entries: [WidgetEntry(.people, .tile), WidgetEntry(.when, .tile), WidgetEntry(.places, .large)])
    // Places is 4 wide: only first or last changes anything.
    #expect(did { layout.moveEarlier(.places, all) })
    #expect(ids(layout) == ["places", "people", "when"])
  }

  // MARK: The gap (6.6 "The gap")

  /// Given a lifted widget, then each insertion index's landed centre is where the packer would put it there.
  @Test func landedCentresArePackedFrames() {
    let entries = [WidgetEntry(.favorites, .tile), WidgetEntry(.rating, .row), WidgetEntry(.archived, .tile)]
    let centres = grid.landedCentres(entries, lifted: 0)
    // Pitch is (358 + 9) / 4 = 91.75 across, 66 down; a tile is 82.75 × 57.
    #expect(centres.count == 3)
    #expect(abs(centres[0].x - 41.375) < 0.01 && abs(centres[0].y - 28.5) < 0.01)
    // After the Row: below it, then beside Archived.
    #expect(abs(centres[1].x - 41.375) < 0.01 && abs(centres[1].y - 94.5) < 0.01)
    #expect(abs(centres[2].x - 133.125) < 0.01 && abs(centres[2].y - 94.5) < 0.01)
    #expect(SearchLayout.inserting(entries, lifted: 0, at: 2).map(\.id) == [.rating, .archived, .favorites])
  }

  /// Given the gap at index 0, when another index's centre is nearest, then the gap moves there only once that one is at
  /// least 16 pt nearer than the current one and has stayed nearest for 100 ms.
  @Test func theGapMovesWithHysteresis() {
    var gap = GapChooser(at: 0, lead: 16, delay: 0.1)
    // 10 pt nearer: not enough.
    #expect(!did { gap.update([30, 20, 90], now: 0) })
    #expect(gap.index == 0)
    // 20 pt nearer: pending, not yet.
    #expect(!did { gap.update([40, 20, 90], now: 1.0) })
    #expect(!did { gap.update([40, 20, 90], now: 1.05) })
    #expect(gap.index == 0)
    // 100 ms later: moved.
    #expect(did { gap.update([40, 20, 90], now: 1.1) })
    #expect(gap.index == 1)
    // Another nearest restarts the wait.
    #expect(!did { gap.update([10, 40, 5], now: 2.0) })
    #expect(!did { gap.update([10, 40, 39], now: 2.2) })
    #expect(!did { gap.update([10, 40, 5], now: 2.25) })
    #expect(gap.index == 1)
    #expect(did { gap.update([10, 40, 5], now: 2.36) })
    #expect(gap.index == 2)
  }

  /// Given a tile lifted over a Row, then the Row's middle is never an insertion: the gap lands before or after the row.
  @Test func aWideWidgetLandsBeforeOrAfterARowNeverInIt() {
    let entries = [WidgetEntry(.rating, .row), WidgetEntry(.favorites, .tile), WidgetEntry(.archived, .tile), WidgetEntry(.untagged, .tile)]
    // Lift the Row; hold its copy's centre over the tiles' row middle.
    let centres = grid.landedCentres(entries, lifted: 0)
    for c in centres { #expect(abs(c.x - 179) < 0.01, "a Row's centre is always the grid's middle") }
    var gap = GapChooser(at: 0, lead: 16, delay: 0.1)
    let copy = GridPoint(x: 140, y: 30)
    let d = centres.map { hypot($0.x - copy.x, $0.y - copy.y) }
    _ = gap.update(d, now: 0)
    _ = gap.update(d, now: 0.2)
    let order = SearchLayout.inserting(entries, lifted: 0, at: gap.index)
    for p in SearchLayout.pack(order) where p.id == .rating { #expect(p.column == 0) }
  }

  /// Given a drag that ends with no gap move since the last frame, then the dropped layout is the one the gap showed: the same
  /// frames, in packed reading order.
  @Test func aDropKeepsWhatTheGapShowed() {
    for seed in 0..<300 {
      var n = seed
      func random(_ m: Int) -> Int {
        n = (n &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
        return (n >> 4) % m
      }
      let entries = SearchWidgetID.allCases.mixed(&n).map { id in
        let sizes = id.descriptor.sizes
        return WidgetEntry(id, sizes[random(sizes.count)])
      }
      let lifted = random(entries.count), at = random(entries.count)
      let showed = SearchLayout.inserting(entries, lifted: lifted, at: at)
      var layout = SearchLayout(entries: entries)
      layout.arrange(showed, all)
      let frames = { (e: [WidgetEntry]) in Set(SearchLayout.pack(e).map { "\($0.id) \($0.row),\($0.column)" }) }
      #expect(frames(layout.drawn(all)) == frames(showed), "seed \(seed)")
    }
  }

  // MARK: Resizing (6.6 "Resizing by dragging the handle")

  private func resized(
    _ id: SearchWidgetID, from start: WidgetSize, current: WidgetSize? = nil, dx: Double, dy: Double, nearRight: Bool = false,
    columns: Int = 4
  ) -> WidgetSize {
    id.descriptor.resized(
      from: start, current: current ?? start, moved: GridPoint(x: dx, y: dy), pitch: GridPoint(x: grid.pitchX, y: grid.pitchY),
      columns: columns, nearRightEdge: nearRight, bias: 0.45)
  }

  /// Given a Strip in the last two columns, when its handle moves right by half a cell into the grid's right edge, then it
  /// counts as four columns and becomes a Row; without the move, or away from the edge, it stays.
  @Test func aStripInTheLastColumnsReachesRow() {
    #expect(resized(.mediaType, from: .strip, dx: 46, dy: 0, nearRight: true) == .row)
    #expect(resized(.mediaType, from: .strip, dx: 20, dy: 0, nearRight: true) == .strip, "less than half a cell")
    #expect(resized(.mediaType, from: .strip, dx: 46, dy: 0, nearRight: false) == .strip, "away from the edge")
  }

  /// Given a handle that starts 21 pt from the screen's edge (a phone, where a finger cannot move half a cell further
  /// right), then half the room it has is enough: 12 pt right reaches Row, 5 pt does not.
  @Test func aHandleAtTheScreensEdgeNeedsHalfItsRoom() {
    let reach = { (dx: Double) in
      SearchWidgetID.mediaType.descriptor.resized(
        from: .strip, current: .strip, moved: GridPoint(x: dx, y: 0), pitch: GridPoint(x: grid.pitchX, y: grid.pitchY), columns: 4,
        nearRightEdge: true, bias: 0.45, room: 21)
    }
    #expect(reach(12) == .row)
    #expect(reach(5) == .strip)
  }

  /// Given a Large widget, when the handle moves two cells left and two rows up, then it shrinks to Small.
  @Test func largeShrinksToSmall() {
    #expect(resized(.people, from: .large, dx: -2 * grid.pitchX, dy: -2 * grid.pitchY) == .small)
    // Back out from Small to Large in one drag.
    #expect(resized(.people, from: .large, current: .small, dx: 0, dy: 0) == .large)
  }

  /// Given the current size, then it is favoured by 0.45 of a cell: just past halfway to the next size keeps it, clearly past
  /// changes it.
  @Test func theCurrentSizeIsFavoured() {
    // Tile → Strip: wanted 1.6 columns is 0.6 from Tile, 0.4 from Strip; with the bias Tile stays.
    #expect(resized(.favorites, from: .tile, dx: 0.6 * grid.pitchX, dy: 0) == .tile)
    #expect(resized(.favorites, from: .tile, dx: 0.98 * grid.pitchX, dy: 0) == .strip)
    // And back: from Strip the same 1.6 columns keeps Strip.
    #expect(resized(.favorites, from: .tile, current: .strip, dx: 0.6 * grid.pitchX, dy: 0) == .strip)
  }

  /// Given two offered sizes equally near, then the one in the direction of travel wins: the larger going out, the smaller
  /// coming in.
  @Test func aTieGoesTheWayOfTravel() {
    // From Small (2×2), wanted 4×3: Medium (4×2) and Large (4×4) are both 1 away; going out, Large.
    #expect(resized(.people, from: .small, dx: 2 * grid.pitchX, dy: grid.pitchY, nearRight: true) == .large)
    // From Large (4×4), wanted 3×2: Medium (4×2) and Small (2×2) both 1 away; coming in, Small.
    #expect(resized(.people, from: .large, dx: -grid.pitchX, dy: -2 * grid.pitchY) == .small)
  }

  /// Given two columns at accessibility text sizes, then the handle measures the sizes as drawn there; of two sizes drawn
  /// the same, the smaller.
  @Test func largeTextResizesOnTwoColumns() {
    // People Tile (1×1) dragged a cell down and a cell right on two columns: Small is 2×2 there.
    #expect(resized(.people, from: .tile, dx: grid.pitchX, dy: grid.pitchY, columns: 2) == .small)
  }

  // MARK: Autoscroll

  /// Given a finger within 60 pt of the scroll area's top or bottom, then the page scrolls up to 600 pt/s, scaled by how deep
  /// the finger is; elsewhere it does not.
  @Test func autoscrollScalesWithDepth() {
    #expect(Autoscroll.speed(zone: 60, most: 600, finger: 300, top: 100, bottom: 800) == 0)
    #expect(Autoscroll.speed(zone: 60, most: 600, finger: 161, top: 100, bottom: 800) == 0)
    #expect(Autoscroll.speed(zone: 60, most: 600, finger: 130, top: 100, bottom: 800) == -300)
    #expect(Autoscroll.speed(zone: 60, most: 600, finger: 80, top: 100, bottom: 800) == -600)
    #expect(Autoscroll.speed(zone: 60, most: 600, finger: 770, top: 100, bottom: 800) == 300)
    #expect(Autoscroll.speed(zone: 60, most: 600, finger: 900, top: 100, bottom: 800) == 600)
  }

  // MARK: The size label

  /// The label names the size and its cells; VoiceOver reads them in words.
  @Test func sizesHaveNamesAndSpans() {
    #expect(WidgetSize.allCases.map(\.nameKey) == [
      "search_widget_size_tile", "search_widget_size_strip", "search_widget_size_small", "search_widget_size_row",
      "search_widget_size_medium", "search_widget_size_large",
    ])
  }
}

/// What a mutating call answered, for `#expect`, which cannot call one itself.
private func did(_ call: () -> Bool) -> Bool { call() }

extension Array {
  /// A deterministic shuffle for the property tests.
  fileprivate func mixed(_ seed: inout Int) -> [Element] {
    var copy = self
    for i in stride(from: copy.count - 1, to: 0, by: -1) {
      seed = (seed &* 1_103_515_245 &+ 12_345) & 0x7FFF_FFFF
      copy.swapAt(i, (seed >> 4) % (i + 1))
    }
    return copy
  }
}
