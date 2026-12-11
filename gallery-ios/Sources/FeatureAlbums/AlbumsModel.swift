import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Why the list shows no album.
public enum EmptyAlbums: Hashable, Sendable {
  /// The first sync is not through.
  case arriving, unreachable
  case none
  /// The query or the filter leaves every one out.
  case noMatch
}

public enum AlbumsContent: Hashable, Sendable {
  case loading, albums, failed
  case empty(EmptyAlbums)
}

/// The album list (17.1). Reads only while `run` does.
@MainActor @Observable
public final class AlbumsModel {
  public private(set) var content = AlbumsContent.loading
  /// What is shown, in its order.
  public private(set) var shown: [Album] = []
  public private(set) var all: [Album] = []
  public private(set) var status = AlbumsStatus.unknown
  public private(set) var sort: AlbumSort
  public private(set) var isGrid: Bool
  public var query = "" { didSet { if query != oldValue { arrange() } } }
  public var filter = AlbumFilter.all { didSet { if filter != oldValue { arrange() } } }
  /// Owners chosen in the list's search (search spec 6.9).
  public var tokens: [ListToken] = [] { didSet { if tokens != oldValue { arrange() } } }
  /// The list's search is open: the shell's field drives `query` and `tokens`.
  public private(set) var isSearching = false
  /// Albums that are being deleted or left: out of the list until the server has answered.
  public private(set) var leaving: Set<RemoteId> = []

  @ObservationIgnored private let ports: AlbumsPorts
  @ObservationIgnored private var state = AlbumsState.loading

  public init(_ ports: AlbumsPorts) {
    self.ports = ports
    let settings = ports.settings.value
    sort = AlbumSort(settings.albumSort, reverse: settings.albumSortReverse)
    isGrid = settings.albumGrid
  }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask {
        var opening = true
        for await now in self.ports.albums.albums() {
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
  private func set(_ state: AlbumsState, opening: Bool) {
    if opening, state == .loading, case .ready = self.state { return }
    self.state = state
    if case let .ready(albums) = state { all = albums }
    // Of another account, or not known to be there.
    if state == .loading { all = [] }
    arrange()
  }

  private func set(_ status: AlbumsStatus) {
    if self.status == status { return }
    self.status = status
    arrange()
  }

  private func set(_ settings: AppSettings) {
    let sort = AlbumSort(settings.albumSort, reverse: settings.albumSortReverse)
    if isGrid != settings.albumGrid { isGrid = settings.albumGrid }
    if self.sort != sort {
      self.sort = sort
      arrange()
    }
  }

  private func arrange() {
    let here = all.filter { !leaving.contains($0.id) }
    // The list's search keeps the sort: what matches stays in its place (search spec 6.9).
    let next = searchAlbums(sortAlbums(filterAlbums(here, query: "", filter), sort), listQuery)
    if shown != next { shown = next }
    let now: AlbumsContent = switch state {
    case .loading: .loading
    case .failed: all.isEmpty ? .failed : .albums
    case .ready:
      if !next.isEmpty { .albums } else if !here.isEmpty { .empty(.noMatch) } else if status.hasSynced, !status.isSyncing { .empty(.none) } else {
        .empty(status.context.isOnline ? .arriving : .unreachable)
      }
    }
    if content != now { content = now }
  }

  // MARK: What the user does

  public func choose(_ mode: AlbumSortMode) {
    let next = sort.choosing(mode)
    ports.settings.change {
      $0.albumSort = next.mode
      $0.albumSortReverse = next.reverse
    }
    set(ports.settings.value)
  }

  public func showGrid(_ on: Bool) {
    ports.settings.change { $0.albumGrid = on }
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

  /// The owners "@" offers.
  public var people: [ListPerson] { albumOwners(all) }

  public func startSearch() { isSearching = true }

  /// ✕: nothing typed, no owner; the list is as before the search.
  public func endSearch() {
    isSearching = false
    listQuery = ListQuery()
  }

  /// Everything again, where nothing is left to see.
  public func clearSearch() {
    listQuery = ListQuery()
    filter = .all
  }

  public func refresh() async { await ports.refresh() }

  public func access(_ operation: AlbumOperation, _ album: Album) -> AlbumAccess { albumAccess(operation, album.role, status.context) }

  public var canCreate: AlbumAccess { status.context.readOnly ? .hidden : status.context.isOnline ? .allowed : .offline }

  /// Gone from the list at once, and back when the server refuses. Returns whether it did it.
  public func delete(_ album: Album) async -> Bool { await go(album, .delete(album.id)) }
  public func leave(_ album: Album) async -> Bool { await go(album, .leave(album.id)) }

  private func go(_ album: Album, _ change: AlbumChange) async -> Bool {
    leaving.insert(album.id)
    arrange()
    let result = await ports.albums.start(change).value
    if result.error == nil {
      // What was read before it went may still be on its way here.
      all.removeAll { $0.id == album.id }
    }
    leaving.remove(album.id)
    arrange()
    return result.error == nil
  }
}

extension AlbumSortMode {
  var label: StringKey {
    switch self {
    case .title: S.library_page_sort_title
    case .photoCount: S.library_page_sort_asset_count
    case .lastModified: S.library_page_sort_last_modified
    case .created: S.library_page_sort_created
    case .mostRecent: S.sort_recent
    case .oldest: S.sort_oldest
    }
  }
}

extension AlbumFilter {
  var label: StringKey {
    switch self {
    case .all: S.all
    case .sharedWithMe: S.shared_with_me
    case .mine: S.my_albums
    }
  }
}
