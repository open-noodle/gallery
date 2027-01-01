// Acting from the field: the selection's actions in typing's order, the photos an action or a picker
// works on, and the pickers that stand in for the list. Pure: App says what the selection offers and runs what is chosen.

/// The photos an action works on: those selected, or every result when nothing is (6.7.1).
public enum TypingTarget: Hashable, Sendable {
  case selection(Int)
  case results(Int)

  public var count: Int {
    switch self {
    case let .selection(n), let .results(n): n
    }
  }

  /// "Add all" loads every result first; above this many it asks (6.7.1, the builder's number).
  public static let askAbove = 5_000

  /// So many results that loading them all is asked first.
  public var asks: Bool { if case let .results(n) = self { n > Self.askAbove } else { false } }
}

/// A picker, or the new album's name, standing in for the list (6.7.1), with the photos it is for.
public struct TypingSubpanel: Hashable, Sendable {
  /// "Add to album…": "‹ Add 12 photos to", New album…, the albums.
  public static let pickAlbum = "pickAlbum"
  /// "Add to space…": the spaces the viewer may add to.
  public static let pickSpace = "pickSpace"
  /// "Create album": the typed text is the name, "with N photos", Create.
  public static let createAlbum = "createAlbum"
  public static let all: Set<String> = [pickAlbum, pickSpace, createAlbum]

  public let id: String
  public let target: TypingTarget

  public init(_ id: String, target: TypingTarget) {
    self.id = id
    self.target = target
  }
}

/// One of the selection's actions as its bar offers it, for typing (App reads them off `SelectionOffer`). Role, read-only mode
/// and what the photos allow were already applied there: what is not offered is not here.
public struct SelectionActionEntry: Hashable, Sendable {
  public let id: String
  public let title: WidgetText
  public let icon: String
  public let isDestructive: Bool
  public let needsServer: Bool

  public init(_ id: String, title: WidgetText, icon: String, isDestructive: Bool = false, needsServer: Bool = true) {
    self.id = id
    self.title = title
    self.icon = icon
    self.isDestructive = isDestructive
    self.needsServer = needsServer
  }
}

extension AddToPicker {
  /// A space may be a destination.
  public var hasSpaces: Bool {
    switch self {
    case .albumsAndSpaces, .albumsAndOtherSpaces: true
    case .none, .albumsOnly: false
    }
  }
}

extension SearchScope {
  /// The album or space photos are added to.
  public var addId: RemoteId? {
    switch self {
    case let .album(id), let .space(id): id
    default: nil
    }
  }
}

extension TypingContext {
  /// The photos the open picker, or else an action, works on now.
  public var target: TypingTarget { panel?.target ?? (selected > 0 ? .selection(selected) : .results(total ?? 0)) }

  /// An album or a space the photos of `target` may be put into: the viewer may add to it, the selection may go to its kind,
  /// and it is not the page searched (a space is no destination for its own photos; photos are already in their album).
  public func canAdd(to entry: SearchScopeEntry) -> Bool {
    guard entry.canAdd, entry.scope != scope else { return false }
    switch target {
    case .selection: return entry.isSpace ? adds.hasSpaces : adds != .none
    // Results go to albums.
    case .results: return !entry.isSpace
    }
  }
}

extension TypingAction {
  /// The selection's actions in typing's order (6.7.1): Add to album…, Create album and Add to space… where the selection may
  /// go there, then the bar's own, Share first. Their ids are `selection:<id>`, which App runs.
  public static func selection(_ offered: [SelectionActionEntry]) -> [TypingAction] {
    var list = [
      TypingAction(
        "addToAlbum", title: { _ in .plain(.key("search_add_to_album")) }, icon: "rectangle.stack", target: .selection,
        keywords: ["album"], isOffered: { $0.adds != .none }, effect: .subpanel(TypingSubpanel.pickAlbum)),
      TypingAction(
        "createAlbum", title: { _ in .plain(.key("create_album")) }, icon: "plus", target: .selection,
        keywords: ["new album"], isOffered: { $0.adds != .none }, effect: .subpanel(TypingSubpanel.createAlbum)),
      TypingAction(
        "addToSpace", title: { _ in .plain(.key("search_add_to_space")) }, icon: "person.2", target: .selection,
        keywords: ["space"],
        isOffered: { c in c.adds.hasSpaces && c.scopes.contains { $0.isSpace && c.canAdd(to: $0) } },
        effect: .subpanel(TypingSubpanel.pickSpace)),
    ]
    let ordered = offered.filter { $0.id == "share" } + offered.filter { $0.id != "share" }
    list += ordered.map { entry in
      TypingAction(
        "selection:\(entry.id)", title: { _ in .plain(entry.title) }, icon: entry.icon, target: .selection,
        isDestructive: entry.isDestructive, needsServer: entry.needsServer)
    }
    return list
  }
}

/// A search started from elsewhere: the Library with a reference photo, a tag or a person.
public struct SearchStart: Hashable, Sendable {
  public var state: SearchState
  public internal(set) var isPeopleCollection = false
  /// The page its people were chosen on, which says who a bare id is when they move into the Library.
  public var from: SearchScope?

  public init(_ state: SearchState, from: SearchScope? = nil) {
    self.state = state
    self.from = from
  }

  /// The viewer's Similar photos: photos like it, photos only, by relevance; the field shows it with its picture.
  public static func similar(to photo: RemoteId) -> SearchStart {
    var state = SearchState()
    state.setReference(photo)
    return SearchStart(state)
  }

  /// Words that named nothing where they were typed (the map), as a search of the Library.
  public static func words(_ typed: String) -> SearchStart {
    var state = SearchState()
    state.submit(typed)
    return SearchStart(state)
  }

  /// A tag chip of a photo's details.
  public static func tag(_ tag: PhotoTag) -> SearchStart {
    var state = SearchState()
    state.filters.toggle(SearchTag(id: "\(tag.id)", value: tag.value))
    return SearchStart(state)
  }

  /// A person's menu: as their page names them, a space's person as of that space.
  public static func person(_ person: Person) -> SearchStart {
    let scope: SearchScope = person.ref.space.map { .spacePerson(space: $0, person: person.ref.id) } ?? .person(person.ref.id)
    var state = SearchState()
    if let chosen = scope.fixedPerson(named: person.name) { state.filters.people = [chosen] }
    return SearchStart(state, from: scope)
  }
}
