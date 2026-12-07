import Foundation

// The Filters page's layout (search spec 6.6 "The layout model" and "Kept"): an ordered list of (widget, size), placed by one
// deterministic first-fit packer, and kept as `searchLayout` in `AppSettings`, one per device. It never names a widget: it
// reads the catalogue (6.15).

/// One widget as the packer placed it, in cells of the grid.
public struct PackedWidget: Hashable, Sendable {
  public let id: SearchWidgetID
  public let size: WidgetSize
  public let row: Int
  public let column: Int
  public let columns: Int
  public let rows: Int
}

extension WidgetSize {
  /// Columns × rows on a grid of `columns`: four, or two at accessibility text sizes (6.14), where Tile is 1×1, Strip and Row
  /// 2×1, Small and Medium 2×2, Large 2×4. The saved size stays what it is.
  public func span(columns grid: Int) -> (columns: Int, rows: Int) {
    guard grid < 4 else { return (columns, rows) }
    switch self {
    case .tile: return (1, 1)
    case .strip, .row: return (min(2, grid), 1)
    case .small, .medium: return (min(2, grid), 2)
    case .large: return (min(2, grid), 4)
    }
  }

  /// How far apart two sizes are for the resize handle: √(Δcolumns² + Δrows²).
  public func distance(to other: WidgetSize) -> Double {
    Double((columns - other.columns) * (columns - other.columns) + (rows - other.rows) * (rows - other.rows)).squareRoot()
  }
}

extension SearchWidget {
  /// The size a stored one is drawn at: itself where it is offered; otherwise the nearest offered size by the resize distance,
  /// the default on a tie (6.6 "Kept"). A size this app does not know is drawn at the default.
  public func drawnSize(_ stored: String) -> WidgetSize {
    guard let size = WidgetSize(rawValue: stored) else { return defaultSize }
    if sizes.contains(size) { return size }
    let nearest = sizes.map { size.distance(to: $0) }.min() ?? 0
    let ties = sizes.filter { abs(size.distance(to: $0) - nearest) < 1e-9 }
    return ties.contains(defaultSize) ? defaultSize : ties.first ?? defaultSize
  }

  /// The same widget, introduced otherwise (for tests of the rule).
  func introduced(_ rule: Introduced) -> SearchWidget {
    var copy = self
    copy.introduced = rule
    return copy
  }
}

/// The user's arrangement of the Filters page and the quick bar.
public struct SearchLayout: Hashable, Sendable {
  /// One entry as stored: its id and size as text, so that what a newer app wrote goes back as it came.
  public struct Entry: Hashable, Sendable, Codable {
    public let id: String
    public let size: String

    public init(id: String, size: String) {
      self.id = id
      self.size = size
    }
  }

  public static let version = 1

  public var widgets: [Entry]
  public var hidden: [String]
  public var quick: [String]
  /// Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New".
  public private(set) var isNew: Set<SearchWidgetID> = []
  /// False: the stored text could not be read (damaged, or another `v`), and the first-run layout stands in for it.
  public private(set) var isReadable = true
  /// Changed by the user since it was read: only then is it written (an unreadable text stays until an edit).
  public var isEdited = false
  /// The text it was read from.
  public private(set) var original: String?

  public init(entries: [WidgetEntry], hidden: [SearchWidgetID] = [], quick: [SearchWidgetID] = []) {
    widgets = entries.map { Entry(id: $0.id.rawValue, size: $0.size.rawValue) }
    self.hidden = hidden.map(\.rawValue)
    self.quick = quick.map(\.rawValue)
  }

  /// The first-run layout, and what Reset brings back.
  public static var defaults: SearchLayout { SearchLayout(entries: SearchWidget.defaultLayout, quick: SearchWidget.defaultQuick) }

  // MARK: Reading and writing

  private struct Stored: Codable {
    let v: Int
    let widgets: [Entry]
    let hidden: [String]
    let quick: [String]
  }

  /// `searchLayout` as `AppSettings` keeps it; nil while the user never arranged anything. Ids this app does not know stay
  /// where they are, undrawn; ids of `catalogue` the text has in none of its lists are placed by their `introduced` rule.
  public static func read(_ text: String?, catalogue: [SearchWidget] = SearchWidget.all) -> SearchLayout {
    var layout = defaults
    if let text {
      if let stored = try? JSONDecoder().decode(Stored.self, from: Data(text.utf8)), stored.v == version {
        layout.widgets = stored.widgets
        layout.hidden = stored.hidden
        layout.quick = stored.quick
      } else {
        layout.isReadable = false
      }
    }
    layout.original = text
    // A widget never seen (6.6 "Kept"): shown at its default size, or put in Hidden. Never into the quick bar.
    let listed = Set(layout.widgets.map(\.id) + layout.hidden)
    for widget in catalogue where !listed.contains(widget.id.rawValue) {
      switch widget.introduced {
      case .shown: layout.widgets.append(Entry(id: widget.id.rawValue, size: widget.defaultSize.rawValue))
      case .hidden:
        layout.hidden.append(widget.id.rawValue)
        layout.isNew.insert(widget.id)
      }
    }
    return layout
  }

  /// The text to store.
  public var text: String {
    let data = (try? Self.encoder.encode(Stored(v: Self.version, widgets: widgets, hidden: hidden, quick: quick))) ?? Data()
    return String(decoding: data, as: UTF8.self)
  }

  /// What `searchLayout` holds now: the layout once the user changed it, the text it was read from until then.
  public var toStore: String? { isEdited ? text : original }

  private static let encoder: JSONEncoder = {
    let encoder = JSONEncoder()
    encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
    return encoder
  }()

  // MARK: What is drawn

  /// The widgets the page draws, in order, each at the size it is drawn at: known to this app, not hidden, not twice, and
  /// shown here (`isShown`: neither gated by the server or the page, nor empty for the whole scope).
  public func drawn(_ isShown: (SearchWidgetID) -> Bool) -> [WidgetEntry] {
    let hiddenIds = Set(hidden)
    var seen = Set<SearchWidgetID>()
    return widgets.compactMap { entry in
      guard let id = SearchWidgetID(rawValue: entry.id), !hiddenIds.contains(entry.id), isShown(id), seen.insert(id).inserted
      else { return nil }
      return WidgetEntry(id, id.descriptor.drawnSize(entry.size))
    }
  }

  /// What Hidden lists: those this app knows and that are offered here. A gated one is not listed (6.6 "Kept").
  public func hiddenIds(_ isShown: (SearchWidgetID) -> Bool) -> [SearchWidgetID] {
    var seen = Set<SearchWidgetID>()
    return hidden.compactMap { SearchWidgetID(rawValue: $0) }.filter { isShown($0) && seen.insert($0).inserted }
  }

  /// The quick filters in the user's order. Ids this app does not know stay stored and are left out here; the bar draws at
  /// most five of those the page shows (`SearchQuickBar`).
  public var quickIds: [SearchWidgetID] { quick.compactMap { SearchWidgetID(rawValue: $0) } }

  // MARK: Columns

  /// The Filters page's columns for its content's `width` (U12, spec 6.14): four on a phone, two at accessibility text sizes,
  /// and on a wider screen as many more as fit at a phone's spacing, four at a time (two at a time at accessibility sizes),
  /// up to twelve. Sizes stay columns × rows, so a wide screen puts wide widgets side by side.
  public static func columns(width: Double, gap: Double, isLargeText: Bool) -> Int {
    // At accessibility sizes a column is twice as wide.
    let pitch = isLargeText ? phonePitch * 2 : phonePitch, step = isLargeText ? 2 : 4
    let steps = max(1, Int(((max(0, width) + gap) / (pitch * Double(step))).rounded(.down)))
    return min(step * steps, mostColumns)
  }

  /// A column and its gap on the narrowest phone: four of them fill it.
  static let phonePitch = 88.0
  static let mostColumns = 12

  // MARK: The packer

  /// Each widget in list order takes the first cell, in reading order, where it fits; nothing moves back to fill a hole
  /// beyond that rule. The only source of positions (6.6).
  public static func pack(_ entries: [WidgetEntry], columns grid: Int = 4) -> [PackedWidget] {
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

  /// The list in packed reading order, so that list order, screen order and VoiceOver order are the same. Entries not drawn
  /// keep their place after the drawn entry before them; only drawn ones move.
  public func inPackedOrder(columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> SearchLayout {
    let shown = drawn(isShown)
    let packed = Self.pack(shown, columns: columns)
    let order = Dictionary(uniqueKeysWithValues: packed.map { ($0.id, ($0.row, $0.column)) })
    let drawnIds = Set(shown.map(\.id.rawValue))
    // Each drawn entry with the undrawn ones after it; those before the first drawn entry stay first.
    var leading: [Entry] = []
    var runs: [(id: SearchWidgetID, entries: [Entry])] = []
    var placed = Set<String>()
    for entry in widgets {
      if drawnIds.contains(entry.id), placed.insert(entry.id).inserted, let id = SearchWidgetID(rawValue: entry.id) {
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
