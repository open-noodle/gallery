import Foundation

// A page of widgets: an ordered list of (widget, size), placed by one deterministic packer, and kept by the page as text.
// Moved from the Filters page's `SearchLayout` (#1425) without changing a rule; the page's own state wraps it (`GridHolder`).

/// One widget as the page draws it: its id and the size it is drawn at.
public struct GridEntry<ID: GridID>: Hashable, Sendable {
  public let id: ID
  public let size: WidgetSize
  public init(_ id: ID, _ size: WidgetSize) {
    self.id = id
    self.size = size
  }
}

extension GridEntry: Codable where ID: Codable {}

/// One widget as the packer placed it, in cells of the grid. A band spans every column of one row.
public struct PackedGridItem<ID: GridID>: Hashable, Sendable {
  public let id: ID
  public let size: WidgetSize
  public let row: Int
  public let column: Int
  public let columns: Int
  public let rows: Int
  public let isBand: Bool

  public init(id: ID, size: WidgetSize, row: Int, column: Int, columns: Int, rows: Int, isBand: Bool = false) {
    self.id = id
    self.size = size
    self.row = row
    self.column = column
    self.columns = columns
    self.rows = rows
    self.isBand = isBand
  }
}

/// One entry as stored: its id and size as text, so that what a newer app wrote goes back as it came.
public struct GridStoredEntry: Hashable, Sendable, Codable {
  public let id: String
  public let size: String

  public init(id: String, size: String) {
    self.id = id
    self.size = size
  }
}

/// Where a widget stands among those drawn, from 1: what VoiceOver reads after a move ("People, position 3 of 11").
public struct GridPosition: Hashable, Sendable {
  public let index: Int
  public let count: Int

  public init(index: Int, count: Int) {
    self.index = index
    self.count = count
  }
}

/// A page's own layout, which holds a grid and adds what is its own (the quick bar, pins): the editor works on it.
public protocol GridHolder: Hashable, Sendable {
  associatedtype ID: GridID
  var grid: WidgetGridLayout<ID> { get set }
  /// The text to store (`GridText`).
  var text: String { get }
  /// The page's first-run layout, keeping what a newer app stored.
  mutating func reset()
  /// Nothing the user arranged differs: the editor saves nothing then.
  func isSameArrangement(as other: Self) -> Bool
  /// Added from Hidden: the grid's `restore`, unless the page decides more.
  mutating func restore(_ id: ID, columns: Int, _ isShown: (ID) -> Bool)
}

extension GridHolder {
  public mutating func restore(_ id: ID, columns: Int, _ isShown: (ID) -> Bool) { grid.restore(id, columns: columns, isShown) }

  public func isSameArrangement(as other: Self) -> Bool {
    grid.widgets == other.grid.widgets && grid.hidden == other.grid.hidden
  }

  /// Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New".
  public var isNew: Set<ID> { grid.isNew }
  /// False: the stored text could not be read (damaged, or another `v`), and the first-run layout stands in for it.
  public var isReadable: Bool { grid.isReadable }
  /// Changed by the user since it was read: only then is it written (an unreadable text stays until an edit).
  public var isEdited: Bool {
    get { grid.isEdited }
    set { grid.isEdited = newValue }
  }
  /// The text it was read from.
  public var original: String? { grid.original }
  /// What the page stores now: the layout once the user changed it, the text it was read from until then.
  public var toStore: String? { isEdited ? text : original }
}

/// The grid's columns for a page's content.
public enum GridColumns {
  /// The columns for the content's `width`: four on a phone, two at accessibility text sizes, and on a wider screen as many
  /// more as fit at a phone's spacing, four at a time (two at a time at accessibility sizes), up to twelve. Sizes stay
  /// columns × rows, so a wide screen puts wide widgets side by side.
  public static func columns(width: Double, gap: Double, isLargeText: Bool) -> Int {
    // At accessibility sizes a column is twice as wide.
    let pitch = isLargeText ? phonePitch * 2 : phonePitch, step = isLargeText ? 2 : 4
    let steps = max(1, Int(((max(0, width) + gap) / (pitch * Double(step))).rounded(.down)))
    return min(step * steps, mostColumns)
  }

  /// A column and its gap on the narrowest phone: four of them fill it.
  static let phonePitch = 88.0
  static let mostColumns = 12
}

/// The user's arrangement of a page's widgets.
public struct WidgetGridLayout<ID: GridID>: Hashable, Sendable {
  public typealias Entry = GridStoredEntry
  public typealias Position = GridPosition

  public var widgets: [Entry]
  public var hidden: [String]
  /// Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New".
  public private(set) var isNew: Set<ID> = []
  /// False: the stored text could not be read (damaged, or another `v`), and the first-run layout stands in for it.
  public private(set) var isReadable = true
  /// Changed by the user since it was read: only then is it written (an unreadable text stays until an edit).
  public var isEdited = false
  /// The text it was read from.
  public private(set) var original: String?

  public init(entries: [GridEntry<ID>], hidden: [ID] = []) {
    widgets = entries.map { Entry(id: $0.id.rawValue, size: $0.size.rawValue) }
    self.hidden = hidden.map(\.rawValue)
  }

  public init(widgets: [Entry], hidden: [String]) {
    self.widgets = widgets
    self.hidden = hidden
  }

  // MARK: Reading

  /// What a page's reader does once it has the stored lists (or the first-run ones, `isReadable` false when the text could
  /// not be read): it keeps the text, and places each widget of `catalogue` the lists have in neither of them by its
  /// `introduced` rule. Ids this app does not know stay where they are, undrawn.
  public mutating func wasRead(from text: String?, isReadable: Bool, catalogue: [(id: ID, widget: GridWidget)]) {
    self.isReadable = isReadable
    original = text
    // A widget never seen: shown at its default size, or put in Hidden.
    let listed = Set(widgets.map(\.id) + hidden)
    for (id, widget) in catalogue where !listed.contains(id.rawValue) {
      switch widget.introduced {
      case .shown: widgets.append(Entry(id: id.rawValue, size: widget.defaultSize.rawValue))
      case .hidden:
        hidden.append(id.rawValue)
        isNew.insert(id)
      }
    }
  }

  // MARK: What is drawn

  /// The widgets the page draws, in order, each at the size it is drawn at: known to this app, not hidden, not twice, and
  /// shown here (`isShown`: neither gated by the server or the page, nor empty for the whole scope).
  public func drawn(_ isShown: (ID) -> Bool) -> [GridEntry<ID>] {
    let hiddenIds = Set(hidden)
    var seen = Set<ID>()
    return widgets.compactMap { entry in
      guard let id = ID(rawValue: entry.id), !hiddenIds.contains(entry.id), isShown(id), seen.insert(id).inserted
      else { return nil }
      return GridEntry(id, id.grid.drawnSize(entry.size))
    }
  }

  /// What Hidden lists: those this app knows and that are offered here. A gated one is not listed.
  public func hiddenIds(_ isShown: (ID) -> Bool) -> [ID] {
    var seen = Set<ID>()
    return hidden.compactMap { ID(rawValue: $0) }.filter { isShown($0) && seen.insert($0).inserted }
  }

  // MARK: The packer

  /// Bands split the list into runs of cells. Each widget of a run, in list order, takes the first cell, in reading order,
  /// below the band before the run, where it fits; nothing moves back to fill a hole beyond that rule, and nothing after a
  /// band fills a hole before it. A band takes the whole width of the row after the run before it. Without bands the whole
  /// list is one run. The only source of positions.
  public static func pack(_ entries: [GridEntry<ID>], columns grid: Int = 4) -> [PackedGridItem<ID>] {
    var out: [PackedGridItem<ID>] = []
    var run: [GridEntry<ID>] = []
    var top = 0
    func flush() {
      guard !run.isEmpty else { return }
      let packed = firstFit(run, columns: grid)
      out += top == 0 ? packed : packed.map {
        PackedGridItem(id: $0.id, size: $0.size, row: $0.row + top, column: $0.column, columns: $0.columns, rows: $0.rows)
      }
      top += packed.map { $0.row + $0.rows }.max() ?? 0
      run = []
    }
    for entry in entries {
      if entry.id.grid.height(entry.size) == .band {
        flush()
        out.append(PackedGridItem(id: entry.id, size: entry.size, row: top, column: 0, columns: grid, rows: 1, isBand: true))
        top += 1
      } else {
        run.append(entry)
      }
    }
    flush()
    return out
  }

  /// Each widget in list order takes the first cell, in reading order, where it fits.
  static func firstFit(_ entries: [GridEntry<ID>], columns grid: Int) -> [PackedGridItem<ID>] {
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
          return PackedGridItem(id: entry.id, size: entry.size, row: row, column: column, columns: w, rows: h)
        }
        row += 1
      }
    }
  }

  /// The list in packed reading order, so that list order, screen order and VoiceOver order are the same. Entries not drawn
  /// keep their place after the drawn entry before them; only drawn ones move.
  public func inPackedOrder(columns: Int = 4, _ isShown: (ID) -> Bool) -> WidgetGridLayout {
    let shown = drawn(isShown)
    let packed = Self.pack(shown, columns: columns)
    let order = Dictionary(uniqueKeysWithValues: packed.map { ($0.id, ($0.row, $0.column)) })
    let drawnIds = Set(shown.map(\.id.rawValue))
    // Each drawn entry with the undrawn ones after it; those before the first drawn entry stay first.
    var leading: [Entry] = []
    var runs: [(id: ID, entries: [Entry])] = []
    var placed = Set<String>()
    for entry in widgets {
      if drawnIds.contains(entry.id), placed.insert(entry.id).inserted, let id = ID(rawValue: entry.id) {
        runs.append((id, [entry]))
      } else if runs.isEmpty {
        leading.append(entry)
      } else {
        runs[runs.count - 1].entries.append(entry)
      }
    }
    runs.sort { a, b in
      let x = order[a.id] ?? (0, 0), y = order[b.id] ?? (0, 0)
      return x < y
    }
    var sorted = self
    sorted.widgets = leading + runs.flatMap(\.entries)
    return sorted
  }
}
