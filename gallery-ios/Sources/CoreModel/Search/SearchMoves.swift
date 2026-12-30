import Foundation

// Albums and spaces are where a search looks, never a filter: picking one moves the search there with its
// filters, and Back brings it back. Each scope takes people in its own words, so they are translated on the way; what a scope
// cannot take is dropped, said so, and comes back on the way back.

/// What moving people needs to know about the viewer's spaces.
public struct SearchSpaces: Hashable, Sendable {
  /// The spaces the viewer's timeline shows; nil while their list has not been read.
  public var timeline: Set<String>?

  public init(timeline: Set<String>? = nil) { self.timeline = timeline }
}

/// A page the search moved on from: where it is, what it searched, where its grid stood before the search, and what moving
/// on dropped, which comes back when the search returns there.
public struct SearchStop: Hashable, Sendable {
  public var place: String
  public var depth: Int
  public var scope: SearchScope
  public var anchor: SearchAnchor?
  public var dropped: SearchFilters

  public init(place: String, depth: Int, scope: SearchScope, anchor: SearchAnchor? = nil, dropped: SearchFilters = SearchFilters()) {
    self.place = place
    self.depth = depth
    self.scope = scope
    self.anchor = anchor
    self.dropped = dropped
  }
}

extension SearchScope {
  /// As the albums list names it: a space's album is an album.
  var listed: SearchScope { if case let .spaceAlbum(id) = self { .album(id) } else { self } }

  /// What it is, where no name for it is known.
  var word: WidgetText {
    switch self {
    case .photos: .key("library")
    case .album, .spaceAlbum: .key("album")
    case .space: .key("spaces_space")
    case .person, .spacePerson: .key("people")
    case let .place(city): .verbatim(city)
    case let .tag(path, _): .verbatim(path)
    case .favorites: .key("favorites")
    case .archive: .key("archive")
    case .videos: .key("videos")
    case .recentlyAdded: .key("recently_added")
    case .recentlyTaken: .key("recently_taken")
    }
  }

  /// Its symbol, as the Library's rows show it.
  public var symbol: String {
    switch self {
    case .photos: "photo.on.rectangle.angled"
    case .album, .spaceAlbum: "rectangle.stack"
    case .space: "person.2"
    case .person, .spacePerson: "person.crop.circle"
    case .place: "mappin.and.ellipse"
    case .tag: "tag"
    case .favorites: "heart"
    case .archive: "archivebox"
    case .videos: "video"
    case .recentlyAdded, .recentlyTaken: "photo.on.rectangle"
    }
  }

  /// An album or a space: the field shows where it searches.
  public var hasScopeControl: Bool {
    switch self {
    case .album, .spaceAlbum, .space: true
    default: false
    }
  }
}

extension SearchPerson {
  /// Who this is, whatever the words of the scope they were chosen in.
  private enum Who {
    /// The viewer's own person, by their profile id.
    case own(String)
    /// A space's person, by their id, and their space when it is known.
    case spacePerson(String, space: String?)
  }

  static let personToken = "person:", spacePersonToken = "space-person:"

  private func who(from: SearchScope?) -> Who {
    let fromSpace: String? = switch from {
    case let .space(id)?, let .spacePerson(id, _)?: "\(id)"
    default: nil
    }
    if let profile {
      return profile.kind == .spacePerson ? .spacePerson(profile.id, space: profile.space ?? fromSpace) : .own(profile.id)
    }
    if filterId.hasPrefix(Self.spacePersonToken) {
      return .spacePerson(String(filterId.dropFirst(Self.spacePersonToken.count)), space: nil)
    }
    if filterId.hasPrefix(Self.personToken) { return .own(String(filterId.dropFirst(Self.personToken.count))) }
    // A bare id is a space's person inside a space, and the viewer's own anywhere else.
    if let fromSpace { return .spacePerson(filterId, space: fromSpace) }
    return .own(filterId)
  }

  /// This person as `scope` takes them, or nil where the server would find nothing for them. `from` is the scope they were
  /// chosen in, which says who a person without a profile is.
  ///
  /// - A space takes the bare ids of its own people, and nobody else: which space person one's own person is can't be told.
  /// - An album takes one's own people by bare id, as its option lists name them, and a space's person as a `space-person:`
  ///   token, which it resolves while browsing, and in a text search only when that space is shown in the timeline.
  /// - The Library and the pages within it take `person:` tokens, or bare ids from a viewer with no timeline spaces; a space's
  ///   person only when that space is shown in the timeline.
  /// - The owner's own pages take bare ids of their own people, and no space's.
  public func moved(from: SearchScope?, to scope: SearchScope, isQuery: Bool, spaces: SearchSpaces) -> SearchPerson? {
    let who = who(from: from)
    func shown(_ space: String?) -> Bool { space.map { spaces.timeline?.contains($0) == true } ?? false }
    let id: String?
    switch (scope, who) {
    case let (.space(space), .spacePerson(person, inSpace)), let (.spacePerson(space, _), .spacePerson(person, inSpace)):
      id = inSpace == "\(space)" ? person : nil
    case (.space, .own), (.spacePerson, .own):
      id = nil
    case let (.album, .own(person)), let (.spaceAlbum, .own(person)):
      id = person
    case let (.album, .spacePerson(person, space)), let (.spaceAlbum, .spacePerson(person, space)):
      id = !isQuery || shown(space) ? Self.spacePersonToken + person : nil
    case let (.photos, .own(person)), let (.place, .own(person)), let (.tag, .own(person)), let (.videos, .own(person)), let (.favorites, .own(person)):
      id = spaces.timeline?.isEmpty == true ? person : Self.personToken + person
    case let (.photos, .spacePerson(person, space)), let (.place, .spacePerson(person, space)),
      let (.tag, .spacePerson(person, space)),
      let (.videos, .spacePerson(person, space)), let (.favorites, .spacePerson(person, space)):
      id = shown(space) ? Self.spacePersonToken + person : nil
    case let (.person, .own(person)), let (.archive, .own(person)), let (.recentlyAdded, .own(person)),
      let (.recentlyTaken, .own(person)):
      id = person
    case (.person, .spacePerson), (.archive, .spacePerson), (.recentlyAdded, .spacePerson), (.recentlyTaken, .spacePerson):
      id = nil
    }
    guard let id else { return nil }
    if id == filterId { return self }
    let known: PersonProfile = switch who {
    case let .own(person): profile ?? PersonProfile(id: person, kind: .person)
    case let .spacePerson(person, space): profile ?? PersonProfile(id: person, kind: .spacePerson, space: space)
    }
    return SearchPerson(filterId: id, name: name, profile: known)
  }

  /// The same person, whatever the words.
  func isSame(_ other: SearchPerson) -> Bool {
    if filterId == other.filterId { return true }
    guard let a = profile, let b = other.profile else { return false }
    return a.id == b.id && a.kind == b.kind
  }
}

extension SearchFilters {
  /// What `scope` keeps of these, and what it drops: the people it can't take, and what the scope itself fixes (the album
  /// filter inside an album), unless `keepsFixed`, as on the way back, where a fixed filter is only left unsent.
  public func moved(
    from: SearchScope?, to scope: SearchScope, isQuery: Bool, spaces: SearchSpaces, keepsFixed: Bool = false
  ) -> (kept: SearchFilters, dropped: SearchFilters) {
    var kept = self, dropped = SearchFilters()
    kept.people = []
    for person in people {
      if let now = person.moved(from: from, to: scope, isQuery: isQuery, spaces: spaces) {
        if !kept.people.contains(where: { $0.filterId == now.filterId }) { kept.people.append(now) }
      } else {
        dropped.people.append(person)
      }
    }
    if favorites == .shared, !scope.offersSharedFavorites {
      kept.favorites = .mine
      dropped.favorites = .shared
    }
    guard !keepsFixed else { return (kept, dropped) }
    for section in scope.fixedSections {
      switch section {
      case .albums: (kept.album, dropped.album) = (.any, album)
      case .places: (kept.place, dropped.place) = (nil, place)
      case .favorites: (kept.favoritesOnly, dropped.favoritesOnly) = (false, favoritesOnly)
      case .archived: (kept.archivedOnly, dropped.archivedOnly) = (false, archivedOnly)
      case .mediaType: (kept.mediaType, dropped.mediaType) = (.all, mediaType)
      case .tags:
        dropped.setTags(tags, untagged: untagged)
        kept.setTags([], untagged: false)
      case .people, .when, .rating, .camera, .text, .untagged: break
      }
    }
    return (kept, dropped)
  }

  /// What was dropped on the way out to `scope` comes back: the people who are not here again, and each fixed filter where
  /// nothing has taken its place. Shared favorites come back over the viewer's own they became there, unless those were
  /// turned off since.
  mutating func restore(_ dropped: SearchFilters, from scope: SearchScope) {
    for person in dropped.people where !people.contains(where: { $0.isSame(person) }) { people.append(person) }
    if album == .any { album = dropped.album }
    if place == nil { place = dropped.place }
    if tags.isEmpty, !untagged { setTags(dropped.tags, untagged: dropped.untagged) }
    let isOpen = !scope.fixedSections.contains(.favorites)
    if favorites == .all, !isOpen { favorites = dropped.favorites == .shared && archivedOnly ? .mine : dropped.favorites }
    if favorites == .mine, isOpen, dropped.favorites == .shared, !archivedOnly { favorites = .shared }
    if !archivedOnly { archivedOnly = dropped.archivedOnly }
    if mediaType == .all { mediaType = dropped.mediaType }
  }
}

extension SearchSession {
  /// The stop Back returns to: the page under this one in its tab. Nil: Back ends the search.
  public var backStop: SearchStop? {
    guard let last = trail.last, last.place == place, last.depth < depth else { return nil }
    return last
  }

  /// A page with `scope` was put on top of this one: the search moves there and starts from its top. Gives what it dropped.
  @discardableResult
  public mutating func move(to scope: SearchScope, place: String, depth: Int, spaces: SearchSpaces) -> SearchFilters {
    let (kept, dropped) = state.filters.moved(from: self.scope, to: scope, isQuery: state.isQueryMode, spaces: spaces)
    trail.append(SearchStop(place: self.place, depth: self.depth, scope: self.scope, anchor: anchor, dropped: dropped))
    state.filters = kept
    self.scope = scope
    self.place = place
    self.depth = depth
    anchor = nil
    return dropped
  }

  /// Back to the last stop. Gives what the stop's scope cannot take of what was added since.
  @discardableResult
  public mutating func back(spaces: SearchSpaces) -> SearchFilters {
    guard let stop = trail.popLast() else { return SearchFilters() }
    var (kept, dropped) = state.filters.moved(
      from: scope, to: stop.scope, isQuery: state.isQueryMode, spaces: spaces, keepsFixed: true)
    kept.restore(stop.dropped, from: scope)
    state.filters = kept
    scope = stop.scope
    place = stop.place
    depth = stop.depth
    anchor = stop.anchor
    return dropped
  }

  /// Back as far as the stop at `depth` of this tab, or as far as the way back goes: what each page dropped comes back on the
  /// way. Gives what was dropped going back.
  @discardableResult
  public mutating func back(to depth: Int, spaces: SearchSpaces) -> SearchFilters {
    var dropped = SearchFilters()
    while self.depth > depth, backStop != nil {
      for person in back(spaces: spaces).people where !dropped.people.contains(where: { $0.isSame(person) }) {
        dropped.people.append(person)
      }
    }
    return dropped
  }

  /// "Library": the Photos tab's own page, `place` at depth 0, searching `scope`. In its own tab the search goes back
  /// through the pages it moved through, and the pages over the Library are gone; from another tab, that tab's page is the
  /// way back.
  @discardableResult
  public mutating func library(_ scope: SearchScope, place: String, anchor: SearchAnchor?, spaces: SearchSpaces) -> SearchFilters {
    guard self.place == place else {
      let dropped = move(to: scope, place: place, depth: 0, spaces: spaces)
      self.anchor = anchor
      return dropped
    }
    var dropped = back(to: 0, spaces: spaces)
    if depth > 0 {
      let (kept, more) = state.filters.moved(from: self.scope, to: scope, isQuery: state.isQueryMode, spaces: spaces)
      dropped.people += more.people
      state.filters = kept
      self.scope = scope
      depth = 0
      self.anchor = anchor
    }
    return dropped
  }
}

extension SearchStop: Codable {
  private enum Keys: String, CodingKey { case place, depth, scope, anchor, dropped }

  /// A stop of a scope this version cannot name is not read; anything else missing is its default.
  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: Keys.self)
    self.init(
      place: box.lenient(String.self, .place) ?? "photos", depth: max(0, box.lenient(Int.self, .depth) ?? 0),
      scope: try box.decode(SearchScope.self, forKey: .scope), anchor: box.lenient(SearchAnchor.self, .anchor),
      dropped: box.lenient(SearchFilters.self, .dropped) ?? SearchFilters()
    )
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(place, forKey: .place)
    try box.encode(depth, forKey: .depth)
    try box.encode(scope, forKey: .scope)
    try box.encodeIfPresent(anchor, forKey: .anchor)
    try box.encode(dropped, forKey: .dropped)
  }
}
