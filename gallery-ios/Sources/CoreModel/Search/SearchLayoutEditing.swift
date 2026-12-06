import Foundation

// Edit mode's rules (search spec 6.6 "Edit mode"; 6.14): every edit of the layout keeps the list in packed reading order and
// marks it edited, so that it is written (`toStore`); the gap a lifted widget leaves; the size a handle drag chooses; and
// autoscroll. The numbers (16 pt, 100 ms, 0.45 of a cell, 60 pt, 600 pt/s) are `Approved.Search`'s, passed in by the page.

/// A point on the Filters page's grid, in points from its top left.
public struct GridPoint: Hashable, Sendable {
  public var x: Double
  public var y: Double

  public init(x: Double, y: Double) {
    self.x = x
    self.y = y
  }
}

extension SearchLayout {
  /// Where a widget stands among those drawn, from 1: what VoiceOver reads after a move ("People, position 3 of 11").
  public struct Position: Hashable, Sendable {
    public let index: Int
    public let count: Int

    public init(index: Int, count: Int) {
      self.index = index
      self.count = count
    }
  }

  // MARK: Arranging what is drawn

  /// The drawn widgets in `order`, each at the size given there; entries not drawn keep their place after the drawn entry
  /// before them. Then the list is put in packed reading order, and the layout is edited. A drop and every move end here.
  public mutating func arrange(_ order: [WidgetEntry], columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    let shown = Set(drawn(isShown).map(\.id))
    let sizes = Dictionary(order.map { ($0.id, $0.size) }) { a, _ in a }
    var leading: [Entry] = []
    var runs: [SearchWidgetID: [Entry]] = [:]
    var last: SearchWidgetID?
    var seen = Set<SearchWidgetID>()
    for entry in widgets {
      if let id = SearchWidgetID(rawValue: entry.id), shown.contains(id), seen.insert(id).inserted {
        // A widget whose size the drag changed stores it; one it left alone keeps what was stored (a size no longer offered
        // stays until the user resizes, 6.6 "Kept").
        let drawnSize = id.descriptor.drawnSize(entry.size)
        let size = sizes[id].map { $0 == drawnSize ? entry.size : $0.rawValue } ?? entry.size
        runs[id] = [Entry(id: entry.id, size: size)]
        last = id
      } else if let last {
        runs[last, default: []].append(entry)
      } else {
        leading.append(entry)
      }
    }
    // A drawn widget `order` leaves out keeps its entry, at the end.
    let ordered = Set(order.map(\.id))
    widgets = leading + order.flatMap { runs[$0.id] ?? [] } + seen.subtracting(ordered).flatMap { runs[$0] ?? [] }
    self = inPackedOrder(columns: columns, isShown)
    isEdited = true
  }

  /// Moves a drawn widget to `index` among the drawn ones.
  public mutating func move(_ id: SearchWidgetID, to index: Int, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    let shown = drawn(isShown)
    guard let from = shown.firstIndex(where: { $0.id == id }) else { return }
    arrange(Self.inserting(shown, lifted: from, at: index), columns: columns, isShown)
  }

  /// `entries` with the one at `lifted` taken out and put back at `index` among the others: the order a gap at `index` shows.
  public static func inserting(_ entries: [WidgetEntry], lifted: Int, at index: Int) -> [WidgetEntry] {
    var others = entries
    let me = others.remove(at: lifted)
    others.insert(me, at: max(0, min(index, others.count)))
    return others
  }

  public mutating func resize(_ id: SearchWidgetID, to size: WidgetSize, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    let order = drawn(isShown).map { $0.id == id ? WidgetEntry(id, size) : $0 }
    arrange(order, columns: columns, isShown)
  }

  /// A tap on the handle: the next size by area, from the largest back to the smallest.
  public func nextSize(of id: SearchWidgetID, _ isShown: (SearchWidgetID) -> Bool) -> WidgetSize {
    let sizes = id.descriptor.sizes
    guard let now = drawn(isShown).first(where: { $0.id == id })?.size, let at = sizes.firstIndex(of: now) else {
      return id.descriptor.defaultSize
    }
    return sizes[(at + 1) % sizes.count]
  }

  /// Off the page into Hidden. Its quick filter stays (6.6 "Hidden").
  public mutating func hide(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    // Its entry goes; what followed it, undrawn, follows the drawn entry before it.
    widgets.removeAll { $0.id == id.rawValue }
    if !hidden.contains(id.rawValue) { hidden.append(id.rawValue) }
    self = inPackedOrder(columns: columns, isShown)
    isEdited = true
  }

  /// Back from Hidden at its default size, at the end of the layout.
  public mutating func restore(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) {
    hidden.removeAll { $0 == id.rawValue }
    widgets.removeAll { $0.id == id.rawValue }
    widgets.append(Entry(id: id.rawValue, size: id.descriptor.defaultSize.rawValue))
    self = inPackedOrder(columns: columns, isShown)
    isEdited = true
  }

  /// The default widgets, sizes and quick filters. What a newer app stored stays, after them, so that it is still there when
  /// that app reads the layout again.
  public mutating func reset() {
    let unknown = { (id: String) in SearchWidgetID(rawValue: id) == nil }
    let fresh = Self.defaults
    widgets = fresh.widgets + widgets.filter { unknown($0.id) }
    hidden = hidden.filter(unknown)
    quick = fresh.quick + quick.filter(unknown)
    isEdited = true
  }

  // MARK: VoiceOver's moves (6.14)

  public func position(of id: SearchWidgetID, _ isShown: (SearchWidgetID) -> Bool) -> Position? {
    let shown = drawn(isShown)
    return shown.firstIndex { $0.id == id }.map { Position(index: $0 + 1, count: shown.count) }
  }

  /// To the nearest earlier index that changes the packed order, so that a move never does nothing. False: none does.
  @discardableResult public mutating func moveEarlier(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    guard let at = drawn(isShown).firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array((0..<at).reversed()), columns: columns, isShown)
  }

  @discardableResult public mutating func moveLater(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    let shown = drawn(isShown)
    guard let at = shown.firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array((at + 1)..<shown.count), columns: columns, isShown)
  }

  @discardableResult public mutating func moveToStart(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    guard let at = drawn(isShown).firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array(0..<at), columns: columns, isShown)
  }

  @discardableResult public mutating func moveToEnd(_ id: SearchWidgetID, columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> Bool {
    let shown = drawn(isShown)
    guard let at = shown.firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array(((at + 1)..<shown.count).reversed()), columns: columns, isShown)
  }

  private mutating func moveFirstChanging(
    _ id: SearchWidgetID, through indexes: [Int], columns: Int, _ isShown: (SearchWidgetID) -> Bool
  ) -> Bool {
    let now = drawn(isShown).map(\.id)
    for index in indexes {
      var tried = self
      tried.move(id, to: index, columns: columns, isShown)
      if tried.drawn(isShown).map(\.id) != now {
        self = tried
        return true
      }
    }
    return false
  }

  // MARK: Quick filters (6.6 "Quick filters in the search bar")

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

// MARK: The grid's geometry and the gap (6.6 "The gap")

/// The Filters page's grid in points: `columns` sharing `width`, cells `cell` high, `gap` between.
public struct GridGeometry: Hashable, Sendable {
  public let width: Double
  public let columns: Int
  public let cell: Double
  public let gap: Double

  public init(width: Double, columns: Int, cell: Double, gap: Double) {
    self.width = width
    self.columns = columns
    self.cell = cell
    self.gap = gap
  }

  /// From one column, or one row, to the next.
  public var pitchX: Double { (width + gap) / Double(columns) }
  public var pitchY: Double { cell + gap }

  public func origin(_ p: PackedWidget) -> GridPoint { GridPoint(x: Double(p.column) * pitchX, y: Double(p.row) * pitchY) }

  public func size(_ p: PackedWidget) -> GridPoint {
    GridPoint(x: Double(p.columns) * pitchX - gap, y: Double(p.rows) * pitchY - gap)
  }

  public func centre(_ p: PackedWidget) -> GridPoint {
    let o = origin(p), s = size(p)
    return GridPoint(x: o.x + s.x / 2, y: o.y + s.y / 2)
  }

  /// For each index the lifted widget could be put back at among the others, where its centre would land.
  public func landedCentres(_ entries: [WidgetEntry], lifted: Int) -> [GridPoint] {
    (0..<entries.count).map { k in
      centre(SearchLayout.pack(SearchLayout.inserting(entries, lifted: lifted, at: k), columns: columns)[k])
    }
  }
}

/// Where the gap stands while a widget is lifted: at the index whose landed centre is nearest the lifted copy's centre, once
/// that one is `lead` points nearer than the current one and has stayed nearest for `delay` seconds.
public struct GapChooser: Hashable, Sendable {
  public private(set) var index: Int
  private var pending: Int?
  private var since = 0.0
  private let lead: Double
  private let delay: Double

  public init(at index: Int, lead: Double, delay: Double) {
    self.index = index
    self.lead = lead
    self.delay = delay
  }

  /// `distances`: from the copy's centre to the landed centre at each index. True when the gap moved.
  public mutating func update(_ distances: [Double], now: Double) -> Bool {
    guard index < distances.count, let best = distances.indices.min(by: { distances[$0] < distances[$1] }) else { return false }
    guard best != index, distances[best] + lead <= distances[index] else {
      pending = nil
      return false
    }
    if pending != best {
      pending = best
      since = now
      return false
    }
    guard now - since >= delay - 1e-9 else { return false }
    index = best
    pending = nil
    return true
  }
}

// MARK: Resizing (6.6 "Resizing by dragging the handle")

extension SearchWidget {
  /// The size a handle drag asks for. The wanted size is `start` plus the finger's movement in cells, measured from where the
  /// touch began; a finger half a cell right of where it began (or half its `room` to the screen's edge, if less) and at the
  /// grid's right edge counts as every column. The
  /// nearest offered size wins, `current` favoured by `bias` of a cell; on a tie, the one the finger is heading for.
  public func resized(
    from start: WidgetSize, current: WidgetSize, moved: GridPoint, pitch: GridPoint, columns grid: Int, nearRightEdge: Bool,
    bias: Double, room: Double = .infinity
  ) -> WidgetSize {
    let base = start.span(columns: grid)
    var wantedColumns = Double(base.columns) + moved.x / pitch.x
    var wantedRows = Double(base.rows) + moved.y / pitch.y
    // Half a cell, or half the room the finger had to the screen's edge where that is less: a handle near the edge of a
    // phone could never move half a cell further.
    if moved.x >= min(pitch.x, room) / 2 && nearRightEdge { wantedColumns = Double(grid) }
    wantedColumns = min(max(wantedColumns, 1), Double(grid))
    wantedRows = min(max(wantedRows, 1), 4)
    let out = moved.x + moved.y > 0
    func score(_ size: WidgetSize) -> Double {
      let span = size.span(columns: grid)
      let d = ((Double(span.columns) - wantedColumns) * (Double(span.columns) - wantedColumns)
        + (Double(span.rows) - wantedRows) * (Double(span.rows) - wantedRows)).squareRoot()
      return d - (size == current ? bias : 0)
    }
    func area(_ size: WidgetSize) -> Int { size.span(columns: grid).columns * size.span(columns: grid).rows }
    return sizes.min { a, b in
      let sa = score(a), sb = score(b)
      if abs(sa - sb) > 1e-9 { return sa < sb }
      if area(a) != area(b) { return out ? area(a) > area(b) : area(a) < area(b) }
      // Drawn the same on two columns: the smaller.
      return a.area < b.area
    } ?? current
  }
}

extension WidgetSize {
  /// Its name's string key: "Medium" of "Medium · 4×2".
  public var nameKey: String { "search_widget_size_\(rawValue)" }
}

// MARK: Autoscroll

public enum Autoscroll {
  /// Points per second while a finger holds a widget or a handle within `zone` of the scroll area's `top` or `bottom`: up to
  /// `most`, scaled by how deep it is in the zone; negative scrolls up.
  public static func speed(zone: Double, most: Double, finger: Double, top: Double, bottom: Double) -> Double {
    if finger < top + zone { return -most * min(1, (top + zone - finger) / zone) }
    if finger > bottom - zone { return most * min(1, (finger - (bottom - zone)) / zone) }
    return 0
  }
}
