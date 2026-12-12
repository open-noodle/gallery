import Foundation

// Recent searches (search spec 6.7): the last ten, each a whole combination of filters and a text, in one list for every page
// (owner, 2026-12-05), kept per account. And the albums and spaces opened last, which typing offers before anything is typed.

/// One search as it is remembered: its filters and its text, never its scope or its sort.
public struct SearchRecent: Hashable, Sendable {
  public var filters: SearchFilters
  public var query: SearchQuery

  /// A similar photo is not kept: it would need its photo, and it brought only "photos only" along, which goes with it.
  public init(_ state: SearchState) {
    var state = state
    if case .similar = state.query { state.clearQuery() }
    filters = state.filters
    query = state.query
  }

  public var isEmpty: Bool { filters.isEmpty && query == .none }
}

public struct SearchRecents: Hashable, Sendable {
  public static let most = 10
  /// Kept of the opened ones; typing shows two (6.7).
  public static let mostOpened = 8

  /// Newest first.
  public private(set) var searches: [SearchRecent] = []
  /// Albums and spaces, newest first.
  public private(set) var openedScopes: [SearchScope] = []

  public init() {}

  /// A search that has a filter or a text. The same filters and text again are the same recent, moved to the top.
  public mutating func record(_ state: SearchState) {
    let recent = SearchRecent(state)
    guard !recent.isEmpty else { return }
    searches.removeAll { $0 == recent }
    searches.insert(recent, at: 0)
    searches = Array(searches.prefix(Self.most))
  }

  /// The session from `was` to `now`: a search is recorded when it ends or moves to another scope. Opening a photo does not
  /// end it, and changing it on its page records nothing.
  public mutating func follow(from was: SearchSession?, to now: SearchSession?) {
    guard let was else { return }
    if now == nil || now?.scope != was.scope { record(was.state) }
  }

  public mutating func clear() { searches = [] }

  /// An album or a space was opened; other pages are not kept.
  public mutating func opened(_ scope: SearchScope) {
    switch scope {
    case .album, .space, .spaceAlbum: break
    default: return
    }
    openedScopes.removeAll { $0 == scope }
    openedScopes.insert(scope, at: 0)
    openedScopes = Array(openedScopes.prefix(Self.mostOpened))
  }
}

// MARK: Kept as text (`ServerCache`, per account)

extension SearchRecent: Codable {
  private enum Keys: String, CodingKey { case filters, query }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: Keys.self)
    filters = box.lenient(SearchFilters.self, .filters) ?? SearchFilters()
    query = box.lenient(SearchQuery.self, .query) ?? .none
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(filters, forKey: .filters)
    try box.encode(query, forKey: .query)
  }
}

extension SearchRecents: Codable {
  private enum Keys: String, CodingKey { case searches, opened }

  /// Missing keys are empty; a recent or a scope this version cannot read is left out, and so is one with nothing left.
  public init(from decoder: any Decoder) throws {
    self.init()
    let box = try decoder.container(keyedBy: Keys.self)
    searches = Array(box.lenientList(SearchRecent.self, .searches).filter { !$0.isEmpty }.prefix(Self.most))
    openedScopes = Array(box.lenientList(SearchScope.self, .opened).prefix(Self.mostOpened))
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: Keys.self)
    try box.encode(searches, forKey: .searches)
    try box.encode(openedScopes, forKey: .opened)
  }

  public var text: String? { (try? JSONEncoder().encode(self)).map { String(decoding: $0, as: UTF8.self) } }

  /// Nothing, or text that cannot be read, is no recents.
  public static func read(_ text: String?) -> SearchRecents {
    guard let data = text.map({ Data($0.utf8) }), let read = try? JSONDecoder().decode(SearchRecents.self, from: data) else {
      return SearchRecents()
    }
    return read
  }
}
