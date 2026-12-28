import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

/// One album of a space, reached from the space: its photos newest first, adding and removing them, whether it shows in the
/// space's photos, and unlinking it. Rights are the space's and the album's own, as the server has them. Reads only while `run` does.
@MainActor @Observable
public final class SpaceAlbumPageModel {
  public let space: RemoteId
  public let album: RemoteId
  public private(set) var spaceValue: Space?
  public private(set) var current: SpaceAlbum?
  public private(set) var status = SpacesStatus.unknown
  public private(set) var content = SpacePageContent.loading
  public private(set) var count = 0
  public private(set) var isBusy = false
  /// Shown at once and put back when the server refuses.
  public private(set) var showsNow: Bool?
  public private(set) var hiddenNow: Bool?
  /// Unlinked here, or gone from the space: the page closes.
  public private(set) var isGone = false

  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  public var index: TimelineIndex { reader.index }

  @ObservationIgnored let ports: SpacesPorts
  @ObservationIgnored private let reader: TimelineReader
  @ObservationIgnored private var hasRead = false

  public init(_ space: RemoteId, album: RemoteId, _ ports: SpacesPorts) {
    self.space = space
    self.album = album
    self.ports = ports
    reader = TimelineReader(ports.timelines.open(.spaceAlbum(space: space, album: album)))
  }

  public func run() async {
    guard let albums = ports.spaceAlbums else { return }
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.space(self.space) { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
      group.addTask { for await now in albums.albums(of: self.space) { await self.set(now) } }
      group.addTask { await self.reader.run { self.read($0) } }
    }
  }

  private func set(_ now: Space?) { if spaceValue != now { spaceValue = now } }
  private func set(_ now: SpacesStatus) { if status != now { status = now } }

  private func set(_ now: SpaceAlbumsState) {
    guard case let .ready(all) = now else { return }
    let found = all.albums.first { $0.id == album }
    // Not on the first answer, which may come before the sync brought it.
    if found == nil, hasRead || current != nil { isGone = true }
    hasRead = true
    if let found, showsNow == found.showsInSpace { showsNow = nil }
    if let found, hiddenNow == found.isHiddenFromMyTimeline { hiddenNow = nil }
    if current != found { current = found }
    recount()
  }

  private func read(_ isOther: Bool) {
    count = reader.index.size
    onIndex(reader.index, isOther)
    recount()
  }

  public func retry() { reader.retry() }

  private func recount() {
    let now: SpacePageContent = if isGone {
      .gone
    } else if reader.index.size > 0 {
      .photos
    } else {
      switch reader.state {
      case .loading: .loading
      case .failed: .failed
      case .ready: .empty
      }
    }
    if content != now { content = now }
  }

  public func access(_ operation: SpaceAlbumOperation) -> AlbumAccess {
    spaceAlbumAccess(operation, spaceValue?.role, album: current?.role, status.context)
  }

  public var showsInSpace: Bool { showsNow ?? current?.showsInSpace ?? true }
  public var isHiddenFromMyTimeline: Bool { hiddenNow ?? current?.isHiddenFromMyTimeline ?? false }

  private func allowed(_ operation: SpaceAlbumOperation) -> AppError? {
    switch access(operation) {
    case .allowed: nil
    case .offline: .offline
    case .hidden: .forbidden
    }
  }

  private func start(_ change: SpaceAlbumChange) async -> AppError? {
    guard let port = ports.spaceAlbums else { return .unsupported }
    isBusy = true
    defer { isBusy = false }
    return await port.start(change).value.error
  }

  // MARK: What the user does. Each returns what the server said.

  public func toggleShown() async -> AppError? {
    if let refused = allowed(.showInSpace) { return refused }
    let next = !showsInSpace
    showsNow = next
    let error = await start(.showInSpace(space, album: album, next))
    if error != nil { showsNow = nil }
    return error
  }

  /// In the viewer's own timeline only; the space's photos stay as they are.
  public func toggleMine() async -> AppError? {
    if let refused = allowed(.showInMyTimeline) { return refused }
    let hide = !isHiddenFromMyTimeline
    hiddenNow = hide
    let error = await start(.showInMyTimeline(space, album: album, !hide))
    if error != nil { hiddenNow = nil }
    return error
  }

  /// The page closes when the server has done it, and stays when it has not.
  public func unlink() async -> AppError? {
    if let refused = allowed(.unlink) { return refused }
    let error = await start(.unlink(space, album: album))
    if error == nil {
      isGone = true
      recount()
    }
    return error
  }

  public func lockedRows() async -> Set<RowKey> { (try? await ports.spaceAlbums?.rows(inAlbum: album)) ?? [] }

  public func add(_ photos: [AssetRef]) async -> AddResult {
    if let refused = allowed(.addPhotos) { return AddResult(left: photos, error: refused) }
    guard let port = ports.spaceAlbums, !photos.isEmpty else { return AddResult() }
    return await port.add(photos, to: album, in: space).value
  }

  /// Of what is selected, what the server has.
  public func remove(_ rows: [RowKey]) async -> RemoveResult {
    if let refused = allowed(.removePhotos) { return RemoveResult(error: refused) }
    guard let port = ports.spaceAlbums else { return RemoveResult(error: .unsupported) }
    let assets = ((try? await port.refs(rows)) ?? []).compactMap(\.remote)
    return assets.isEmpty ? RemoveResult() : await port.remove(assets, from: album).value
  }
}

/// The viewer's albums to link into a space, at one level of it (`space_link_album.page.dart`).
@MainActor @Observable
public final class LinkAlbumsModel {
  public let space: RemoteId
  public let folder: RemoteId?
  public private(set) var candidates: [Album]?
  public private(set) var failed = false
  public var query = ""
  public var chosen: [RemoteId] = []

  @ObservationIgnored let ports: SpacesPorts

  public init(_ space: RemoteId, folder: RemoteId?, _ ports: SpacesPorts) {
    self.space = space
    self.folder = folder
    self.ports = ports
  }

  public func load() async {
    do {
      candidates = try await ports.spaceAlbums?.linkable(into: space) ?? []
      failed = false
    } catch {
      failed = true
    }
  }

  public var shown: [Album] { linkableAlbums(candidates ?? [], linked: [], query: query.trimmingCharacters(in: .whitespacesAndNewlines)) }

  public func toggle(_ album: RemoteId) {
    if let at = chosen.firstIndex(of: album) { chosen.remove(at: at) } else { chosen.append(album) }
  }
}

/// The spaces an album can be linked to from its own page: those whose editors the viewer is among (`space_link_picker.widget.dart`).
@MainActor @Observable
public final class LinkToSpaceModel {
  public let album: RemoteId
  public private(set) var state = SpacesState.loading
  public private(set) var status = SpacesStatus.unknown
  public private(set) var isBusy = false

  @ObservationIgnored let ports: SpacesPorts

  public init(_ album: RemoteId, _ ports: SpacesPorts) {
    self.album = album
    self.ports = ports
  }

  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.spaces() { await self.set(now) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
    }
  }

  private func set(_ now: SpacesState) { if state != now { state = now } }
  private func set(_ now: SpacesStatus) { if status != now { status = now } }

  /// By name. An album that is only the viewer's to look at is never offered this; the album page decides that.
  public var spaces: [Space] {
    guard case let .ready(all) = state else { return [] }
    return all.filter { spaceAlbumAccess(.link, $0.role, status.context) != .hidden }.sorted {
      let order = utf16Order($0.name.lowercased(), $1.name.lowercased())
      return order != 0 ? order < 0 : utf16Order("\($0.id)", "\($1.id)") < 0
    }
  }

  public func link(to space: Space) async -> AppError? {
    switch spaceAlbumAccess(.link, space.role, status.context) {
    case .hidden: return .forbidden
    case .offline: return .offline
    case .allowed: break
    }
    guard let port = ports.spaceAlbums else { return .unsupported }
    isBusy = true
    defer { isBusy = false }
    return await port.start(.link(space.id, albums: [album])).value.error
  }
}
