import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// Every timeline of the database. After a 401 the account's choices still say which photos of the device show.
public final class DatabaseTimelines: TimelinePort {
  private let db: CoreDatabase
  private let session: LiveValue<SessionState>
  private let pace: Pace
  private let onFailure: @Sendable (any Error) -> Void
  public let hasTimelineSpace = LiveValue<Bool?>(nil)
  private let task = Mutex<Task<Void, Never>?>(nil)

  /// `onFailure` is for the log.
  public convenience init(_ db: CoreDatabase, session: LiveValue<SessionState>, onFailure: @escaping @Sendable (any Error) -> Void) {
    self.init(db, session: session, pace: Pace(), onFailure: onFailure)
  }

  init(
    _ db: CoreDatabase, session: LiveValue<SessionState>, pace: Pace, onFailure: @escaping @Sendable (any Error) -> Void = { _ in }
  ) {
    self.db = db
    self.session = session
    self.pace = pace
    self.onFailure = onFailure
    let spaces = hasTimelineSpace
    task.withLock { $0 = Task { await followAccounts(session) { await Self.followSpaces(db, $0, spaces, onFailure) } } }
  }

  deinit { task.withLock { $0?.cancel() } }

  public func open(_ scope: TimelineScope) -> any TimelineSource { Source(scope, db, session, pace, onFailure) }

  /// A list no scope names: a partner's photos, a city's, those of the map in sight (24, 27). It follows the session as every
  /// other does, so another account never sees it; `scope` only says what it stands beside.
  public func open(
    _ scope: TimelineScope, _ query: @escaping @Sendable (_ viewer: RemoteId) -> any DatabaseTimeline
  ) -> any TimelineSource {
    Source(scope, db, session, pace, onFailure, query: query)
  }

  public func facts(_ rows: [RowKey]) async throws -> [RowKey: PhotoFacts] {
    if rows.isEmpty { return [:] }
    return try await db.read { try $0.photoFacts(rows) }
  }

  public func factChanges() -> AsyncStream<Void> {
    let (changes, put) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let observed = db.observe(photoFactsStatements) { _ in }
    let task = Task { [onFailure] in
      var isFirst = true
      do {
        for try await _ in observed {
          if !isFirst { put.yield() }
          isFirst = false
        }
      } catch {
        if !Task.isCancelled { onFailure(error) }
      }
      put.finish()
    }
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return changes
  }

  public func row(of asset: RemoteId) async throws -> RowKey? {
    try await db.read {
      try $0.single("SELECT row_key FROM remote_asset WHERE id = ?1 AND visibility <> 'locked'", asset) { RowKey(low: $0.long(0)) }
    }
  }

  private static let spaceStatement =
    "SELECT EXISTS (SELECT 1 FROM shared_space_member WHERE user_id = ?1 AND show_in_timeline = 1)"

  private static func followSpaces(
    _ db: CoreDatabase, _ account: AccountKey?, _ spaces: LiveValue<Bool?>, _ onFailure: @Sendable (any Error) -> Void
  ) async {
    guard let account else { return spaces.set(false) }
    spaces.set(nil)
    do {
      for try await has in db.observe([spaceStatement], { try $0.single(spaceStatement, account.userId) { $0.bool(0) } ?? false }) {
        spaces.set(has)
      }
    } catch {
      if !Task.isCancelled { onFailure(error) }
    }
  }

  private final class Source: TimelineSource {
    let scope: TimelineScope
    private let db: CoreDatabase
    private let session: LiveValue<SessionState>
    private let pace: Pace
    private let onFailure: @Sendable (any Error) -> Void
    private let custom: (@Sendable (RemoteId) -> any DatabaseTimeline)?
    private let feed = Mutex<(account: AccountKey?, index: IndexFeed)?>(nil)

    init(
      _ scope: TimelineScope, _ db: CoreDatabase, _ session: LiveValue<SessionState>, _ pace: Pace,
      _ onFailure: @escaping @Sendable (any Error) -> Void, query: (@Sendable (RemoteId) -> any DatabaseTimeline)? = nil
    ) {
      self.scope = scope
      self.db = db
      self.session = session
      self.pace = pace
      self.onFailure = onFailure
      custom = query
    }

    func refresh() { feed.withLock { $0?.index }?.refresh() }

    func states() -> AsyncStream<TimelineState> {
      let (states, put) = AsyncStream.makeStream(of: TimelineState.self, bufferingPolicy: .bufferingNewest(1))
      let task = Task { [self] in
        await followAccounts(session) { [self] account in await read(account) { _ = put.yield($0) } }
        put.finish()
      }
      // Not in here, where whoever cancelled the reader holds a lock.
      put.onTermination = { _ in Task.detached { task.cancel() } }
      return states
    }

    private func read(_ account: AccountKey?, _ put: @Sendable (TimelineState) -> Void) async {
      let kept = feed.withLock { $0 }.flatMap { $0.account == account ? $0.index : nil }
      // Somebody else's photos are not shown a moment longer.
      if kept == nil { put(.loading) }
      let index = kept ?? IndexFeed(db, query(account), pace)
      feed.withLock { $0 = (account, index) }
      if let last = await index.last { put(.ready(last)) }
      while !Task.isCancelled {
        do {
          put(.ready(try await index.next()))
        } catch {
          if Task.isCancelled { return }
          onFailure(error)
          put(.failed)
          try? await pace.sleep(.seconds(5))
        }
      }
    }

    private func query(_ account: AccountKey?) -> any DatabaseTimeline {
      let viewer = account?.userId ?? MainTimeline.nobody
      if let custom { return custom(viewer) }
      return switch scope {
      case let .main(view): MainTimeline(account: account, view: view)
      case let .album(album): AlbumTimeline(viewer: viewer, album: album)
      case let .space(space): SpaceTimeline(space: space)
      case let .spaceAlbum(_, album): SpaceAlbumTimeline(viewer: viewer, album: album)
      case let .deviceAlbum(album): DeviceAlbumTimeline(viewer: account?.userId, album: album)
      }
    }
  }
}

/// Runs `body` for each account in turn. The one before has ended when the next begins.
func followAccounts(_ session: LiveValue<SessionState>, _ body: @escaping @Sendable (AccountKey?) async -> Void) async {
  var running: (account: AccountKey?, task: Task<Void, Never>)?
  for await state in session.values() {
    let account: AccountKey? = switch state {
    case let .active(session): session.account
    case let .expired(account): account
    case .signedOut: nil
    }
    if let before = running {
      if before.account == account { continue }
      before.task.cancel()
      await before.task.value
    }
    running = (account, Task { await body(account) })
  }
  running?.task.cancel()
  await running?.task.value
}
