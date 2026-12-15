import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

public enum AlbumPageContent: Hashable, Sendable {
  case loading, photos, failed
  /// Nothing is in it.
  case empty
  /// It is not here: not arrived yet, or not the viewer's any more.
  case arriving, gone
}

/// Reads a timeline as indexes, made off the main thread. `isOther`: it is not the same list with other photos.
@MainActor
final class TimelineReader {
  enum State: Sendable { case loading, ready, failed }

  private(set) var index = TimelineIndex.empty
  private(set) var state = State.loading
  private let source: any TimelineSource

  init(_ source: any TimelineSource) { self.source = source }

  func retry() { source.refresh() }

  /// Until it is cancelled.
  func run(_ changed: @MainActor (_ isOther: Bool) -> Void) async {
    for await now in source.states() {
      switch now {
      case .loading:
        state = .loading
        let hadAny = index.size > 0
        // Somebody else's photos, if it was another account's.
        if hadAny { index = .empty }
        changed(hadAny)
      case .failed:
        state = .failed
        changed(false)
      case let .ready(snapshot):
        if state == .ready, snapshot === index.snapshot { continue }
        let old = index
        let next = await Task.detached(priority: .userInitiated) { TimelineIndex(snapshot, after: old) }.value
        if Task.isCancelled { return }
        state = .ready
        index = next
        changed(old.size == 0)
      }
    }
  }
}

/// One album's page: its details, its photos, what is on its way into it. Reads only while `run` does.
@MainActor @Observable
public final class AlbumPageModel: Identifiable {
  public let id: RemoteId
  public private(set) var details: AlbumDetails?
  public private(set) var content = AlbumPageContent.loading
  public private(set) var pending: [PendingUpload] = []
  public private(set) var status = AlbumsStatus.unknown
  /// Asked for and not answered: the same button does nothing meanwhile.
  public private(set) var isBusy = false
  public private(set) var count = 0

  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  public var index: TimelineIndex { reader.index }

  @ObservationIgnored let ports: AlbumsPorts
  @ObservationIgnored private let reader: TimelineReader
  @ObservationIgnored private var wasHere = false
  @ObservationIgnored private var hasRead = false
  /// Whether the list that is shown begins with its newest photo.
  @ObservationIgnored private var isNewestFirst: Bool?

  public init(_ id: RemoteId, _ ports: AlbumsPorts) {
    self.id = id
    self.ports = ports
    reader = TimelineReader(ports.timelines.open(.album(id)))
  }

  public var album: Album? { details?.album ?? known }
  /// The album as its list had it, for the cover to stand at once while the page's own reads are still to come.
  public var known: Album?
  /// The photos the cover counts: the list's number while the page's own are still loading, so that the cover shows at
  /// once and where it will stay.
  public var shownCount: Int { count > 0 || content != .loading ? count : album?.photos ?? 0 }
  public func access(_ operation: AlbumOperation) -> AlbumAccess { albumAccess(operation, album?.role, status.context) }

  /// Until it is cancelled.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.albums.album(self.id) { await self.set(now) } }
      group.addTask { await self.reader.run { self.read($0) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
      group.addTask { for await now in self.ports.uploads.pending(into: .album(self.id)) { await self.set(now) } }
    }
  }

  private func set(_ now: AlbumDetails?) {
    if now != nil { wasHere = true }
    if details != now { details = now }
    hasRead = true
    recount()
  }

  private func set(_ now: AlbumsStatus) {
    if status == now { return }
    status = now
    recount()
  }

  private func set(_ now: [PendingUpload]) { if pending != now { pending = now } }

  private func read(_ isOther: Bool) {
    let index = reader.index, n = index.size
    let direction = n > 0 && index.day(0) != index.day(n - 1) ? index.day(0) > index.day(n - 1) : nil
    // Turned around, nothing is where it was: it begins at its top again.
    let hasTurned = direction != nil && isNewestFirst != nil && direction != isNewestFirst
    isNewestFirst = direction ?? isNewestFirst
    count = n
    onIndex(index, isOther || hasTurned)
    recount()
  }

  public func retry() { reader.retry() }

  private func recount() {
    let now: AlbumPageContent
    if details == nil, hasRead {
      now = wasHere || status.hasSynced && !status.isSyncing ? .gone : .arriving
    } else if reader.index.size > 0 {
      now = .photos
    } else {
      now = switch reader.state {
      case .loading: .loading
      case .failed: .failed
      case .ready: .empty
      }
    }
    if content != now { content = now }
  }

  // MARK: What the user does. Each returns whether the server did it.

  public func edit(_ edit: AlbumEdit) async -> AppError? { await start(.edit(id, edit)) }

  public func turnAround() async -> AppError? {
    guard let now = album?.order else { return nil }
    return await start(.edit(id, AlbumEdit(order: now.other)))
  }

  /// Pinned, or no longer; the list reorders once the server has it (`remote_album.page.dart` `togglePinned`).
  public func togglePin() async -> AppError? {
    guard let album else { return nil }
    return await start(.edit(id, AlbumEdit(isPinned: !album.isPinned)))
  }

  public func delete() async -> AppError? { await start(.delete(id)) }
  public func leave() async -> AppError? { await start(.leave(id)) }

  private func start(_ change: AlbumChange) async -> AppError? {
    isBusy = true
    defer { isBusy = false }
    return await ports.albums.start(change).value.error
  }

  public func lockedRows() async -> Set<RowKey> { (try? await ports.albums.rows(of: id)) ?? [] }

  public func add(_ photos: [AssetRef]) async -> AddResult { await ports.albums.add(photos, to: id).value }

  /// Of what is selected, what the server has.
  public func remove(_ rows: [RowKey]) async -> RemoveResult {
    let assets = ((try? await ports.albums.refs(rows)) ?? []).compactMap(\.remote)
    return assets.isEmpty ? RemoveResult() : await ports.albums.remove(assets, from: id).value
  }

  public func remove(_ assets: [RemoteId]) async -> RemoveResult { await ports.albums.remove(assets, from: id).value }

  public func setCover(_ row: RowKey) async -> AppError? {
    guard let asset = (try? await ports.albums.refs([row]))?.first?.remote else { return .gone }
    return await setCover(asset: asset)
  }

  public func setCover(asset: RemoteId) async -> AppError? { await start(.edit(id, AlbumEdit(cover: asset))) }

  /// "Set as album cover" in the viewer over this page: for a photo the server has and that is not locked, to whoever may choose
  /// the cover (`album_action_test.dart`).
  public func coverOffer(_ photo: ViewerRow?) -> AlbumAccess {
    guard let photo, photo.ref.remote != nil, photo.visibility != .locked else { return .hidden }
    return access(.setCover)
  }

  public func cancelUploads() async { await ports.uploads.cancel(into: .album(id)) }
  public func clearFailedUploads() async { await ports.uploads.clearFailed(into: .album(id)) }
}

/// How far uploads into an album are (`pending_uploads_banner.widget.dart`).
public struct PendingSummary: Hashable, Sendable {
  public let count: Int
  public let failed: Int
  /// 0 until something was sent: then it is not known how far it is.
  public let fraction: Double

  /// Nil when nothing is on its way.
  public init?(_ pending: [PendingUpload]) {
    if pending.isEmpty { return nil }
    count = pending.count
    failed = pending.filter(\.isFailed).count
    fraction = pending.map { min(max($0.fraction, 0), 1) }.reduce(0, +) / Double(pending.count)
  }

  public var canCancel: Bool { count > failed }
}
