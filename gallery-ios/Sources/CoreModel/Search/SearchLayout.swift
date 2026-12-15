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

  /// The size a stored one is drawn at: itself where it is offered; otherwise the nearest offered size by the resize distance,
  /// the default on a tie. A size this app does not know is drawn at the default.
  public func drawnSize(_ stored: String) -> WidgetSize { grid.drawnSize(stored) }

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

  /// Put in Hidden by their `introduced` rule when this was read: Hidden marks them "New".
  public var isNew: Set<SearchWidgetID> { grid.isNew }
  /// False: the stored text could not be read (damaged, or another `v`), and the first-run layout stands in for it.
  public var isReadable: Bool { grid.isReadable }
  /// Changed by the user since it was read: only then is it written (an unreadable text stays until an edit).
  public var isEdited: Bool {
    get { grid.isEdited }
    set { grid.isEdited = newValue }
  }
  /// The text it was read from.
  public var original: String? { grid.original }

  public init(entries: [WidgetEntry], hidden: [SearchWidgetID] = [], quick: [SearchWidgetID] = []) {
    grid = WidgetGridLayout(entries: entries, hidden: hidden)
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
    var isReadable = true
    if let text {
      if let stored = try? JSONDecoder().decode(Stored.self, from: Data(text.utf8)), stored.v == version {
        layout.widgets = stored.widgets
        layout.hidden = stored.hidden
        layout.quick = stored.quick
      } else {
        isReadable = false
      }
    }
    // A widget never seen: shown at its default size, or put in Hidden. Never into the quick bar.
    layout.grid.wasRead(from: text, isReadable: isReadable, catalogue: catalogue.map { ($0.id, $0.grid) })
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

  static var phonePitch: Double { GridColumns.phonePitch }
  static var mostColumns: Int { GridColumns.mostColumns }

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
