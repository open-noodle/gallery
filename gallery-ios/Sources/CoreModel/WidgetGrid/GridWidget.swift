import Foundation

// The widget grid's ids and their layout facts, for every page arranged as a grid of widgets (the Filters page, and the
// Collections page of #1425). The engine never names a widget: each page's id type describes its widgets through `grid`.

/// A page's widget id. Its raw value is what the page's stored layout keeps; an unknown raw value gives nil, so that what a
/// newer app wrote stays stored where it is and is not drawn.
public protocol GridID: Hashable, Sendable {
  init?(rawValue: String)
  var rawValue: String { get }
  /// Its layout facts.
  var grid: GridWidget { get }
}

/// A closed set: a new size would touch the resizer, the size labels and the reflow. Extra large is the Collections page's
/// (#1425), about one phone screen of the grid: ten rows of 57-point cells and 9-point gaps are 651 points, what an iPhone 17
/// Pro shows between the page's header and its tab bar (675). The Filters page offers no widget at it.
public enum WidgetSize: String, CaseIterable, Codable, Sendable {
  case tile, strip, small, row, medium, large
  case xlarge

  /// Of the 4-column grid.
  public var columns: Int {
    switch self {
    case .tile: 1
    case .strip, .small: 2
    case .row, .medium, .large, .xlarge: 4
    }
  }

  public var rows: Int {
    switch self {
    case .tile, .strip, .row: 1
    case .small, .medium: 2
    case .large: 4
    case .xlarge: 10
    }
  }

  public var area: Int { columns * rows }

  /// Columns × rows on a grid of `columns`: four, or two at accessibility text sizes, where Tile is 1×1, Strip and Row
  /// 2×1, Small and Medium 2×2, Large 2×4, Extra large 2×10. The saved size stays what it is.
  public func span(columns grid: Int) -> (columns: Int, rows: Int) {
    guard grid < 4 else { return (columns, rows) }
    switch self {
    case .tile: return (1, 1)
    case .strip, .row: return (min(2, grid), 1)
    case .small, .medium: return (min(2, grid), 2)
    case .large: return (min(2, grid), 4)
    case .xlarge: return (min(2, grid), 10)
    }
  }

  /// How far apart two sizes are for the resize handle: √(Δcolumns² + Δrows²).
  public func distance(to other: WidgetSize) -> Double {
    Double((columns - other.columns) * (columns - other.columns) + (rows - other.rows) * (rows - other.rows)).squareRoot()
  }
}

/// What the layout needs to know of a widget: its sizes, where it goes when a stored layout has never seen it, what taking it
/// off the page does, its name and icon, and how tall it is at each size.
public struct GridWidget: Hashable, Sendable {
  /// Where a widget a stored layout has not seen goes.
  public enum Introduced: Hashable, Sendable { case shown, hidden }

  /// What − does: into Hidden, or its entry is deleted (a pin widget's unpin).
  public enum Removal: Hashable, Sendable { case hide, remove }

  /// `cells`: `size.rows` cells of the grid. `band`: the grid's whole width, one row as tall as the widget measures itself,
  /// and a barrier the packer never fills across.
  public enum Height: Hashable, Sendable { case cells, band }

  /// In order of area; the resize handle steps through them in this order.
  public let sizes: [WidgetSize]
  public let defaultSize: WidgetSize
  public var introduced: Introduced
  public let removal: Removal
  /// A string key.
  public let name: String
  /// An SF Symbol.
  public let icon: String
  /// The sizes it is drawn at as a band; every other size is cells.
  public let bands: Set<WidgetSize>

  public init(
    sizes: [WidgetSize], defaultSize: WidgetSize, introduced: Introduced = .shown, removal: Removal = .hide,
    bands: Set<WidgetSize> = [], name: String, icon: String
  ) {
    self.sizes = sizes
    self.defaultSize = defaultSize
    self.introduced = introduced
    self.removal = removal
    self.bands = bands
    self.name = name
    self.icon = icon
  }

  public func height(_ size: WidgetSize) -> Height { bands.contains(size) ? .band : .cells }

  /// The size a stored one is drawn at: itself where it is offered; otherwise the nearest offered size by the resize distance,
  /// the default on a tie. A size this app does not know is drawn at the default.
  public func drawnSize(_ stored: String) -> WidgetSize {
    guard let size = WidgetSize(rawValue: stored) else { return defaultSize }
    if sizes.contains(size) { return size }
    let nearest = sizes.map { size.distance(to: $0) }.min() ?? 0
    let ties = sizes.filter { abs(size.distance(to: $0) - nearest) < 1e-9 }
    return ties.contains(defaultSize) ? defaultSize : ties.first ?? defaultSize
  }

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
    // As far down as its tallest size, and never less than four rows: what a widget of the Filters page reaches.
    wantedRows = min(max(wantedRows, 1), Double(max(4, sizes.map { $0.span(columns: grid).rows }.max() ?? 4)))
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
