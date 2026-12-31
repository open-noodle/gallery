// Typing: the panel's list, drawn from registered sources over what is already loaded. The panel
// names no source, action or prefix: adding one is a registration, never an edit of the panel or of the builder.

/// What a row does when it is tapped.
public enum TypingEffect: Hashable, Sendable {
  /// Adds a widget's option to the filters; one already chosen stays.
  case addFilter(SearchWidgetID, WidgetOption)
  /// "Photos that look like …": a smart search with the text.
  case lookLike(String)
  /// "File names containing …", where there is no smart search.
  case fileName(String)
  /// A recent search replaces the filters and the text.
  case recall(SearchRecent)
  /// Moves the search into an album or a space, or to the Library.
  case moveScope(SearchScope)
  /// Back to the page the search moved on from, keeping the filters.
  case back
  /// Goes to a page; the search ends.
  case open(Route)
  /// Runs a registered action (6.7.1).
  case action(String)
  /// Turns the panel into a picker of its own (6.7.1): `TypingSubpanel`'s ids.
  case subpanel(String)
  /// Puts this text in the field: "More actions" types ">".
  case type(String)
  /// Puts the photos acted on (the selection, or the open picker's) into this album or space (6.7.1, C8).
  case addTo(SearchScope)
  /// A new album of this name with the photos acted on (6.7.1, C8).
  case create(String)
  /// Back from a picker to the list.
  case closePanel
}

/// What a row or a section says, for the screen to put in words. The model has no strings.
public enum TypingText: Hashable, Sendable {
  case plain(WidgetText)
  /// A recent: its values one after the other, "Anna · Kyoto".
  case joined([WidgetText])
  /// A string key with a `count`: "12 selected", "Select all 1,234".
  case counted(String, Int)
  /// "Photos that look like “…”".
  case looksLike(String)
  /// "Back to …", the page the search moved on from.
  case backTo(WidgetText)
  /// A string key with a `name`: "New album “Road trip”".
  case named(String, String)
}

public enum TypingIcon: Hashable, Sendable {
  /// One of search's symbols.
  case symbol(String)
  /// A person's face, a paw for a pet.
  case face(PersonProfile?, isPet: Bool)
  /// An album's or a space's cover.
  case cover(RowKey?, color: UInt32, isSpace: Bool)
}

/// One row of the panel (6.7.2): `{id, title, subtitle, icon, count?, isGreyed, primary, secondary}`.
public struct TypingItem: Hashable, Sendable, Identifiable {
  public let id: String
  public var title: TypingText
  /// Under the title: a city's country, an album's kind and count.
  public var subtitle: TypingText?
  public var icon: TypingIcon
  /// The photos it would leave, from the options loaded; nil where there is none to tell.
  public var count: Int?
  /// Nothing would be left, or it cannot be done now.
  public var isGreyed = false
  /// Already among the filters.
  public var isChosen = false
  /// The top hit names the page being searched: "You're searching here".
  public var isHere = false
  /// What Return runs; the row shows the hint.
  public var isReturn = false
  public var isDestructive = false
  /// Nil: a tap does nothing.
  public var primary: TypingEffect?
  /// With photos selected, an album's or space's "+ N": `.addTo` where the viewer may add to it.
  public var secondary: [TypingEffect] = []
  /// The name Return compares the typed text with; nil where Return never applies the row.
  public var name: String?
  /// How well it matched, for ranking across widgets.
  public var score: FuzzyScore?

  public init(
    id: String, title: TypingText, subtitle: TypingText? = nil, icon: TypingIcon, count: Int? = nil, primary: TypingEffect?
  ) {
    self.id = id
    self.title = title
    self.subtitle = subtitle
    self.icon = icon
    self.count = count
    self.primary = primary
  }
}

/// A section of the panel, in the order its source was registered with.
public struct TypingSection: Hashable, Sendable, Identifiable {
  public enum Style: Hashable, Sendable {
    case list
    /// The top hit's card.
    case card
    /// The new album's name, "with N photos", and Create (6.7.1).
    case form
  }

  public let id: String
  public let title: TypingText?
  public let style: Style
  public var items: [TypingItem]
  /// Recent's Clear.
  public let canClear: Bool
  /// A picker's way back to the list ("‹ Add 12 photos to").
  public var canClose = false
}

/// An album or a space search can move to, as App lists them.
public struct SearchScopeEntry: Hashable, Sendable {
  public let scope: SearchScope
  public let name: String
  public let count: Int
  public let cover: RowKey?
  public let color: UInt32
  /// The viewer may put photos there: an album's owner or editor, a space's. Unknown is no (fail closed).
  public let canAdd: Bool

  public init(_ scope: SearchScope, name: String, count: Int, cover: RowKey? = nil, color: UInt32 = 0, canAdd: Bool = false) {
    self.scope = scope
    self.name = name
    self.count = count
    self.cover = cover
    self.color = color
    self.canAdd = canAdd
  }

  public var isSpace: Bool { scope.isSpaceScope }
}

extension SearchScope {
  /// A space, as a place to add photos to.
  public var isSpaceScope: Bool { if case .space = self { true } else { false } }
}

/// The words matching needs from the screen: names of string keys in the reader's language, and the month names.
public struct TypingWords: Sendable {
  public let name: @Sendable (WidgetText) -> String
  /// January first.
  public let monthNames: [String]

  public init(name: @escaping @Sendable (WidgetText) -> String, monthNames: [String] = SuggestionMatcher.englishMonths) {
    self.name = name
    self.monthNames = monthNames
  }

  /// Names as they are, keys as themselves: for what has no screen.
  public static let plain = TypingWords(name: { text in
    switch text {
    case let .verbatim(name), let .key(name): name
    case let .stars(n): "\(n)"
    case let .date(date): "\(date)"
    }
  })
}

/// Everything a source matches against: all of it already loaded.
public struct TypingContext: Sendable {
  public var state = SearchState()
  public var scope: SearchScope
  /// Nil until the server said what it can do: no widget suggests before then.
  public var server: SearchServer?
  public var options = SearchOptions()
  public var scopes: [SearchScopeEntry] = []
  public var recents = SearchRecents()
  /// Photos selected.
  public var selected = 0
  /// Where the selection may go, as its bar says (`offeredActions`): no "+ N", "Add N" or Add to without it.
  public var adds = AddToPicker.none
  /// A picker or the new album's name standing in for the list (6.7.1).
  public var panel: TypingSubpanel?
  /// The results' total, for the results actions.
  public var total: Int?
  public var isOffline = false
  public var isReadOnly = false
  /// A person page's own person.
  public var fixed: SearchPerson?
  public var words: TypingWords
  public var actions: [TypingAction] = []
  /// Effects App can run now: action ids and `TypingSubpanel` ids, plus "open", "moveScope" and "back". A picker's id also
  /// runs what it picks: adding to an album or a space, creating an album. One it cannot is greyed.
  public var runnable: Set<String> = []
  /// The page Back returns to, and its name where App knows one.
  public var back: SearchScope?
  public var backName: String?

  public init(scope: SearchScope, words: TypingWords) {
    self.scope = scope
    self.words = words
  }

  /// The effect has someone to run it.
  public func canRun(_ effect: TypingEffect) -> Bool {
    switch effect {
    case .addFilter, .lookLike, .fileName, .recall, .type, .closePanel: true
    case let .addTo(scope): runnable.contains(scope.isSpaceScope ? TypingSubpanel.pickSpace : TypingSubpanel.pickAlbum)
    case .create: runnable.contains(TypingSubpanel.createAlbum)
    case .moveScope: runnable.contains("moveScope")
    case .back: runnable.contains("back")
    case .open: runnable.contains("open")
    case let .action(id), let .subpanel(id): runnable.contains(id)
    }
  }
}

/// What was typed: no text, plain text, or a prefix and what follows it.
public struct TypingQuery: Hashable, Sendable {
  public enum Mode: Hashable, Sendable {
    case empty, typed
    case prefix(Character)
  }

  public let mode: Mode
  /// After the prefix, trimmed.
  public let text: String

  /// At least `n` letters or digits typed.
  public func has(_ n: Int) -> Bool { Fuzzy.words(text).joined().count >= n }
}

/// A source of rows (6.7.2): `{id, section, prefix?, match(text, context)}`. Its section is its own: the id, the title and
/// the order (top hit 0, filters 10, albums & spaces 20, actions 30, smart 90).
public struct TypingSource: Sendable {
  public enum Shows: Hashable, Sendable { case empty, typed }

  public let id: String
  public let order: Int
  public let title: @Sendable (TypingContext) -> TypingText?
  public let style: TypingSection.Style
  public let canClear: Bool
  /// Without a prefix: before typing, while typing, or neither (it lists under a prefix only).
  public let shows: Set<Shows>
  /// The `TypingSubpanel` it lists in, and only there; nil for the list itself.
  public let panel: String?
  public let match: @Sendable (TypingQuery, TypingContext) -> [TypingItem]

  public init(
    _ id: String, order: Int, title: @escaping @Sendable (TypingContext) -> TypingText?, shows: Set<Shows>,
    style: TypingSection.Style = .list, canClear: Bool = false, panel: String? = nil,
    match: @escaping @Sendable (TypingQuery, TypingContext) -> [TypingItem]
  ) {
    self.id = id
    self.order = order
    self.title = title
    self.style = style
    self.canClear = canClear
    self.shows = shows
    self.panel = panel
    self.match = match
  }
}

/// A prefix the field takes: `{char, label, sources}`.
public struct TypingPrefix: Hashable, Sendable {
  public let char: Character
  /// A string key.
  public let label: String
  /// What it lists, by source id.
  public let sources: [String]

  public init(_ char: Character, label: String, sources: [String]) {
    self.char = char
    self.label = label
    self.sources = sources
  }
}

/// An action typing offers (6.7.1): `{id, title, icon, keywords, target, isOffered(context), run}`. It runs through its
/// effect, which App answers.
public struct TypingAction: Sendable {
  public enum Target: Hashable, Sendable {
    /// The photos selected.
    case selection
    /// The results, with nothing selected.
    case results
    /// Neither: Go to.
    case none
  }

  public let id: String
  public let title: @Sendable (TypingContext) -> TypingText
  public let icon: String
  /// More words it is found by, in English.
  public let keywords: [String]
  public let target: Target
  public let isDestructive: Bool
  /// Offline it is greyed.
  public let needsServer: Bool
  public let isOffered: @Sendable (TypingContext) -> Bool
  public let effect: TypingEffect

  public init(
    _ id: String, title: @escaping @Sendable (TypingContext) -> TypingText, icon: String, target: Target,
    isDestructive: Bool = false, needsServer: Bool = true, keywords: [String] = [],
    isOffered: @escaping @Sendable (TypingContext) -> Bool = { _ in true }, effect: TypingEffect? = nil
  ) {
    self.id = id
    self.title = title
    self.icon = icon
    self.keywords = keywords
    self.target = target
    self.isDestructive = isDestructive
    self.needsServer = needsServer
    self.isOffered = isOffered
    self.effect = effect ?? .action(id)
  }

  /// Offered on this page now: selection actions with photos selected, the others without; Go to only with nothing
  /// selected.
  public func offered(_ context: TypingContext) -> Bool {
    let fits = switch target {
    case .selection: context.selected > 0
    case .results, .none: context.selected == 0
    }
    return fits && isOffered(context)
  }
}

/// The sources, prefixes and actions typing draws from. Features add theirs through `SearchHooks` (C7); the panel and
/// `sections` never change for them.
public struct TypingRegistry: Sendable {
  public var sources: [TypingSource]
  public var prefixes: [TypingPrefix]

  public init(sources: [TypingSource], prefixes: [TypingPrefix]) {
    self.sources = sources
    self.prefixes = prefixes
  }

  /// In a picker the text only narrows it, or names the new album: no prefix is read there.
  public func query(_ raw: String, inPanel: Bool = false) -> TypingQuery {
    let text = dartTrim(raw)
    if inPanel { return TypingQuery(mode: text.isEmpty ? .empty : .typed, text: text) }
    guard let first = text.first else { return TypingQuery(mode: .empty, text: "") }
    if prefixes.contains(where: { $0.char == first }) {
      return TypingQuery(mode: .prefix(first), text: dartTrim(String(text.dropFirst())))
    }
    return TypingQuery(mode: .typed, text: text)
  }

  /// The panel's list for `raw` typed, in the sources' order, each section only where it has something. The row Return runs
  /// is marked.
  public func sections(_ raw: String, _ context: TypingContext) -> [TypingSection] {
    let panel = context.panel?.id
    let query = query(raw, inPanel: panel != nil)
    let chosen: [TypingSource]
    if let panel {
      chosen = sources.filter { $0.panel == panel }
    } else {
      let listed = sources.filter { $0.panel == nil }
      switch query.mode {
      case .empty: chosen = listed.filter { $0.shows.contains(.empty) }
      case .typed: chosen = listed.filter { $0.shows.contains(.typed) }
      case let .prefix(char):
        let ids = prefixes.first { $0.char == char }?.sources ?? []
        chosen = listed.filter { ids.contains($0.id) }
      }
    }
    var list = chosen.sorted { $0.order < $1.order }.compactMap { source -> TypingSection? in
      let items = source.match(query, context)
      guard !items.isEmpty else { return nil }
      return TypingSection(
        id: source.id, title: source.title(context), style: source.style, items: items, canClear: source.canClear)
    }
    // A picker's first section has the way back, and the picker marks its own row for Return.
    if panel != nil {
      if !list.isEmpty { list[0].canClose = true }
      return list
    }
    if let target = returnTarget(query, list) {
      for s in list.indices {
        for i in list[s].items.indices where list[s].items[i].id == target { list[s].items[i].isReturn = true }
      }
    }
    return list
  }

  /// What Return does with `raw` typed: the one suggestion whose name is the text, case and diacritics
  /// ignored; otherwise "Photos that look like", or the file name where there is no smart search. Never a search on a prefix,
  /// nor on nothing.
  public func returnEffect(_ raw: String, _ context: TypingContext) -> TypingEffect? {
    let list = sections(raw, context)
    return list.lazy.flatMap(\.items).first { $0.isReturn }?.primary
  }

  private func returnTarget(_ query: TypingQuery, _ list: [TypingSection]) -> String? {
    guard query.mode != .empty, !Fuzzy.words(query.text).isEmpty else { return nil }
    let exact = list.flatMap(\.items).filter { item in
      item.primary != nil && item.name.map { Fuzzy.isSame($0, query.text) } == true
    }
    if exact.count == 1 { return exact[0].id }
    // The row of all the text is listed only without a prefix, so a prefix never runs it.
    return list.flatMap(\.items).first { item in
      switch item.primary {
      case .lookLike, .fileName: true
      default: false
      }
    }?.id
  }
}

extension SearchState {
  /// A row's effect on the search: true where it was the search's to do. `fixed` is a person page's person, already in
  /// every request.
  @discardableResult public mutating func apply(_ effect: TypingEffect, fixed: SearchPerson? = nil) -> Bool {
    switch effect {
    case let .addFilter(widget, option):
      add(option, to: widget, fixed: fixed)
      return true
    case let .lookLike(text):
      return submit(text)
    case let .fileName(text):
      clearQuery()
      filters.text.fileName = dartTrim(text)
      return true
    case let .recall(recent):
      filters = recent.filters
      if case let .text(text) = recent.query { submit(text) } else { clearQuery() }
      return true
    case .moveScope, .back, .open, .action, .subpanel, .type, .addTo, .create, .closePanel:
      return false
    }
  }

  /// Chooses `option` in `widget` unless it is chosen already, or is the page's own person.
  public mutating func add(_ option: WidgetOption, to widget: SearchWidgetID, fixed: SearchPerson? = nil) {
    let descriptor = widget.descriptor
    guard !descriptor.selected(filters).contains(option.id), option.id != fixed?.filterId else { return }
    descriptor.select(option, in: &filters)
  }
}
