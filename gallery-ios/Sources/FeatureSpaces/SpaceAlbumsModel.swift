import CoreAPI
import CoreModel
import Foundation
import GalleryStrings
import Observation

/// What a level of a space's albums shows.
public enum SpaceAlbumsShown: Hashable, Sendable {
  case loading, failed
  /// No album is linked at all; editors are offered a link.
  case spaceEmpty
  /// This folder has nothing in it; the rest of the space may.
  case folderEmpty
  case noMatch
  case level, hits
}

/// One level of a space's albums, at the top or in a folder: folders above albums, search across the whole tree, the
/// sort the user chose, and what editors change. Reads only while `run` does.
@MainActor @Observable
public final class SpaceAlbumsModel {
  public let space: RemoteId
  public let folder: RemoteId?
  public private(set) var spaceValue: Space?
  public private(set) var state = SpaceAlbumsState.loading
  public private(set) var status = SpacesStatus.unknown
  public var query = ""
  /// Albums and folders being changed: their controls wait meanwhile.
  public private(set) var busy: Set<RemoteId> = []
  /// Something of the whole level is being made.
  public private(set) var isBusy = false
  /// Its folder went, or the space: the page closes, at once or when it is in front again (`space_albums.page.dart`, U-11).
  public private(set) var isGone = false

  @ObservationIgnored let ports: SpacesPorts
  /// What the viewer turned over, shown at once and put back when the server refuses.
  private var shownNow: [RemoteId: Bool] = [:]
  private var hiddenNow: [RemoteId: Bool] = [:]
  @ObservationIgnored private var hasRead = false
  @ObservationIgnored private var hadSpace = false

  public init(_ space: RemoteId, folder: RemoteId? = nil, _ ports: SpacesPorts) {
    self.space = space
    self.folder = folder
    self.ports = ports
  }

  /// Until it is cancelled.
  public func run() async {
    guard let albums = ports.spaceAlbums else { return }
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.space(self.space) { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
      group.addTask { for await now in albums.albums(of: self.space) { await self.set(now) } }
    }
  }

  private func set(_ now: Space?) {
    if now != nil { hadSpace = true } else if hadSpace { isGone = true }
    if spaceValue != now { spaceValue = now }
  }

  private func set(_ now: SpacesStatus) { if status != now { status = now } }

  private func set(_ now: SpaceAlbumsState) {
    guard case let .ready(content) = now else {
      if state != now { state = now }
      return
    }
    // The first answer may come before the sync has brought this folder: only one that had a chance to say it is gone.
    if let folder, !content.folders.contains(where: { $0.id == folder }), hasRead { isGone = true }
    hasRead = true
    for album in content.albums where shownNow[album.id] == album.showsInSpace { shownNow[album.id] = nil }
    for album in content.albums where hiddenNow[album.id] == album.isHiddenFromMyTimeline { hiddenNow[album.id] = nil }
    if state != now { state = now }
  }

  public var content: SpaceAlbumsContent? { if case let .ready(content) = state { content } else { nil } }

  // MARK: Who may

  public var role: SpaceRole? { spaceValue?.role }

  public func access(_ operation: SpaceAlbumOperation, _ album: SpaceAlbum? = nil) -> AlbumAccess {
    spaceAlbumAccess(operation, role, album: album?.role, status.context)
  }

  // MARK: What shows

  public var sort: (mode: SpaceAlbumSortMode, reverse: Bool) {
    let settings = ports.settings.value
    return (settings.spaceAlbumSort, settings.spaceAlbumSortReverse)
  }

  public func setSort(_ mode: SpaceAlbumSortMode, reverse: Bool) {
    ports.settings.change {
      $0.spaceAlbumSort = mode
      $0.spaceAlbumSortReverse = reverse
    }
  }

  public func showsInSpace(_ album: SpaceAlbum) -> Bool { shownNow[album.id] ?? album.showsInSpace }

  public func isHiddenFromMyTimeline(_ album: SpaceAlbum) -> Bool { hiddenNow[album.id] ?? album.isHiddenFromMyTimeline }

  private var trimmed: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
  public var isSearching: Bool { !trimmed.isEmpty }

  /// Without folders on the server, every album is at the top, whatever an older sync left.
  private var folders: [SpaceAlbumFolder] { status.context.hasAlbumFolders ? content?.folders ?? [] : [] }

  private var tree: SpaceFolders {
    let albums = content?.albums ?? []
    return SpaceFolders(
      folders.map { SpaceFolder(id: "\($0.id)", name: $0.name, parent: $0.parent.map { "\($0)" }) },
      albums.map {
        FolderAlbum(
          id: "\($0.id)", name: $0.name, description: $0.description, folder: $0.folder.map { "\($0)" }, hasCover: $0.cover != nil,
          recency: Date(timeIntervalSince1970: Double($0.lastDay ?? $0.updatedAt) / 1000)
        )
      }
    )
  }

  private func sorted(_ albums: [SpaceAlbum]) -> [SpaceAlbum] {
    let byId = Dictionary(albums.map { ("\($0.id)", $0) }) { a, _ in a }
    return filterAndSort(albums.map(\.item), query: "", mode: sort.mode, reverse: sort.reverse).compactMap { byId[$0.id] }
  }

  /// Folders by name whatever the sort, in its direction (`_sortFolders`).
  private func sorted(_ folders: [SpaceAlbumFolder]) -> [SpaceAlbumFolder] {
    let byName = folders.sorted {
      let order = utf16Order($0.name.lowercased(), $1.name.lowercased())
      return order != 0 ? order < 0 : utf16Order("\($0.id)", "\($1.id)") < 0
    }
    return sort.reverse ? byName.reversed() : byName
  }

  /// This level: its folders, then its albums.
  public var level: (folders: [SpaceAlbumFolder], albums: [SpaceAlbum]) {
    guard let content else { return ([], []) }
    let at = tree.contents(of: folder.map { "\($0)" })
    let folderIds = Set(at.folders.map(\.id)), albumIds = Set(at.albums.map(\.id))
    return (sorted(folders.filter { folderIds.contains("\($0.id)") }), sorted(content.albums.filter { albumIds.contains("\($0.id)") }))
  }

  /// Every album of the space whose name or description matches, with the folders it is in, in the chosen order (U-09).
  public var hits: [(album: SpaceAlbum, path: [String])] {
    guard let content, isSearching else { return [] }
    let found = tree.search(query)
    let paths = Dictionary(found.map { ($0.album.id, $0.path) }) { a, _ in a }
    return sorted(content.albums.filter { paths["\($0.id)"] != nil }).map { ($0, paths["\($0.id)"] ?? []) }
  }

  public var shown: SpaceAlbumsShown {
    switch state {
    case .loading: return .loading
    case .failed: return .failed
    case let .ready(content):
      if isSearching { return content.albums.isEmpty ? .spaceEmpty : hits.isEmpty ? .noMatch : .hits }
      let level = level
      if level.folders.isEmpty, level.albums.isEmpty { return folder == nil ? .spaceEmpty : .folderEmpty }
      return .level
    }
  }

  /// How many a folder holds at any depth, and the newest covers of those (`buildFolderSummaries`).
  public var summaries: [RemoteId: (count: Int, covers: [SpaceAlbum])] {
    guard let content else { return [:] }
    let byId = Dictionary(content.albums.map { ("\($0.id)", $0) }) { a, _ in a }
    var out: [RemoteId: (count: Int, covers: [SpaceAlbum])] = [:]
    for (id, summary) in tree.summaries() {
      guard let folder = RemoteId(id) else { continue }
      out[folder] = (summary.albumCount, summary.previews.compactMap { byId[$0.id] })
    }
    return out
  }

  /// "3 albums", or "2 of 9 · matches "x"".
  public func countLine(_ tr: Strings) -> String {
    let total = content?.albums.count ?? 0
    if !isSearching { return tr(S.space_albums_result_count, ["count": .number(level.albums.count)]) }
    return tr(S.space_albums_search_result_count, ["count": .number(hits.count), "total": .number(total), "query": .text(trimmed)])
  }

  /// The folder's name, or nil at the top and while it has not come.
  public var title: String? { folder.flatMap { id in content?.folders.first { $0.id == id }?.name } }

  /// Where a folder, or an album with nil, may be moved to: the top and every folder, by path, but not into itself or below.
  public func destinations(moving moved: RemoteId?) -> [(folder: SpaceAlbumFolder?, depth: Int)] {
    let tree = tree, all = folders
    var out: [(folder: SpaceAlbumFolder?, depth: Int)] = [(nil, 0)]
    func walk(_ parent: String?, _ depth: Int) {
      for found in tree.contents(of: parent).folders.sorted(by: { utf16Order($0.name.lowercased(), $1.name.lowercased()) < 0 }) {
        if let moved, found.id == "\(moved)" { continue }
        guard let folder = all.first(where: { "\($0.id)" == found.id }) else { continue }
        out.append((folder, depth + 1))
        walk(found.id, depth + 1)
      }
    }
    walk(nil, 0)
    return out
  }

  // MARK: What the user does. Nothing is asked of the server that the policy does not offer, and nothing claims success first.

  private func allowed(_ operation: SpaceAlbumOperation, _ album: SpaceAlbum? = nil) -> AppError? {
    switch access(operation, album) {
    case .allowed: nil
    case .offline: .offline
    case .hidden: .forbidden
    }
  }

  private func run(_ change: SpaceAlbumChange, on id: RemoteId?) async -> SpaceAlbumResult {
    guard let port = ports.spaceAlbums else { return SpaceAlbumResult(error: .unsupported) }
    if let id { busy.insert(id) } else { isBusy = true }
    defer { if let id { busy.remove(id) } else { isBusy = false } }
    return await port.start(change).value
  }

  /// Turned over at once, and back when the server refuses.
  public func toggleShown(_ album: SpaceAlbum) async -> AppError? {
    if let refused = allowed(.showInSpace, album) { return refused }
    let next = !showsInSpace(album)
    shownNow[album.id] = next
    let error = await run(.showInSpace(space, album: album.id, next), on: album.id).error
    if error != nil { shownNow[album.id] = nil }
    return error
  }

  /// In the viewer's own timeline only; the space's photos stay as they are.
  public func toggleMine(_ album: SpaceAlbum) async -> AppError? {
    if let refused = allowed(.showInMyTimeline, album) { return refused }
    let hide = !isHiddenFromMyTimeline(album)
    hiddenNow[album.id] = hide
    let error = await run(.showInMyTimeline(space, album: album.id, !hide), on: album.id).error
    if error != nil { hiddenNow[album.id] = nil }
    return error
  }

  public func unlink(_ album: SpaceAlbum) async -> AppError? {
    if let refused = allowed(.unlink, album) { return refused }
    return await run(.unlink(space, album: album.id), on: album.id).error
  }

  /// Into the folder this level is.
  public func createFolder(_ name: String) async -> SpaceAlbumResult {
    if let refused = allowed(.manageFolders) { return SpaceAlbumResult(error: refused) }
    guard let name = spaceFolderName(name) else { return SpaceAlbumResult(error: .validation(nil)) }
    return await run(.createFolder(space, name: name, parent: folder), on: nil)
  }

  public func renameFolder(_ folder: SpaceAlbumFolder, to name: String) async -> SpaceAlbumResult {
    if let refused = allowed(.manageFolders) { return SpaceAlbumResult(error: refused) }
    guard let name = spaceFolderName(name) else { return SpaceAlbumResult(error: .validation(nil)) }
    return await run(.renameFolder(space, folder: folder.id, name: name), on: folder.id)
  }

  public func moveFolder(_ folder: SpaceAlbumFolder, to parent: RemoteId?) async -> SpaceAlbumResult {
    if let refused = allowed(.manageFolders) { return SpaceAlbumResult(error: refused) }
    return await run(.moveFolder(space, folder: folder.id, parent: parent), on: folder.id)
  }

  public func deleteFolder(_ folder: SpaceAlbumFolder) async -> SpaceAlbumResult {
    if let refused = allowed(.manageFolders) { return SpaceAlbumResult(error: refused) }
    return await run(.deleteFolder(space, folder: folder.id), on: folder.id)
  }

  public func moveAlbum(_ album: SpaceAlbum, to folder: RemoteId?) async -> SpaceAlbumResult {
    if let refused = allowed(.moveAlbum, album) { return SpaceAlbumResult(error: refused) }
    return await run(.moveAlbum(space, album: album.id, folder: folder), on: album.id)
  }

  /// A new album of the viewer's, linked into this level.
  public func createAlbum(_ name: String) async -> SpaceAlbumResult {
    if let refused = allowed(.createAlbum) { return SpaceAlbumResult(error: refused) }
    let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
    if name.isEmpty { return SpaceAlbumResult(error: .validation(nil)) }
    return await run(.createAlbum(space, name: name, folder: folder), on: nil)
  }

  /// Into this level.
  public func link(_ albums: [RemoteId]) async -> SpaceAlbumResult {
    if let refused = allowed(.link) { return SpaceAlbumResult(error: refused) }
    if albums.isEmpty { return SpaceAlbumResult() }
    return await run(.link(space, albums: albums, folder: folder), on: nil)
  }
}

/// What is said after a change of the albums of a space, and whether it went (`space_albums.page.dart`, `space_album_detail.page.dart`).
/// Nil says nothing: the change shows by itself.
public enum SpaceAlbumWords {
  public enum Act: Sendable { case createFolder, renameFolder, moveFolder, deleteFolder, moveAlbum, createAlbum, link, unlink, toggle }

  public static func key(_ act: Act, _ result: SpaceAlbumResult, shown: Bool = true) -> StringKey? {
    guard let error = result.error else {
      return switch act {
      case .unlink: S.space_album_unlinked_success
      case .toggle: shown ? S.space_album_timeline_shown : S.space_album_timeline_hidden
      case .link: S.space_album_linked_success
      default: nil
      }
    }
    if case .offline = error { return S.sharing_changes_need_server }
    if let problem = result.problem {
      switch problem {
      case .tooDeep: return S.space_album_folder_depth_exceeded
      case .tooMany: return S.space_album_folder_limit_reached
      case .nameTaken: return S.space_album_folder_name_taken
      }
    }
    return switch act {
    case .createFolder: S.space_album_folder_error_create
    case .renameFolder: S.space_album_folder_error_rename
    case .deleteFolder: S.space_album_folder_error_delete
    case .moveFolder, .moveAlbum: S.space_album_folder_error_move
    // The album is there though the link failed: saying it was not made would invite a second one.
    case .createAlbum: result.wasMade ? S.space_album_error_link_after_create : S.space_album_error_create
    case .link: S.spaces_linked_albums_error_link
    case .unlink: S.spaces_linked_albums_error_unlink
    case .toggle: S.space_album_timeline_update_failed
    }
  }
}

/// A page that must close because what it shows went: at once when it is in front, or when it is in front again, so that a page
/// under others never stays on a folder that is gone (U-11).
struct CloseWhenGone {
  private var isInFront = false
  private var isPending = false

  /// Whether to close now.
  mutating func appeared() -> Bool {
    isInFront = true
    return isPending
  }

  mutating func disappeared() { isInFront = false }

  /// Whether to close now.
  mutating func gone() -> Bool {
    isPending = true
    return isInFront
  }
}

extension SpaceAlbumsModel {
  /// Another sort, in its own direction; the one chosen already turns around.
  public func choose(_ mode: SpaceAlbumSortMode) {
    let now = sort
    setSort(mode, reverse: mode == now.mode ? !now.reverse : false)
  }
}

extension SpaceAlbumSortMode {
  var title: StringKey {
    switch self {
    case .name: S.sort_title
    case .photoCount: S.sort_items
    case .recentlyUpdated: S.sort_modified
    case .dateCreated: S.sort_created
    case .mostRecentPhoto: S.sort_recent
    case .oldestPhoto: S.sort_oldest
    case .recentlyLinked: S.sort_recently_linked
    }
  }
}
