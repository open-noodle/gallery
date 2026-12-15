import Foundation

// Edit mode's rules, moved from the Filters page's `SearchLayoutEditing` (#1425): every edit of the layout keeps the list
// in packed reading order and marks it edited, so that it is written (`toStore`), unless it changes nothing stored; the gap a lifted widget leaves; the size a
// handle drag chooses; and autoscroll. The numbers (16 pt, 100 ms, 0.45 of a cell, 60 pt, 600 pt/s) are
// `Approved.Search`'s, passed in by the page.

/// A point on a page's grid, in points from its top left.
public struct GridPoint: Hashable, Sendable {
  public var x: Double
  public var y: Double

  public init(x: Double, y: Double) {
    self.x = x
    self.y = y
  }
}

extension WidgetGridLayout {
  // MARK: Arranging what is drawn

  /// The drawn widgets in `order`, each at the size given there; entries not drawn keep their place after the drawn entry
  /// before them. Then the list is put in packed reading order, and the layout is edited if that changed it. A drop and every
  /// move end here.
  public mutating func arrange(_ order: [GridEntry<ID>], columns: Int = 4, _ isShown: (ID) -> Bool) {
    let before = self
    let shown = Set(drawn(isShown).map(\.id))
    let sizes = Dictionary(order.map { ($0.id, $0.size) }) { a, _ in a }
    var leading: [Entry] = []
    var runs: [ID: [Entry]] = [:]
    var last: ID?
    var seen = Set<ID>()
    for entry in widgets {
      if let id = ID(rawValue: entry.id), shown.contains(id), seen.insert(id).inserted {
        // A widget whose size the drag changed stores it; one it left alone keeps what was stored (a size no longer offered
        // stays until the user resizes, 6.6 "Kept").
        let drawnSize = id.grid.drawnSize(entry.size)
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
    edited(since: before)
  }

  /// An edit's end: the layout is marked edited, unless the edit changed nothing that is stored, and then it is the layout it
  /// was, as Android's `edited` answers. A layout read from text it could not read is always marked, so that an edit writes
  /// over that text.
  private mutating func edited(since before: Self) {
    if isReadable, widgets == before.widgets, hidden == before.hidden {
      self = before
    } else {
      isEdited = true
    }
  }

  /// Moves a drawn widget to `index` among the drawn ones.
  public mutating func move(_ id: ID, to index: Int, columns: Int = 4, _ isShown: (ID) -> Bool) {
    let shown = drawn(isShown)
    guard let from = shown.firstIndex(where: { $0.id == id }) else { return }
    arrange(Self.inserting(shown, lifted: from, at: index), columns: columns, isShown)
  }

  /// `entries` with the one at `lifted` taken out and put back at `index` among the others: the order a gap at `index` shows.
  public static func inserting(_ entries: [GridEntry<ID>], lifted: Int, at index: Int) -> [GridEntry<ID>] {
    var others = entries
    let me = others.remove(at: lifted)
    others.insert(me, at: max(0, min(index, others.count)))
    return others
  }

  public mutating func resize(_ id: ID, to size: WidgetSize, columns: Int = 4, _ isShown: (ID) -> Bool) {
    let order = drawn(isShown).map { $0.id == id ? GridEntry(id, size) : $0 }
    arrange(order, columns: columns, isShown)
  }

  /// A tap on the handle: the next size by area, from the largest back to the smallest.
  public func nextSize(of id: ID, _ isShown: (ID) -> Bool) -> WidgetSize {
    let sizes = id.grid.sizes
    guard let now = drawn(isShown).first(where: { $0.id == id })?.size, let at = sizes.firstIndex(of: now) else {
      return id.grid.defaultSize
    }
    return sizes[(at + 1) % sizes.count]
  }

  /// Off the page into Hidden.
  public mutating func hide(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) {
    let before = self
    // Its entry goes; what followed it, undrawn, follows the drawn entry before it.
    widgets.removeAll { $0.id == id.rawValue }
    if !hidden.contains(id.rawValue) { hidden.append(id.rawValue) }
    self = inPackedOrder(columns: columns, isShown)
    edited(since: before)
  }

  /// Back from Hidden at its default size, at the end of the layout.
  public mutating func restore(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) {
    let before = self
    hidden.removeAll { $0 == id.rawValue }
    widgets.removeAll { $0.id == id.rawValue }
    widgets.append(Entry(id: id.rawValue, size: id.grid.defaultSize.rawValue))
    self = inPackedOrder(columns: columns, isShown)
    edited(since: before)
  }

  /// Onto the page at `index` among the drawn ones, at `size`: out of Hidden, or from where it was drawn. Past the last, at the
  /// end. What followed the drawn entry before `index`, undrawn, stays with it.
  public mutating func insert(_ id: ID, size: WidgetSize, at index: Int, columns: Int = 4, _ isShown: (ID) -> Bool) {
    let before = self
    hidden.removeAll { $0 == id.rawValue }
    widgets.removeAll { $0.id == id.rawValue }
    let shown = drawn(isShown)
    let entry = Entry(id: id.rawValue, size: size.rawValue)
    if index < shown.count, let at = widgets.firstIndex(where: { $0.id == shown[max(0, index)].id.rawValue }) {
      widgets.insert(entry, at: at)
    } else {
      widgets.append(entry)
    }
    self = inPackedOrder(columns: columns, isShown)
    edited(since: before)
  }

  /// Off the page for good: its entry is deleted, and it is not put in Hidden (`GridWidget.Removal.remove`).
  public mutating func remove(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) {
    let before = self
    widgets.removeAll { $0.id == id.rawValue }
    hidden.removeAll { $0 == id.rawValue }
    self = inPackedOrder(columns: columns, isShown)
    edited(since: before)
  }

  /// The `defaults`' widgets and Hidden. What a newer app stored stays, after them, so that it is still there when that app
  /// reads the layout again.
  public mutating func reset(_ defaults: WidgetGridLayout) {
    let before = self
    let unknown = { (id: String) in ID(rawValue: id) == nil }
    widgets = defaults.widgets + widgets.filter { unknown($0.id) }
    hidden = defaults.hidden + hidden.filter(unknown)
    edited(since: before)
  }

  // MARK: VoiceOver's moves

  public func position(of id: ID, _ isShown: (ID) -> Bool) -> Position? {
    let shown = drawn(isShown)
    return shown.firstIndex { $0.id == id }.map { Position(index: $0 + 1, count: shown.count) }
  }

  /// To the nearest earlier index that changes the packed order, so that a move never does nothing. False: none does.
  @discardableResult public mutating func moveEarlier(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) -> Bool {
    guard let at = drawn(isShown).firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array((0..<at).reversed()), columns: columns, isShown)
  }

  @discardableResult public mutating func moveLater(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) -> Bool {
    let shown = drawn(isShown)
    guard let at = shown.firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array((at + 1)..<shown.count), columns: columns, isShown)
  }

  @discardableResult public mutating func moveToStart(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) -> Bool {
    guard let at = drawn(isShown).firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array(0..<at), columns: columns, isShown)
  }

  @discardableResult public mutating func moveToEnd(_ id: ID, columns: Int = 4, _ isShown: (ID) -> Bool) -> Bool {
    let shown = drawn(isShown)
    guard let at = shown.firstIndex(where: { $0.id == id }) else { return false }
    return moveFirstChanging(id, through: Array(((at + 1)..<shown.count).reversed()), columns: columns, isShown)
  }

  private mutating func moveFirstChanging(_ id: ID, through indexes: [Int], columns: Int, _ isShown: (ID) -> Bool) -> Bool {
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
}

// MARK: The grid's geometry and the gap

/// A page's grid in points: `columns` sharing `width`, rows `cell` high with `gap` between, but for the rows whose height
/// `rowHeights` gives (a band's, as it measured itself).
public struct GridGeometry: Hashable, Sendable {
  public let width: Double
  public let columns: Int
  public let cell: Double
  public let gap: Double
  /// Each row's height from the first; rows past the list are `cell` high.
  public let rowHeights: [Double]
  /// A page that spaces its bands itself (`GridSpacing`): its rows and columns go where that page draws them. Nil: the Filters
  /// page's grid, uniform rows with cells from the edge.
  public let spacing: GridSpacing?
  /// With `spacing`: which of `rowHeights` are a band's.
  public let rowIsBand: [Bool]

  public init(
    width: Double, columns: Int, cell: Double, gap: Double, rowHeights: [Double] = [], spacing: GridSpacing? = nil,
    rowIsBand: [Bool] = []
  ) {
    self.width = width
    self.columns = columns
    self.cell = cell
    self.gap = gap
    self.rowHeights = rowHeights
    self.spacing = spacing
    self.rowIsBand = rowIsBand
  }

  /// The same grid with the row heights `packed` makes: a band's row is `bandHeights`' height for it, every other row `cell`.
  public func rows<ID: GridID>(_ packed: [PackedGridItem<ID>], bandHeights: [ID: Double]) -> GridGeometry {
    guard spacing != nil || !bandHeights.isEmpty else { return self }
    let count = packed.map { $0.row + $0.rows }.max() ?? 0
    var heights = Array(repeating: cell, count: count)
    var isBand = Array(repeating: false, count: count)
    for p in packed where p.isBand {
      heights[p.row] = bandHeights[p.id] ?? cell
      isBand[p.row] = true
    }
    return GridGeometry(
      width: width, columns: columns, cell: cell, gap: gap, rowHeights: heights, spacing: spacing,
      rowIsBand: spacing == nil ? [] : isBand)
  }

  /// From one column, or one `cell`-high row, to the next. With `spacing`, the columns share the width inside its inset.
  public var pitchX: Double {
    guard let spacing else { return (width + gap) / Double(columns) }
    return (width - 2 * spacing.inset + gap) / Double(columns)
  }
  public var pitchY: Double { cell + gap }

  /// Where each row of `rowHeights` starts. Without other heights than `cell`, exactly row × (cell + gap).
  public var rowTops: [Double] { rowHeights.indices.map(top) }

  /// Where `row` starts: row × (cell + gap), lower by what each taller row above it adds. With `spacing`, where that page
  /// draws it (`GridSpacing.tops`); a row past those measured is a row of cells.
  public func top(_ row: Int) -> Double {
    guard let spacing else { return Double(row) * pitchY + taller(above: row) }
    return spacedTops(through: row)[row]
  }

  /// `GridSpacing`'s tops of the rows up to `row`, those past the measured ones `cell` high and not bands.
  private func spacedTops(through row: Int) -> [Double] {
    let count = max(row + 1, rowHeights.count)
    let heights = (0..<count).map { $0 < rowHeights.count ? rowHeights[$0] : cell }
    let isBand = (0..<count).map { $0 < rowIsBand.count && rowIsBand[$0] }
    return (spacing ?? GridSpacing(cell: cell, gap: gap, bandGap: gap)).tops(heights: heights, isBand: isBand)
  }

  /// How tall `row` is: its measured height, else a cell's.
  private func height(_ row: Int) -> Double { row < rowHeights.count ? rowHeights[row] : cell }

  /// What the rows above `row` add to `cell` each.
  private func taller(above row: Int) -> Double {
    var extra = 0.0
    for r in 0..<min(row, rowHeights.count) { extra += rowHeights[r] - cell }
    return extra
  }

  public func origin<ID>(_ p: PackedGridItem<ID>) -> GridPoint {
    guard let spacing else { return GridPoint(x: Double(p.column) * pitchX, y: top(p.row)) }
    return GridPoint(x: p.isBand ? spacing.bandX : spacing.x(column: p.column, of: columns, width: width), y: top(p.row))
  }

  public func size<ID>(_ p: PackedGridItem<ID>) -> GridPoint {
    guard let spacing else {
      return GridPoint(x: Double(p.columns) * pitchX - gap, y: Double(p.rows) * pitchY - gap + (taller(above: p.row + p.rows) - taller(above: p.row)))
    }
    // As `WidgetGrid` places it: from its first row's top to its last row's bottom.
    let last = p.row + p.rows - 1
    let x = p.isBand ? spacing.bandWidth(width) : spacing.width(columns: p.columns, of: columns, width: width)
    return GridPoint(x: x, y: top(last) + height(last) - top(p.row))
  }

  public func centre<ID>(_ p: PackedGridItem<ID>) -> GridPoint {
    let o = origin(p), s = size(p)
    return GridPoint(x: o.x + s.x / 2, y: o.y + s.y / 2)
  }

  /// For each index the lifted widget could be put back at among the others, where its centre would land. A band's row is as
  /// tall as `bandHeights` says, wherever the order puts it.
  public func landedCentres<ID: GridID>(_ entries: [GridEntry<ID>], lifted: Int, bandHeights: [ID: Double] = [:]) -> [GridPoint] {
    (0..<entries.count).map { k in
      let packed = WidgetGridLayout<ID>.pack(WidgetGridLayout<ID>.inserting(entries, lifted: lifted, at: k), columns: columns)
      return rows(packed, bandHeights: bandHeights).centre(packed[k])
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

// MARK: A page that spaces its bands itself

/// Where the rows and columns go on a page whose bands carry their own space (the Collections page, #1425: its bands are
/// today's shelves, with the space above their titles). Rows are summed one by one, as a stack places its children: `bandGap`
/// above a band, `lead` above a row of cells that starts the grid or follows a band (a card brings no space of its own), and
/// `gap` between rows of cells. Cells stand `inset` in from each side; a band spans the whole width.
public struct GridSpacing: Hashable, Sendable {
  public let cell: Double
  public let gap: Double
  public let bandGap: Double
  public let lead: Double
  public let inset: Double

  public init(cell: Double, gap: Double, bandGap: Double, lead: Double = 0, inset: Double = 0) {
    self.cell = cell
    self.gap = gap
    self.bandGap = bandGap
    self.lead = lead
    self.inset = inset
  }

  /// Each row's top, from each row's height and whether it is a band's.
  public func tops(heights: [Double], isBand: [Bool]) -> [Double] {
    var tops: [Double] = [], y = 0.0
    for (r, height) in heights.enumerated() {
      let band = isBand.indices.contains(r) && isBand[r]
      if band {
        y += r == 0 ? 0 : bandGap
      } else {
        let afterBand = r > 0 && isBand.indices.contains(r - 1) && isBand[r - 1]
        y += r == 0 || afterBand ? lead : gap
      }
      tops.append(y)
      y += height
    }
    return tops
  }

  /// One column's width, of `count` across `width` less the inset on each side.
  private func pitch(_ count: Int, _ width: Double) -> Double {
    (width - 2 * inset - Double(count - 1) * gap) / Double(count)
  }

  /// Where a cell at `column` starts, of `count` columns across `width`.
  public func x(column: Int, of count: Int, width: Double) -> Double {
    inset + Double(column) * (pitch(count, width) + gap)
  }

  /// How wide a cell `columns` wide is, of `count` columns across `width`.
  public func width(columns: Int, of count: Int, width: Double) -> Double {
    Double(columns) * pitch(count, width) + Double(columns - 1) * gap
  }

  /// A band: the whole width, from its edge.
  public func bandWidth(_ width: Double) -> Double { width }
  public var bandX: Double { 0 }
}

// MARK: Few items in a widget

/// How a widget's items fill its card when there are fewer than its grid holds (#1425): fewer, larger places rather than a
/// row of small ones over empty space.
public enum TileFit {
  /// How many items each row holds, for `count` items in at most `maxColumns` × `maxRows` places across `width` × `height`
  /// with `gap` between. `aspect` is the width over height the items look best at. Kept (`stretch` false), as faces are: the
  /// arrangement whose places hold the largest item of that shape. Stretched, as covers are: a short last row's items share
  /// its whole width, and the arrangement whose places are closest to that shape. A tie goes to fewer empty places, then to
  /// fewer columns.
  public static func rows(
    count: Int, maxColumns: Int, maxRows: Int, width: Double, height: Double, gap: Double, aspect: Double, stretch: Bool
  ) -> [Int] {
    let n = min(count, maxColumns * maxRows)
    guard n > 0, maxColumns > 0, maxRows > 0 else { return [] }
    var best: (rows: [Int], score: Double, empty: Int)?
    for columns in 1...maxColumns {
      let lines = (n + columns - 1) / columns
      guard lines <= maxRows else { continue }
      let rows = (0..<lines).map { min(columns, n - $0 * columns) }
      // As many columns as the widest row: a single row of two is two columns, whatever `columns` allowed.
      let across = rows.max() ?? 1
      let h = (height - Double(lines - 1) * gap) / Double(lines)
      func w(_ k: Int) -> Double { (width - Double(k - 1) * gap) / Double(k) }
      let score: Double
      if stretch {
        // How far each item's place is from the shape it looks best at, on average; lower is better.
        let off = rows.flatMap { k in Array(repeating: abs(log(w(k) / h / aspect)), count: k) }
        score = -off.reduce(0, +) / Double(n)
      } else {
        // The largest item of its shape a place holds.
        score = min(w(across), h * aspect)
      }
      let empty = stretch ? 0 : across * lines - n
      if let b = best, !(score > b.score + 1e-9 || (abs(score - b.score) <= 1e-9 && empty < b.empty)) { continue }
      best = (rows, score, empty)
    }
    return best?.rows ?? []
  }
}

// MARK: A handle's reach

/// How far a resize handle takes touches beyond its square (#1425): up to `reach` points more towards the middle of the
/// widget it sizes, only where no − can be. A neighbour's − reaches into the widget past its right or bottom edge (its centre
/// stands `inside` past the gap, and its square is `badge` wide); the widget's own − covers its top-left corner. Never
/// further out than the square.
public enum HandleReach {
  /// A rectangle by its edges, in the handle's coordinates.
  public struct Box: Hashable, Sendable {
    public var minX, minY, maxX, maxY: Double

    public init(minX: Double, minY: Double, maxX: Double, maxY: Double) {
      self.minX = minX
      self.minY = minY
      self.maxX = maxX
      self.maxY = maxY
    }

    public var isEmpty: Bool { maxX <= minX || maxY <= minY }

    public func meets(_ other: Box) -> Bool {
      minX < other.maxX && other.minX < maxX && minY < other.maxY && other.minY < maxY
    }
  }

  /// The area beyond `square` that takes the handle's touches too, nil where there is none. `widget`: the widget's frame.
  public static func more(square: Box, widget: Box, reach: Double, badge: Double, inside: Double, gap: Double) -> Box? {
    let clear = badge / 2 - inside - gap, own = badge / 2 + inside
    let more = Box(
      minX: max(square.minX - reach, widget.minX + own), minY: max(square.minY - reach, widget.minY + own),
      maxX: widget.maxX - clear, maxY: widget.maxY - clear)
    return more.isEmpty ? nil : more
  }
}
