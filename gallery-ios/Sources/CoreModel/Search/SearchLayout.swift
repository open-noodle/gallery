import Foundation

// The Filters page's layout: the widget grid's layout (`WidgetGridLayout`, an ordered list of (widget, size), placed by one
// deterministic first-fit packer) and the quick bar, kept as `searchLayout` in `AppSettings`, one per device. It never names
// a widget: it reads the catalogue.

/// One widget as the packer placed it, in cells of the grid.
public typealias PackedWidget = PackedGridItem<SearchWidgetID>

extension SearchWidget {
  /// Its layout facts, for the grid.
  public var grid: GridWidget {
    GridWidget(sizes: sizes, defaultSize: defaultSize, introduced: introduced, name: name, icon: icon)
  }

  /// The same widget, introduced otherwise (for tests of the rule).
  func introduced(_ rule: Introduced) -> SearchWidget {
    var copy = self
    copy.introduced = rule
    return copy
  }
}

/// The user's arrangement of the Filters page and the quick bar.
public struct SearchLayout: GridHolder {
  /// One entry as stored: its id and size as text, so that what a newer app wrote goes back as it came.
  public typealias Entry = GridStoredEntry

  public static let version = 1

  /// The widgets and Hidden.
  public var grid: WidgetGridLayout<SearchWidgetID>
  public var quick: [String]

  public var widgets: [Entry] {
    get { grid.widgets }
    set { grid.widgets = newValue }
  }

  public var hidden: [String] {
    get { grid.hidden }
    set { grid.hidden = newValue }
  }

  public init(entries: [WidgetEntry], hidden: [SearchWidgetID] = [], quick: [SearchWidgetID] = []) {
    grid = WidgetGridLayout(entries: entries, hidden: hidden)
    self.quick = quick.map(\.rawValue)
  }

  /// The first-run layout, and what Reset brings back.
  public static var defaults: SearchLayout { SearchLayout(entries: SearchWidget.defaultLayout, quick: SearchWidget.defaultQuick) }

  // MARK: Reading and writing

  /// `searchLayout` as `AppSettings` keeps it; nil while the user never arranged anything. Ids this app does not know stay
  /// where they are, undrawn; ids of `catalogue` the text has in none of its lists are placed by their `introduced` rule.
  public static func read(_ text: String?, catalogue: [SearchWidget] = SearchWidget.all) -> SearchLayout {
    var layout = defaults
    var isReadable = true
    if let text {
      if let stored = GridText.read(text, version: version, list: "quick") {
        layout.widgets = stored.widgets
        layout.hidden = stored.hidden
        layout.quick = stored.list
      } else {
        isReadable = false
      }
    }
    // A widget never seen: shown at its default size, or put in Hidden. Never into the quick bar.
    layout.grid.wasRead(from: text, isReadable: isReadable, catalogue: catalogue.map { ($0.id, $0.grid) })
    return layout
  }

  /// The text to store (`searchLayout`; `toStore` is what it holds now).
  public var text: String { GridText(widgets: widgets, hidden: hidden, list: quick).write(version: Self.version, list: "quick") }

  // MARK: What is drawn

  /// The widgets the page draws, in order, each at the size it is drawn at: known to this app, not hidden, not twice, and
  /// shown here (`isShown`: neither gated by the server or the page, nor empty for the whole scope).
  public func drawn(_ isShown: (SearchWidgetID) -> Bool) -> [WidgetEntry] { grid.drawn(isShown) }

  /// What Hidden lists: those this app knows and that are offered here. A gated one is not listed.
  public func hiddenIds(_ isShown: (SearchWidgetID) -> Bool) -> [SearchWidgetID] { grid.hiddenIds(isShown) }

  /// The quick filters in the user's order. Ids this app does not know stay stored and are left out here; the bar draws at
  /// most five of those the page shows (`SearchQuickBar`).
  public var quickIds: [SearchWidgetID] { quick.compactMap { SearchWidgetID(rawValue: $0) } }

  // MARK: Columns

  /// The Filters page's columns for its content's `width` (`GridColumns`).
  public static func columns(width: Double, gap: Double, isLargeText: Bool) -> Int {
    GridColumns.columns(width: width, gap: gap, isLargeText: isLargeText)
  }

  // MARK: The packer

  /// The grid's packer (`WidgetGridLayout.pack`): without bands, each widget in list order takes the first cell, in reading order,
  /// where it fits.
  public static func pack(_ entries: [WidgetEntry], columns grid: Int = 4) -> [PackedWidget] {
    WidgetGridLayout<SearchWidgetID>.pack(entries, columns: grid)
  }

  /// The list in packed reading order, so that list order, screen order and VoiceOver order are the same. Entries not drawn
  /// keep their place after the drawn entry before them; only drawn ones move.
  public func inPackedOrder(columns: Int = 4, _ isShown: (SearchWidgetID) -> Bool) -> SearchLayout {
    var sorted = self
    sorted.grid = grid.inPackedOrder(columns: columns, isShown)
    return sorted
  }

  /// The quick bar too.
  public func isSameArrangement(as other: SearchLayout) -> Bool {
    widgets == other.widgets && hidden == other.hidden && quick == other.quick
  }
}
