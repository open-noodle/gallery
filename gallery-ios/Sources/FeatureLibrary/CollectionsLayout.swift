import CoreModel
import Foundation

// The Collections page as a grid of widgets (#1425): its sections and the pins placed on it, kept as `libraryLayout` in
// `AppSettings`, one per account as the pins are. `libraryPins` stays what is pinned and the row's order; the layout only
// says which pins have a widget of their own, where, and at what size. It never names a section outside the catalogue.

/// A section of the Collections page, in the untouched page's order: the one list of sections (`allCases`). Its raw value is
/// what `libraryLayout` stores: renaming one loses its place in every saved layout.
public enum CollectionsSection: String, CaseIterable, Hashable, Sendable {
  case pinned, albums, spaces, favorites, videos, recentlyAdded, people, places, memories

  /// Favorites, Videos and Recently added: today's quick row, three sections since (#1425).
  public static let quickLists: [CollectionsSection] = [.favorites, .videos, .recentlyAdded]

  /// The list a quick section shows.
  public var list: LibraryList? {
    switch self {
    case .favorites: .favorites
    case .videos: .videos
    case .recentlyAdded: .recentlyAdded
    default: nil
    }
  }

  /// Shown, while the user has not touched it, by the platform's rule against the bar (`CollectionsContext.untouchedShown`).
  public var followsBar: Bool { self == .albums || self == .spaces }
}

/// A widget of the Collections page: a section, or a pin placed on the page, whose raw value is `pin:` and the pin's text
/// exactly as `libraryPins` keeps it. Every pin shares one descriptor.
public enum CollectionsWidgetID: GridID {
  case section(CollectionsSection)
  case pin(String)

  public static let pinPrefix = "pin:"

  public init?(rawValue: String) {
    if let section = CollectionsSection(rawValue: rawValue) {
      self = .section(section)
    } else if rawValue.hasPrefix(Self.pinPrefix), rawValue.count > Self.pinPrefix.count {
      self = .pin(String(rawValue.dropFirst(Self.pinPrefix.count)))
    } else {
      return nil
    }
  }

  public var rawValue: String {
    switch self {
    case let .section(section): section.rawValue
    case let .pin(text): Self.pinPrefix + text
    }
  }

  public var grid: GridWidget {
    switch self {
    case let .section(section): CollectionsCatalogue.widget(section)
    case .pin: CollectionsCatalogue.pin
    }
  }
}

/// The page's widgets: each section's layout facts and where it is offered, in `CollectionsSection`'s order. A new section is a
/// case there, a case in each switch here, its views and its strings (the spec's "Adding a section later").
public enum CollectionsCatalogue {
  /// Each section and its layout facts, for `CollectionsLayout.read`.
  public static var widgets: [(id: CollectionsWidgetID, widget: GridWidget)] {
    CollectionsSection.allCases.map { (.section($0), widget($0)) }
  }

  /// Whether `section` is offered here: Spaces only where the server has them. One that is not is neither drawn nor listed in
  /// Hidden, and its stored entry keeps its place.
  public static func isAvailable(_ section: CollectionsSection, _ c: CollectionsContext) -> Bool {
    switch section {
    case .spaces: c.hasSpaces
    case .pinned, .albums, .favorites, .videos, .recentlyAdded, .people, .places, .memories: true
    }
  }

  /// The default size of every section is a band that wraps today's shelf, measured at its own height: so the untouched page
  /// is today's. Its other sizes are cells, so that on a wide screen they sit side by side.
  public static func widget(_ section: CollectionsSection) -> GridWidget {
    switch section {
    case .pinned:
      GridWidget(sizes: [.row, .medium], defaultSize: .row, bands: [.row, .medium], name: "library_pinned", icon: "pin")
    case .albums:
      GridWidget(sizes: [.small, .medium, .large, .xlarge], defaultSize: .medium, bands: [.medium], name: "albums", icon: "rectangle.stack")
    case .spaces:
      GridWidget(sizes: [.small, .medium, .large, .xlarge], defaultSize: .medium, bands: [.medium], name: "spaces", icon: "person.2")
    case .favorites: quickList(name: "favorites", icon: "heart")
    case .videos: quickList(name: "videos", icon: "play.rectangle")
    case .recentlyAdded: quickList(name: "recently_added", icon: "clock")
    case .people:
      GridWidget(sizes: [.small, .medium, .large, .xlarge], defaultSize: .medium, bands: [.medium], name: "people", icon: "person.crop.circle")
    case .places:
      GridWidget(sizes: [.small, .medium, .large, .xlarge], defaultSize: .medium, bands: [.medium], name: "places", icon: "map")
    case .memories:
      GridWidget(sizes: [.small, .medium, .large, .xlarge], defaultSize: .medium, bands: [.medium], name: "memories", icon: "clock.arrow.circlepath")
    }
  }

  /// Favorites, Videos or Recently added, each a section of its own: today's quick tile at its default size, a tile, and a
  /// pin's widget of the list at its other sizes. Cells at every size.
  private static func quickList(name: String, icon: String) -> GridWidget {
    GridWidget(sizes: [.tile, .strip, .small, .medium], defaultSize: .tile, name: name, icon: icon)
  }

  /// A pin on the page: a tile when it leaves the row, cells at every size, and unpinned rather than hidden.
  public static let pin = GridWidget(
    sizes: [.tile, .strip, .small, .medium, .large], defaultSize: .tile, removal: .remove, name: "library_pinned", icon: "pin"
  )
}

/// What a draw of the page knows: the pins (`libraryPins`' texts, in their order), whether the server has Spaces, and the
/// platform's rule for Albums and Spaces the user has not touched.
public struct CollectionsContext: Sendable {
  public var pins: [String]
  public var hasSpaces: Bool
  /// Asked only for a section that `followsBar` and is not in `touched`, on every draw.
  public var untouchedShown: @Sendable (CollectionsSection) -> Bool

  /// Whether a pin's page is here to be drawn (a deleted album's is not): one that is not keeps its entry and place.
  public var pinShown: @Sendable (String) -> Bool

  public init(
    pins: [String], hasSpaces: Bool, untouchedShown: @escaping @Sendable (CollectionsSection) -> Bool,
    pinShown: @escaping @Sendable (String) -> Bool = { _ in true }
  ) {
    self.pins = pins
    self.hasSpaces = hasSpaces
    self.untouchedShown = untouchedShown
    self.pinShown = pinShown
  }

  /// The iOS rule, today's `LibraryShelf.shown`: a shelf that stands for a place of the bar is shown while the bar does not
  /// show that place.
  public static func shownBesideBar(_ bar: Set<CollectionsSection>) -> @Sendable (CollectionsSection) -> Bool {
    { !bar.contains($0) }
  }
}

/// The user's arrangement of the Collections page.
public struct CollectionsLayout: GridHolder {
  public typealias ID = CollectionsWidgetID

  public static let version = 1

  /// The widgets and Hidden. A change that hides, shows or resizes Albums or Spaces puts it in `touched`.
  public var grid: WidgetGridLayout<ID> {
    didSet { noteTouched(was: oldValue) }
  }

  /// Albums and Spaces once the user hid, showed or resized them: from then on only the layout decides whether they are
  /// drawn. Ids this app does not know stay.
  public var touched: [String]

  public init(entries: [GridEntry<ID>], hidden: [ID] = [], touched: [String] = []) {
    grid = WidgetGridLayout(entries: entries, hidden: hidden)
    self.touched = touched
  }

  /// The untouched page, and what Reset brings back: today's page.
  public static var defaults: CollectionsLayout { defaults(catalogue: CollectionsCatalogue.widgets) }

  /// The untouched page of `catalogue`: each section at its default size, in order; one introduced hidden starts in Hidden,
  /// so that a section added later never changes today's page (not marked new: a new user has nothing to compare it with).
  public static func defaults(catalogue: [(id: ID, widget: GridWidget)]) -> CollectionsLayout {
    CollectionsLayout(
      entries: catalogue.filter { $0.widget.introduced == .shown }.map { GridEntry($0.id, $0.widget.defaultSize) },
      hidden: catalogue.filter { $0.widget.introduced == .hidden }.map(\.id))
  }

  private mutating func noteTouched(was old: WidgetGridLayout<ID>) {
    for section in CollectionsSection.allCases where section.followsBar && !touched.contains(section.rawValue) {
      let id = section.rawValue
      func state(_ g: WidgetGridLayout<ID>) -> [String] { [g.hidden.contains(id) ? "hidden" : ""] + g.widgets.filter { $0.id == id }.map(\.size) }
      if state(old) != state(grid) { touched.append(id) }
    }
  }

  // MARK: Reading and writing

  /// `libraryLayout` as `AppSettings` keeps it; nil while the user never arranged the page. `pins` are `libraryPins`' texts:
  /// a pin widget whose pin is not among them is left out here, and so dropped at the next write. Ids this app does not know
  /// stay where they are, undrawn; sections the text has in none of its lists are placed by their `introduced` rule.
  public static func read(
    _ text: String?, pins: [String], catalogue: [(id: ID, widget: GridWidget)] = CollectionsCatalogue.widgets
  ) -> CollectionsLayout {
    var layout = defaults(catalogue: catalogue)
    var isReadable = true
    var touched: [String] = []
    if let text {
      if let stored = GridText.read(text, version: version, list: "touched") {
        layout.grid.widgets = stored.widgets
        layout.grid.hidden = stored.hidden
        touched = stored.list
      } else {
        isReadable = false
      }
    }
    layout.grid.split()
    let pinned = Set(pins)
    func isGone(_ id: String) -> Bool { if case let .pin(text)? = ID(rawValue: id) { !pinned.contains(text) } else { false } }
    layout.grid.widgets.removeAll { isGone($0.id) }
    layout.grid.hidden.removeAll(where: isGone)
    layout.grid.wasRead(from: text, isReadable: isReadable, catalogue: catalogue)
    // Last: what reading did to the lists is not the user's.
    layout.touched = touched
    return layout
  }

  /// The quick row's id before it became three sections.
  static let quick = "quick"

  /// The text to store (`libraryLayout`; `toStore` is what it holds now).
  public var text: String {
    GridText(widgets: grid.widgets, hidden: grid.hidden, list: touched).write(version: Self.version, list: "touched")
  }

  public func isSameArrangement(as other: CollectionsLayout) -> Bool {
    grid.widgets == other.grid.widgets && grid.hidden == other.grid.hidden && touched == other.touched
  }

  // MARK: What is drawn

  /// Whether the page draws `id`, Hidden aside: a pin while it is pinned and its page is here; a section where it is offered,
  /// and Albums and Spaces, until touched, by the platform's rule. One that is not is neither drawn nor listed in Hidden, and
  /// leaves no gap.
  public func isShown(_ c: CollectionsContext) -> (ID) -> Bool {
    let touched = Set(touched), pins = Set(c.pins)
    return { id in
      switch id {
      case let .pin(text): return pins.contains(text) && c.pinShown(text)
      case let .section(section):
        guard CollectionsCatalogue.isAvailable(section, c) else { return false }
        return !section.followsBar || touched.contains(section.rawValue) || c.untouchedShown(section)
      }
    }
  }

  /// The widgets the page draws, in order, each at the size it is drawn at.
  public func drawn(_ c: CollectionsContext) -> [GridEntry<ID>] { grid.drawn(isShown(c)) }

  /// Albums or Spaces the bar holds: untouched, offered here, and not shown beside the bar.
  public func heldByBar(_ c: CollectionsContext) -> (ID) -> Bool {
    let touched = Set(touched)
    return { id in
      guard case let .section(section) = id, section.followsBar, !touched.contains(section.rawValue),
        CollectionsCatalogue.isAvailable(section, c)
      else { return false }
      return !c.untouchedShown(section)
    }
  }

  /// What Hidden lists: what is in it and offered here, then Albums and Spaces the bar holds, to be added (#1425).
  public func hiddenIds(_ c: CollectionsContext) -> [ID] {
    let shown = isShown(c), held = heldByBar(c)
    let listed = grid.hiddenIds { shown($0) || held($0) }
    let more = grid.widgets.compactMap { ID(rawValue: $0.id) }.filter { held($0) && !listed.contains($0) }
    return listed + more.reduce(into: [ID]()) { if !$0.contains($1) { $0.append($1) } }
  }

  /// The grid's packer.
  public static func pack(_ entries: [GridEntry<ID>], columns: Int = 4) -> [PackedGridItem<ID>] {
    WidgetGridLayout<ID>.pack(entries, columns: columns)
  }

  // MARK: Editing

  public mutating func move(_ id: ID, to index: Int, columns: Int = 4, _ c: CollectionsContext) {
    grid.move(id, to: index, columns: columns, isShown(c))
  }

  public mutating func resize(_ id: ID, to size: WidgetSize, columns: Int = 4, _ c: CollectionsContext) {
    grid.resize(id, to: size, columns: columns, isShown(c))
  }

  public mutating func hide(_ id: ID, columns: Int = 4, _ c: CollectionsContext) { grid.hide(id, columns: columns, isShown(c)) }

  public mutating func restore(_ id: ID, columns: Int = 4, _ c: CollectionsContext) {
    restore(id, columns: columns, isShown(c))
  }

  /// Added from Hidden. Albums or Spaces, untouched, is touched: from then on the layout alone decides. One the bar held is
  /// drawn where its entry stands; one in Hidden comes back at the end.
  public mutating func restore(_ id: ID, columns: Int, _ isShown: (ID) -> Bool) {
    if case let .section(section) = id, section.followsBar, !touched.contains(section.rawValue) {
      touched.append(section.rawValue)
      if !grid.hidden.contains(id.rawValue), grid.widgets.contains(where: { $0.id == id.rawValue }) {
        grid.isEdited = true
        return
      }
    }
    grid.restore(id, columns: columns, isShown)
  }

  /// The untouched page: the default sections (`defaults`, a section introduced hidden in Hidden), no pin widget (every pin is
  /// back in the row, none is unpinned), nothing touched. What a newer app stored stays. Written even where only `touched`
  /// changes, so that it is cleared.
  public mutating func reset() { reset(catalogue: CollectionsCatalogue.widgets) }

  public mutating func reset(catalogue: [(id: ID, widget: GridWidget)]) {
    grid.reset(Self.defaults(catalogue: catalogue).grid)
    grid.widgets.removeAll { if case .pin? = ID(rawValue: $0.id) { true } else { false } }
    if !touched.isEmpty { grid.isEdited = true }
    touched = []
  }

  // MARK: Pins

  /// The pins that sit in the Pinned row, in `libraryPins`' order: those without a widget of their own.
  public func rowPins(_ c: CollectionsContext) -> [String] {
    let placed = Set(grid.widgets.compactMap { entry -> String? in
      if case let .pin(text)? = ID(rawValue: entry.id) { text } else { nil }
    })
    return c.pins.filter { !placed.contains($0) }
  }

  /// A pin of the row onto the page, as a widget at `index` among the drawn ones.
  public mutating func place(_ pin: String, at index: Int, size: WidgetSize = .tile, columns: Int = 4, _ c: CollectionsContext) {
    guard c.pins.contains(pin) else { return }
    grid.insert(.pin(pin), size: size, at: index, columns: columns, isShown(c))
  }

  /// A pin widget back into the row at `index` of the row: its widget goes, and the pin moves within `libraryPins` to stand
  /// there, before the row's pin now at `index`, or last past the row's end. The new `libraryPins`.
  public mutating func putBack(_ pin: String, at index: Int, columns: Int = 4, _ c: CollectionsContext) -> [String] {
    // A hidden row would put the pin out of sight.
    guard c.pins.contains(pin), !hidesRow else { return c.pins }
    grid.remove(.pin(pin), columns: columns, isShown(c))
    let row = rowPins(c).filter { $0 != pin }
    var pins = c.pins.filter { $0 != pin }
    if index >= 0, index < row.count, let at = pins.firstIndex(of: row[index]) {
      pins.insert(pin, at: at)
    } else {
      pins.append(pin)
    }
    return pins
  }

  /// The Pinned row is in Hidden: a pin is never left there, out of sight (`pinned`, `putBack`).
  public var hidesRow: Bool { grid.hidden.contains(CollectionsSection.pinned.rawValue) }

  /// After `pin` was pinned (it is in `c.pins`, at the end): with the Pinned row hidden, it lands as a tile at the start of
  /// the page, so that it is never out of sight. With the row shown, it is in the row and nothing changes here. Every way of
  /// pinning ends here: `LibraryModel.pin`, and "+ Add" in edit mode (`CollectionsEditing.add`).
  public mutating func pinned(_ pin: String, columns: Int = 4, _ c: CollectionsContext) {
    guard c.pins.contains(pin), hidesRow,
      !grid.widgets.contains(where: { $0.id == ID.pin(pin).rawValue })
    else { return }
    grid.insert(.pin(pin), size: .tile, at: 0, columns: columns, isShown(c))
  }

  /// Unpinning: the pin leaves `libraryPins` and its widget, if it has one, leaves the layout. The new `libraryPins`.
  public mutating func unpin(_ pin: String, columns: Int = 4, _ c: CollectionsContext) -> [String] {
    if grid.widgets.contains(where: { $0.id == ID.pin(pin).rawValue }) || grid.hidden.contains(ID.pin(pin).rawValue) {
      grid.remove(.pin(pin), columns: columns, isShown(c))
    }
    return c.pins.filter { $0 != pin }
  }
}

extension WidgetGridLayout where ID == CollectionsWidgetID {
  /// A layout stored before the quick row became three sections: where it stood, Favorites, Videos and Recently added stand
  /// as tiles, hidden if it was. One of them the text already has keeps its own entry.
  mutating func split() {
    let known = Set(widgets.map(\.id) + hidden)
    let added = CollectionsSection.quickLists.map(\.rawValue).filter { !known.contains($0) }
    let quick = CollectionsLayout.quick
    guard widgets.contains(where: { $0.id == quick }) || hidden.contains(quick) else { return }
    widgets = widgets.flatMap { $0.id == quick ? added.map { GridStoredEntry(id: $0, size: WidgetSize.tile.rawValue) } : [$0] }
    hidden = hidden.flatMap { $0 == quick ? added : [$0] }
  }
}
