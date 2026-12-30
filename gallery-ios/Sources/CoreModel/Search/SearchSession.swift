import Foundation

// The search that is open: one at a time, owned by the shell above the pages, saved with it and restored.

extension LibraryView: Codable {}

/// Where a grid stood: a photo and how far down the screen it was.
public struct SearchAnchor: Hashable, Codable, Sendable {
  public let key: RowKey
  public let y: Double
  public init(key: RowKey, y: Double) {
    self.key = key
    self.y = y
  }
}

/// One search, open on a page of a tab.
public struct SearchSession: Hashable, Sendable {
  /// The shell's place (tab) it is open in.
  public var place: String
  /// The page it started on: how many pages stood over the tab's first page then. Back there ends it first.
  public var depth: Int
  public var scope: SearchScope
  public var state = SearchState()
  /// Where the page's grid stood before the search covered it; ✕ brings it back there.
  public var anchor: SearchAnchor?
  /// The pages it moved on from, the last one first to come back to.
  public var trail: [SearchStop] = []

  public init(place: String, depth: Int, scope: SearchScope, anchor: SearchAnchor? = nil) {
    self.place = place
    self.depth = depth
    self.scope = scope
    self.anchor = anchor
  }
}

extension SearchSession: Codable {
  private enum Keys: String, CodingKey { case place, depth, scope, state, anchor, trail }

  /// Missing keys are their defaults, except the scope: a search of something this version cannot name is not read.
  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: Keys.self)
    self.init(
      place: box.lenient(String.self, .place) ?? "photos", depth: max(0, box.lenient(Int.self, .depth) ?? 0),
      scope: try box.decode(SearchScope.self, forKey: .scope), anchor: box.lenient(SearchAnchor.self, .anchor)
    )
    state = box.lenient(SearchState.self, .state) ?? SearchState()
    trail = box.lenientList(SearchStop.self, .trail)
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(place, forKey: .place)
    try box.encode(depth, forKey: .depth)
    try box.encode(scope, forKey: .scope)
    try box.encode(state, forKey: .state)
    try box.encodeIfPresent(anchor, forKey: .anchor)
    if !trail.isEmpty { try box.encode(trail, forKey: .trail) }
  }
}

/// What Search does on a page: search its scope, search the list it is, or nothing of its own, so that
/// the Library is searched instead.
public enum PageSearch: Hashable, Sendable {
  case scope(SearchScope)
  case list
  case none

  /// `route` is the page; nil is the Photos tab's first page, which shows `view`. `user` is whose archive and recent lists are.
  public init(_ route: Route?, view: LibraryView, user: RemoteId) {
    guard let route else {
      self = .scope(.photos(view))
      return
    }
    switch route {
    case let .album(id): self = .scope(.album(id))
    case let .space(id): self = .scope(.space(id))
    case let .spaceAlbum(_, album): self = .scope(.spaceAlbum(album))
    case let .person(id): self = .scope(.person(id))
    case let .spacePerson(id, space): self = .scope(.spacePerson(space: space, person: id))
    case let .place(city): self = .scope(.place(city))
    case let .tag(path, ids): self = .scope(.tag(path, ids: ids))
    case let .photoList(list):
      switch list {
      case .favorites: self = .scope(.favorites)
      case .videos: self = .scope(.videos)
      case .archive: self = .scope(.archive(owner: user))
      case .recentlyAdded: self = .scope(.recentlyAdded(owner: user))
      case .recentlyTaken: self = .scope(.recentlyTaken(owner: user))
      case .trash: self = .none
      }
    case .albums, .spaces, .people, .places, .map, .mapAt, .memories, .spaceAlbums, .sharedLinks, .partners, .folder, .deviceAlbums, .tags:
      self = .list
    // Every page is named, so that a new one has to say what Search does on it. One photo or one memory, forms and the
    // settings have nothing to narrow, nor has the Library's first page.
    case .connect, .settings, .preferenceSettings, .gridSettings, .pictureCacheSettings, .languageSettings, .advancedSettings,
      .headerSettings, .networkingSettings, .logs, .viewerSettings, .notificationSettings, .syncStatus, .whatsNew, .asset, .memory,
      .albumActivity, .library, .sharedLink, .backup, .cleanup:
      self = .none
    // Photos the server's search has no scope for: a partner's, a device album's and the locked ones.
    case .partner, .deviceAlbum, .lockedFolder: self = .none
    }
  }
}
