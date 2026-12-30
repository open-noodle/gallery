import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// Photos only the server knows to belong together, such as a tag's: those it named last at once, then what it names now, asked
/// each time a page begins to show them and at every `refresh`. The rows themselves are the synced ones, and follow them.
final class NamedSource: TimelineSource {
  let scope = TimelineScope.main(.both)
  private let timelines: DatabaseTimelines
  private let kept: @Sendable () async -> [RemoteId]?
  private let ask: @Sendable () async throws -> [RemoteId]
  private let retry = Mutex<AsyncStream<Void>.Continuation?>(nil)

  init(
    _ timelines: DatabaseTimelines, kept: @escaping @Sendable () async -> [RemoteId]?, ask: @escaping @Sendable () async throws -> [RemoteId]
  ) {
    self.timelines = timelines
    self.kept = kept
    self.ask = ask
  }

  func refresh() { _ = retry.withLock { $0?.yield() } }

  func states() -> AsyncStream<TimelineState> {
    let (states, put) = AsyncStream.makeStream(of: TimelineState.self, bufferingPolicy: .bufferingNewest(1))
    let task = Task { [self] in
      await followAccounts(timelines.session) { [self] account in
        if account != nil { await follow { put.yield($0) } }
      }
      put.finish()
    }
    put.onTermination = { _ in Task.detached { task.cancel() } }
    return states
  }

  private func follow(_ put: @escaping @Sendable (TimelineState) -> Void) async {
    let (retries, retry) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    self.retry.withLock { $0 = retry }
    let named = LiveValue<[RemoteId]?>(nil)
    await withTaskGroup(of: Void.self) { [timelines, scope, kept, ask] group in
      group.addTask {
        var showing: Task<Void, Never>?
        for await photos in named.values() {
          guard let photos else { continue }
          let isFirst = showing == nil
          showing?.cancel()
          await showing?.value
          let source = timelines.open(scope) { _ in NamedTimeline(photos) }
          showing = Task {
            for await state in source.states() {
              if Task.isCancelled { return }
              // What was shown stays until the next is read.
              if case .loading = state, !isFirst { continue }
              put(state)
            }
          }
        }
        showing?.cancel()
        await showing?.value
      }
      group.addTask {
        if let last = await kept() { named.set(last) } else { put(.loading) }
        while !Task.isCancelled {
          var wait: Duration?
          do {
            named.set(try await ask())
          } catch {
            if Task.isCancelled { return }
            timelines.onFailure(error)
            if named.value == nil {
              put(.failed)
              wait = .seconds(5)
            }
          }
          await withTaskGroup(of: Void.self) { [pace = timelines.pace, wait] waiting in
            if let wait { waiting.addTask { try? await pace.sleep(wait) } }
            waiting.addTask { for await _ in retries { return } }
            await waiting.next()
            waiting.cancelAll()
          }
        }
      }
      await group.next()
      group.cancelAll()
    }
  }
}

extension DatabaseTimelines {
  /// Photos the server names (`ask`), the last it named (`kept`) until then and while it cannot be asked.
  public func named(
    kept: @escaping @Sendable () async -> [RemoteId]?, ask: @escaping @Sendable () async throws -> [RemoteId]
  ) -> any TimelineSource {
    NamedSource(self, kept: kept, ask: ask)
  }

  /// The rows of these photos, those of them that are here and may be shown.
  public func rows(of assets: [RemoteId]) async throws -> [RemoteId: RowKey] {
    if assets.isEmpty { return [:] }
    let named = hexList(assets)
    return try await db.read { sql in
      let rows = try sql.query(
        """
        SELECT id, row_key FROM remote_asset WHERE id IN (SELECT unhex(value) FROM json_each(?1))
        AND deleted_at IS NULL AND visibility IN ('timeline', 'archive')
        """, named
      ) { ($0.id(0), RowKey(low: $0.long(1))) }
      return Dictionary(uniqueKeysWithValues: rows)
    }
  }
}
