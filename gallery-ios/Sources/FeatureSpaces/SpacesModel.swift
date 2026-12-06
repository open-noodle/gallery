import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Why the list shows no space.
public enum EmptySpaces: Hashable, Sendable {
  /// The first sync is not through.
  case arriving, unreachable
  case none
  /// The query leaves every one out.
  case noMatch
}

/// The Spaces list's count line: `total` is set while the search narrows the list, `query` is the text typed, trimmed.
public struct SpacesCountLine: Hashable, Sendable {
  public let shown: Int
  public let total: Int?
  public let query: String

  public init(shown: Int, total: Int?, query: String) {
    self.shown = shown
    self.total = total
    self.query = query
  }
}

public enum SpacesContent: Hashable, Sendable {
  case loading, spaces, failed
  case empty(EmptySpaces)
}

/// The list of spaces (18a). Reads only while `run` does.
@MainActor @Observable
public final class SpacesModel {
  public private(set) var content = SpacesContent.loading
  /// What is shown, in its order.
  public private(set) var shown: [Space] = []
  public private(set) var all: [Space] = []
  public private(set) var status = SpacesStatus.unknown
  public private(set) var sort: SpaceSortMode
  public private(set) var reverse: Bool
  public var query = "" { didSet { if query != oldValue { arrange() } } }
  /// Members chosen in the list's search, "with Anna" (search spec 6.9).
  public var tokens: [ListToken] = [] { didSet { if tokens != oldValue { arrange() } } }
  /// The filter row the list has while searching (6.9); its choice goes with the search.
  public var filter = SpaceFilter.all { didSet { if filter != oldValue { arrange() } } }
  /// The list's search is open: the shell's field drives `query` and `tokens`.
  public private(set) var isSearching = false
  /// Spaces that are being deleted: out of the list until the server has answered.
  public private(set) var leaving: Set<RemoteId> = []
  /// The server's part could not be read: what is shown may be older than it.
  public private(set) var serverError: AppError?

  @ObservationIgnored let ports: SpacesPorts
  @ObservationIgnored private var state = SpacesState.loading

  public init(_ ports: SpacesPorts) {
    self.ports = ports
    let settings = ports.settings.value
    sort = settings.spaceSort
    reverse = settings.spaceSortReverse
  }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask {
        var opening = true
        for await now in self.ports.spaces.spaces() {
          await self.set(now, opening: opening)
          opening = false
        }
      }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
      group.addTask { for await now in self.ports.settings.state.values() { await self.set(now) } }
    }
  }

  /// A read starts with `.loading` ahead of its first answer. Coming back to the page starts a new read: what was shown
  /// stays until that answer, rather than the page going blank each time. This model is the one account's, so it is
  /// never another's that stays; a `.loading` later in the read (signed out) still empties it.
  private func set(_ state: SpacesState, opening: Bool) {
    if opening, state == .loading, case .ready = self.state { return }
    self.state = state
    if case let .ready(spaces) = state { all = spaces }
    // Of another account, or not known to be there.
    if state == .loading { all = [] }
    arrange()
  }

  private func set(_ status: SpacesStatus) {
    if self.status == status { return }
    self.status = status
    arrange()
  }

  private func set(_ settings: AppSettings) {
    if sort == settings.spaceSort, reverse == settings.spaceSortReverse { return }
    sort = settings.spaceSort
    reverse = settings.spaceSortReverse
    arrange()
  }

  private func arrange() {
    let here = all.filter { !leaving.contains($0.id) }
    let byId = Dictionary(here.map { ("\($0.id)", $0) }) { a, _ in a }
    // The list's search keeps the sort: what matches stays in its place (search spec 6.9).
    let sorted = filterAndSort(here.map(\.item), query: "", mode: sort, reverse: reverse).compactMap { byId[$0.id] }
    let next = searchSpaces(sorted, listQuery, filter)
    if shown != next { shown = next }
    let now: SpacesContent = switch state {
    case .loading: .loading
    case .failed: all.isEmpty ? .failed : .spaces
    case .ready:
      if !next.isEmpty { .spaces } else if !here.isEmpty { .empty(.noMatch) } else if status.hasSynced, !status.isSyncing { .empty(.none) } else {
        .empty(status.context.isOnline ? .arriving : .unreachable)
      }
    }
    if content != now { content = now }
  }

  // MARK: What the user does

  /// The one that is chosen turns round; another starts the right way round.
  public func choose(_ mode: SpaceSortMode) {
    let reverse = mode == sort && !reverse
    ports.settings.change {
      $0.spaceSort = mode
      $0.spaceSortReverse = reverse
    }
    set(ports.settings.value)
  }

  // MARK: List search (search spec 6.9)

  /// What the field holds.
  public var listQuery: ListQuery {
    get { ListQuery(text: query, tokens: tokens) }
    set {
      if query != newValue.text { query = newValue.text }
      if tokens != newValue.tokens { tokens = newValue.tokens }
    }
  }

  /// The line over the list: how many are shown and, while the search narrows the list (text, a member, the filter row), of
  /// how many (search spec 6.9).
  public var countLine: SpacesCountLine {
    let text = query.trimmed
    let narrowed = !text.isEmpty || !tokens.isEmpty || filter != .all
    return SpacesCountLine(shown: shown.count, total: narrowed ? all.count : nil, query: text)
  }

  /// The members "@" offers, the viewer not among them.
  public var people: [ListPerson] { spaceMembers(all, except: ports.viewer()) }

  public func startSearch() { isSearching = true }

  /// Everything again, where nothing is left to see; the search stays open.
  public func clearSearch() {
    filter = .all
    listQuery = ListQuery()
  }

  /// ✕: nothing typed, no member, the filter row gone with its choice; the list is as before the search.
  public func endSearch() {
    isSearching = false
    filter = .all
    listQuery = ListQuery()
  }

  /// Pulled down, or the tab tapped: server lists are not reactive (`gallery_bottom_nav.widget.dart`).
  public func refresh() async {
    async let news = ports.spaces.refresh(nil)
    await ports.sync()
    serverError = await news
  }

  public func cardActions(_ space: Space) -> [SpaceOperation] { spaceCardActions(space.role, status.context) }

  public func access(_ operation: SpaceOperation, _ space: Space) -> AlbumAccess { spaceAccess(operation, space.role, status.context) }

  /// Anybody signed in to a server with spaces.
  public var canCreate: AlbumAccess {
    if !status.context.hasSpaces || status.context.readOnly || ports.viewer() == nil { return .hidden }
    return status.context.isOnline ? .allowed : .offline
  }

  /// Gone from the list at once, and back when the server refuses. Returns whether it did it.
  public func delete(_ space: Space) async -> Bool {
    leaving.insert(space.id)
    arrange()
    let result = await ports.spaces.start(.delete(space.id)).value
    if result.error == nil { all.removeAll { $0.id == space.id } }
    leaving.remove(space.id)
    arrange()
    return result.error == nil
  }

  /// "Anna added 12 new", or "12 new", as the card says it. Nil without news.
  public func news(_ space: Space, _ tr: Strings) -> String? {
    guard let count = space.newPhotos, count > 0 else { return nil }
    let shown = count > Self.mostNew ? "\(Self.mostNew)+" : "\(count)"
    if let name = space.lastContributor, !name.isEmpty { return tr(S.spaces_card_contributor_new, ["name": .text(name), "count": .text(shown)]) }
    return tr(S.spaces_card_new_photos, ["count": .text(shown)])
  }

  static let mostNew = 99
}

extension SpaceFilter {
  var label: StringKey {
    switch self {
    case .all: S.all
    case .mine: S.my_spaces
    case .sharedWithMe: S.shared_with_me
    }
  }
}

extension SpaceSortMode {
  var title: StringKey {
    switch self {
    case .name: S.name
    case .recentActivity: S.sort_recent_activity
    case .dateCreated: S.sort_date_created
    case .members: S.sort_members
    case .photos: S.sort_photos
    }
  }
}
