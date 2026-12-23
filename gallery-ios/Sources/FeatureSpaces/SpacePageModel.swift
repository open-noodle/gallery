import CoreAPI
import CoreModel
import Foundation
import Observation
import UITimeline

public enum SpacePageContent: Hashable, Sendable {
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

/// One space's page: what it is, its photos, its albums, what is on its way into it. Reads only while `run` does.
@MainActor @Observable
public final class SpacePageModel: Identifiable {
  public let id: RemoteId
  public private(set) var space: Space?
  public private(set) var content = SpacePageContent.loading
  public private(set) var albums: [SpaceAlbumCard] = []
  public private(set) var pending: [PendingUpload] = []
  public private(set) var status = SpacesStatus.unknown
  /// Asked for and not answered: the same button does nothing meanwhile.
  public private(set) var isBusy = false
  public private(set) var count = 0
  /// The space as its list had it, for the cover to stand at once while the page's own reads are still to come.
  public var known: Space?
  /// What the cover shows: the page's own space, or the list's until it comes.
  public var shownSpace: Space? { space ?? known }
  /// The photos the cover counts: the list's number while the page's own are still loading, so that the cover shows at
  /// once and where it will stay.
  public var shownCount: Int { count > 0 || content != .loading ? count : shownSpace?.photos ?? 0 }
  /// What the viewer chose for their timeline, shown at once and put back when the server refuses.
  public private(set) var showsInTimeline: Bool?
  /// The viewer left it or deleted it here: its page closes without asking anything again.
  public private(set) var isLeft = false
  /// Whether the viewer hears about new photos here. Nil where the server has no Gallery notifications.
  public private(set) var bell: SpaceBell?

  @ObservationIgnored public var onIndex: (TimelineIndex, _ isOther: Bool) -> Void = { _, _ in }
  public var index: TimelineIndex { reader.index }

  @ObservationIgnored let ports: SpacesPorts
  @ObservationIgnored private let reader: TimelineReader
  @ObservationIgnored private var wasHere = false
  @ObservationIgnored private var hasRead = false
  @ObservationIgnored private var hasVisited = false

  public init(_ id: RemoteId, _ ports: SpacesPorts) {
    self.id = id
    self.ports = ports
    reader = TimelineReader(ports.timelines.open(.space(id)))
  }

  public func access(_ operation: SpaceOperation) -> AlbumAccess {
    spaceAccess(operation, space?.role, status.context, management: space?.management, hasPeople: space?.hasPeople ?? true)
  }

  /// Until it is cancelled. A visit reads what only the server knows anew, and says its news were seen.
  public func run() async {
    await withTaskGroup(of: Void.self) { group in
      group.addTask { for await now in self.ports.spaces.space(self.id) { await self.set(now) } }
      group.addTask { await self.reader.run { self.read($0) } }
      group.addTask { for await now in self.ports.status() { await self.set(now) } }
      group.addTask { for await now in self.ports.spaces.albums(of: self.id) { await self.set(now) } }
      group.addTask { for await now in self.ports.uploads.pending(into: .space(self.id)) { await self.set(now) } }
      group.addTask { await self.visit() }
      group.addTask { await self.ring() }
    }
  }

  /// While its page is up its notification goes, and none shows for it (`NoticeSettingsPort.looking`).
  private func ring() async {
    guard let notices = ports.notices, notices.isAvailable else { return }
    notices.looking(at: id)
    async let space = try? notices.space(id)
    async let kinds = try? notices.preferences()
    if let space = await space {
      let master = (await kinds)?.first { $0.kind == NoticeKind.spaceNewAssets.rawValue }
      bell = SpaceBell(isOn: space.isOn, mutedUntil: space.mutedUntil, isMasterOn: master?.isOn ?? true)
    }
    // Until the page goes.
    _ = try? await Task.sleep(for: .seconds(1_000_000_000))
    notices.looking(at: nil)
  }

  /// On or off; either way no longer muted. At once, and back when the server refuses.
  public func ring(_ isOn: Bool) async -> AppError? {
    guard let notices = ports.notices, let before = bell else { return nil }
    bell?.isOn = isOn
    bell?.mutedUntil = nil
    do {
      try await notices.setSpace(id, isOn: isOn, mutedUntil: nil)
      return nil
    } catch {
      bell = before
      return error as? AppError ?? .unreachable
    }
  }

  private func visit() async {
    if hasVisited { return }
    hasVisited = true
    _ = await ports.spaces.refresh(id)
    if space?.newPhotos ?? 0 > 0 { _ = await ports.spaces.start(.viewed(id)).value }
  }

  private func set(_ now: Space?) {
    if now != nil { wasHere = true }
    if space != now { space = now }
    hasRead = true
    recount()
  }

  private func set(_ now: SpacesStatus) {
    if status == now { return }
    status = now
    recount()
  }

  private func set(_ now: [SpaceAlbumCard]) { if albums != now { albums = now } }
  private func set(_ now: [PendingUpload]) { if pending != now { pending = now } }

  private func read(_ isOther: Bool) {
    count = reader.index.size
    onIndex(reader.index, isOther)
    recount()
  }

  public func retry() { reader.retry() }

  private func recount() {
    let now: SpacePageContent
    if isLeft {
      now = .gone
    } else if space == nil, hasRead {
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

  /// Its photos may only not have arrived yet.
  public var isFirstLoad: Bool { status.isFirstLoad && content != .photos }

  public var isShownInTimeline: Bool { showsInTimeline ?? space?.showsInTimeline ?? true }

  // MARK: What the user does. Each returns whether the server did it.

  public func edit(_ edit: SpaceEdit) async -> AppError? { await start(.edit(id, edit)) }

  /// Its page closes without asking for it again: the server would say it is not the viewer's (`space_members.page.dart`).
  public func delete() async -> AppError? { await leaving(.delete(id)) }
  public func leave() async -> AppError? { await leaving(.leave(id)) }

  private func leaving(_ change: SpaceChange) async -> AppError? {
    let error = await start(change)
    if error == nil {
      isLeft = true
      recount()
    }
    return error
  }

  /// Turned over at once, and back when the server refuses.
  public func toggleTimeline() async -> AppError? {
    let next = !isShownInTimeline
    showsInTimeline = next
    let error = await start(.showInTimeline(id, next))
    showsInTimeline = nil
    // What was synced says it from now on; until then the choice stays.
    if error == nil, space?.showsInTimeline != next { showsInTimeline = next }
    return error
  }

  private func start(_ change: SpaceChange) async -> AppError? {
    isBusy = true
    defer { isBusy = false }
    return await ports.spaces.start(change).value.error
  }

  /// What the server has of the row, as its cover.
  public func setCover(_ row: RowKey) async -> AppError? {
    guard let asset = (try? await ports.spaces.refs([row]))?.first?.remote else { return .gone }
    return await setCover(asset: asset)
  }

  public func setCover(asset: RemoteId) async -> AppError? { await start(.edit(id, SpaceEdit(cover: asset))) }

  /// "Set as space cover" in the viewer over this page: for a photo the server has and that is not locked, to its owners and
  /// editors (`shared-space.service.ts` `update`).
  public func coverOffer(_ photo: ViewerRow?) -> AlbumAccess {
    guard let photo, photo.ref.remote != nil, photo.visibility != .locked else { return .hidden }
    return access(.setCover)
  }

  public func lockedRows() async -> Set<RowKey> { (try? await ports.spaces.rows(of: id)) ?? [] }

  public func add(_ photos: [AssetRef]) async -> AddResult { await ports.spaces.add(photos, to: id).value }

  /// Of what is selected, what the server has.
  public func remove(_ rows: [RowKey]) async -> SpaceRemoval {
    let assets = ((try? await ports.spaces.refs(rows)) ?? []).compactMap(\.remote)
    return assets.isEmpty ? SpaceRemoval() : await ports.spaces.remove(assets, from: id).value
  }

  public func cancelUploads() async { await ports.uploads.cancel(into: .space(id)) }
  public func clearFailedUploads() async { await ports.uploads.clearFailed(into: .space(id)) }
}

/// Why photos cannot go into a space, if they cannot: their owners and whether they are locked, from what the timeline knows. A
/// photo the timeline does not give facts of is taken as locked, which is what it leaves out.
func pickProblem(_ photos: [AssetRef], _ ports: SpacesPorts) async -> SpacePickProblem? {
  let rows = photos.map(\.row)
  let facts = (try? await ports.timelines.facts(rows)) ?? [:]
  return spacePickProblem(photos.map { photo in
    guard let fact = facts[photo.row] else { return (owner: nil, isLocked: photo.remote != nil) }
    return (owner: fact.owner, isLocked: fact.isLocked)
  }, viewer: ports.viewer())
}

/// The viewer's notifications for one space: its bell on the space's page.
public struct SpaceBell: Hashable, Sendable {
  public var isOn: Bool
  /// Epoch milliseconds; muted only while it is ahead.
  public var mutedUntil: Int64?
  /// "New photos in a space" in Notifications: off, every space's bell is off limits.
  public var isMasterOn: Bool

  public func isMuted(at now: Int64) -> Bool { (mutedUntil ?? 0) > now }
  public func rings(at now: Int64) -> Bool { isMasterOn && isOn && !isMuted(at: now) }
}
