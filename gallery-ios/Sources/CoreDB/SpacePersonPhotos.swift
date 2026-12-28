import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// The photos of a space somebody of it is on, by the rules of the server's `getPersonAssetIds`: in the space as its timeline has
/// them, its archive too, once each however many faces they have in a photo, whoever owns it. Not one per stack, as the count in
/// the header is not either. A space's own tiles carry no badge.
public struct SpacePersonTimeline: DatabaseTimeline {
  private let person: RemoteId
  private let space: RemoteId

  public init(person: RemoteId, space: RemoteId) {
    self.person = person
    self.space = space
  }

  public var statements: [String] { [Self.photos] }

  public func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot { try read(sql, Self.photos, [person, space], version) }

  static let photos = """
    SELECT r.row_key, r.tile, \(isOnDevice)
    FROM remote_asset r
    WHERE r.id IN (
      SELECT f.asset_id FROM shared_space_person sp CROSS JOIN shared_space_person_face l ON l.person_id = sp.id
      CROSS JOIN asset_face f ON f.id = l.asset_face_id
      WHERE sp.id = ?1 AND sp.space_id = ?2 AND f.is_visible = 1 AND f.deleted_at IS NULL
    )
    AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')
    AND \(isInSpace)
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}

/// Photos the server named, those of them that are here and may be shown.
struct NamedTimeline: DatabaseTimeline {
  private let named: String

  init(_ photos: [RemoteId]) { named = hexList(photos) }

  var statements: [String] { [Self.photos] }

  func snapshot(_ sql: Sql, version: Int64) throws -> IndexSnapshot { try read(sql, Self.photos, [named], version) }

  static let photos = """
    SELECT r.row_key, r.tile, \(isOnDevice)
    FROM remote_asset r
    WHERE r.id IN (SELECT unhex(value) FROM json_each(?1))
    AND r.deleted_at IS NULL AND r.visibility IN ('timeline', 'archive')
    ORDER BY r.group_day DESC, r.created_at DESC, r.row_key DESC
    """
}

/// Their photos from the faces that were synced. Where the last stream did not bring the people of spaces in full (an older
/// server) the server says which they are, and is asked again by itself while it cannot be.
final class SpacePersonSource: TimelineSource {
  let scope = TimelineScope.main(.both)
  private let timelines: DatabaseTimelines
  private let person: RemoteId
  private let space: RemoteId
  private let ask: @Sendable () async throws -> [RemoteId]
  private let state = Mutex(State())

  private struct State {
    var kept: (account: AccountKey?, isSynced: Bool, source: any TimelineSource)?
    var retry: AsyncStream<Void>.Continuation?
  }

  init(_ timelines: DatabaseTimelines, _ person: RemoteId, _ space: RemoteId, ask: @escaping @Sendable () async throws -> [RemoteId]) {
    self.timelines = timelines
    self.person = person
    self.space = space
    self.ask = ask
  }

  func refresh() {
    let (source, retry) = state.withLock { ($0.kept?.source, $0.retry) }
    source?.refresh()
    retry?.yield()
  }

  func states() -> AsyncStream<TimelineState> {
    let (states, put) = AsyncStream.makeStream(of: TimelineState.self, bufferingPolicy: .bufferingNewest(1))
    let task = Task { [self] in
      await followAccounts(timelines.session) { [self] account in
        guard let source = await source(account, { put.yield($0) }) else { return }
        for await state in source.states() { put.yield(state) }
      }
      put.finish()
    }
    // Not in here, where whoever cancelled the reader holds a lock.
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return states
  }

  /// Nil when cancelled.
  private func source(_ account: AccountKey?, _ put: @Sendable (TimelineState) -> Void) async -> (any TimelineSource)? {
    let (retries, retry) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    state.withLock { $0.retry = retry }
    var isFirst = true
    while !Task.isCancelled {
      do {
        let isSynced = try await timelines.hasSpacePeople(account)
        if let kept = state.withLock({ $0.kept }), kept.account == account, kept.isSynced == isSynced { return kept.source }
        if isFirst { put(.loading) }
        isFirst = false
        let source: any TimelineSource
        if isSynced {
          source = timelines.open(scope) { [person, space] _ in SpacePersonTimeline(person: person, space: space) }
        } else {
          let named = NamedTimeline(try await ask())
          source = timelines.open(scope) { _ in named }
        }
        state.withLock { $0.kept = (account, isSynced, source) }
        return source
      } catch {
        if Task.isCancelled { return nil }
        timelines.onFailure(error)
        put(.failed)
        await withTaskGroup(of: Void.self) { [pace = timelines.pace] group in
          group.addTask { try? await pace.sleep(.seconds(5)) }
          group.addTask { for await _ in retries { return } }
          await group.next()
          group.cancelAll()
        }
      }
    }
    return nil
  }
}

extension DatabaseTimelines {
  /// The photos of somebody of a space, for their page. `ask` is the server's list of them, for where it is needed.
  public func spacePerson(_ person: RemoteId, in space: RemoteId, ask: @escaping @Sendable () async throws -> [RemoteId]) -> any TimelineSource {
    SpacePersonSource(self, person, space, ask: ask)
  }

  fileprivate func hasSpacePeople(_ account: AccountKey?) async throws -> Bool {
    guard let account else { return false }
    return try await db.read { try $0.long(spacePeopleSynced, account.userId) == 1 }
  }
}
