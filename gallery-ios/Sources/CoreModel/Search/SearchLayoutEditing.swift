import Foundation

// Edit mode's rules for the Filters page: the grid's (`WidgetGridLayoutEditing`, moved there for #1425), forwarded so that the
// page and its tests call them on `SearchLayout` as before, and the quick bar's, which are the page's own.
//
// An edit here marks the layout edited even when it changes nothing, as the Filters page's layout did before the grid was
// shared (`fixtures/search_layout_golden/`); the grid's own edits leave such a layout unmarked. The page sees no difference:
// `GridEditor` saves only an edit after which `isSameArrangement` is false.

extension SearchLayout {
  /// Where a widget stands among those drawn, from 1: what VoiceOver reads after a move ("People, position 3 of 11").
  public typealias Position = GridPosition

  // MARK: Arranging what is drawn

  /// The drawn widgets in `order`, each at the size given there; entries not drawn keep their place after the drawn entry
  /// before them. Then the list is put in packed reading order, and the layout is edited. A drop and every move end here.
  public mutating func arrange(_ order: [WidgetEntry], columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    grid.arrange(order, columns: columns, isShown)
    isEdited = true
  }

  /// Moves a drawn widget to `index` among the drawn ones.
  public mutating func move(_ id: SearchWidgetID, to index: Int, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    // One not drawn is left alone, unmarked, as before.
    guard grid.drawn(isShown).contains(where: { $0.id == id }) else { return }
    grid.move(id, to: index, columns: columns, isShown)
    isEdited = true
  }

  /// `entries` with the one at `lifted` taken out and put back at `index` among the others: the order a gap at `index` shows.
  public static func inserting(_ entries: [WidgetEntry], lifted: Int, at index: Int) -> [WidgetEntry] {
    WidgetGridLayout<SearchWidgetID>.inserting(entries, lifted: lifted, at: index)
  }

  public mutating func resize(_ id: SearchWidgetID, to size: WidgetSize, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    grid.resize(id, to: size, columns: columns, isShown)
    isEdited = true
  }

  /// A tap on the handle: the next size by area, from the largest back to the smallest.
  public func nextSize(of id: SearchWidgetID, _ isShown: (SearchWidgetID) -> Bool) -> WidgetSize { grid.nextSize(of: id, isShown) }

  /// Off the page into Hidden. Its quick filter stays.
  public mutating func hide(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    grid.hide(id, columns: columns, isShown)
    isEdited = true
  }

  /// Back from Hidden at its default size, at the end of the layout.
  public mutating func restore(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    grid.restore(id, columns: columns, isShown)
    isEdited = true
  }

  /// The default widgets, sizes and quick filters. What a newer app stored stays, after them, so that it is still there when
  /// that app reads the layout again.
  public mutating func reset() {
    let unknown = { (id: String) in SearchWidgetID(rawValue: id) == nil }
    let fresh = Self.defaults
    grid.reset(fresh.grid)
    isEdited = true
    quick = fresh.quick + quick.filter(unknown)
  }

  // MARK: VoiceOver's moves

  public func position(of id: SearchWidgetID, _ isShown: (SearchWidgetID) -> Bool) -> Position? { grid.position(of: id, isShown) }

  /// To the nearest earlier index that changes the packed order, so that a move never does nothing. False: none does.
  @discardableResult public mutating func moveEarlier(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    grid.moveEarlier(id, columns: columns, isShown)
  }

  @discardableResult public mutating func moveLater(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    grid.moveLater(id, columns: columns, isShown)
  }

  @discardableResult public mutating func moveToStart(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    grid.moveToStart(id, columns: columns, isShown)
  }

  @discardableResult public mutating func moveToEnd(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    grid.moveToEnd(id, columns: columns, isShown)
  }

  // MARK: Quick filters

  /// The quick filters the bar draws here, in order: at most five, stored ones the page hides left out.
  public func quickDrawn(_ isShown: (SearchWidgetID) -> Bool) -> [SearchWidgetID] {
    var seen = Set<SearchWidgetID>()
    return Array(quickIds.filter { isShown($0) && seen.insert($0).inserted }.prefix(SearchQuickBar.most))
  }

  public func isQuickFull(_ isShown: (SearchWidgetID) -> Bool) -> Bool { quickDrawn(isShown).count >= SearchQuickBar.most }

  /// At the end of the bar. False when the bar is full or it is there already: the page then says why (`.reject`).
  @discardableResult public mutating func addQuick(_ id: SearchWidgetID, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    guard !quickIds.contains(id), !isQuickFull(isShown) else { return false }
    quick.append(id.rawValue)
    isEdited = true
    return true
  }

  public mutating func removeQuick(_ id: SearchWidgetID) {
    quick.removeAll { $0 == id.rawValue }
    isEdited = true
  }

  /// To `index` among those drawn; stored ones the page hides keep their place after the drawn one before them.
  public mutating func moveQuick(_ id: SearchWidgetID, to index: Int, _ isShown: (SearchWidgetID) -> Bool) {
    let shown = quickDrawn(isShown)
    guard let from = shown.firstIndex(of: id) else { return }
    var order = shown
    order.remove(at: from)
    order.insert(id, at: max(0, min(index, order.count)))
    let drawnIds = Set(shown.map(\.rawValue))
    var leading: [String] = []
    var runs: [String: [String]] = [:]
    var last: String?
    for stored in quick {
      if drawnIds.contains(stored), runs[stored] == nil {
        runs[stored] = [stored]
        last = stored
      } else if let last {
        runs[last, default: []].append(stored)
      } else {
        leading.append(stored)
      }
    }
    quick = leading + order.flatMap { runs[$0.rawValue] ?? [] }
    isEdited = true
  }
}

// MARK: Resizing

extension SearchWidget {
  /// The size a handle drag asks for (`GridWidget.resized`).
  public func resized(
    from start: WidgetSize, current: WidgetSize, moved: GridPoint, pitch: GridPoint, columns grid: Int, nearRightEdge: Bool,
    bias: Double, room: Double = .infinity
  ) -> WidgetSize {
    self.grid.resized(
      from: start, current: current, moved: moved, pitch: pitch, columns: grid, nearRightEdge: nearRightEdge, bias: bias, room: room)
  }
}

extension WidgetSize {
  /// Its name's string key: "Medium" of "Medium · 4×2".
  public var nameKey: String { "search_widget_size_\(rawValue)" }
}
