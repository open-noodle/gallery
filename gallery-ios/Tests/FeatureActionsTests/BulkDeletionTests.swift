import CoreAPI
import CoreModel
import Testing
@testable import FeatureActions

@MainActor struct BulkDeletionTests {
  private let first = RowKey(low: 1)
  private let second = RowKey(low: 2)

  private func photo(_ key: RowKey, synced: Bool = true) throws -> ViewerRow {
    let remote: RemoteId? = synced ? id(UInt64(key.low)) : nil
    let ref = try #require(AssetRef(row: key, remote: remote, device: DeviceKey("copy-\(key.low)")))
    var row = ViewerRow(ref: ref, createdAt: 0)
    if synced { row.owner = id(100) }
    return row
  }

  private func checkDeletion(_ rows: [ViewerRow]) throws {
    let photos = rows.sorted { $0.ref.row.low < $1.ref.row.low }.map { ActionPhoto($0, viewer: id(100)) }
    let plan = try #require(PlannedAction(.delete, photos, in: ActionPlace(.photos), trashEnabled: true, deletesDevicePhotos: true))
    #expect(plan.mutation == .trash([id(1), id(2)], copies: [DeviceKey("copy-1"), DeviceKey("copy-2")]))
  }

  @Test func expandingTheSelectionIncludesTheServerCopyThatArrivedAfterTheFirstTap() async throws {
    let library = World.Library()
    let facts = SelectionFacts(library)
    let local = try photo(first, synced: false)
    let other = try photo(second)
    library.state.withLock { $0.rows = [first: local, second: other] }
    facts.select([first])
    try await eventually { facts.known([first])?.first?.ref.device == local.ref.device }

    let merged = try photo(first)
    library.state.withLock { $0.rows[first] = merged }
    let keys: Set<RowKey> = [first, second]
    facts.select(keys)
    try await eventually { facts.isRead }
    try checkDeletion(await facts.all(keys))
  }

  @Test(.timeLimit(.minutes(1)), arguments: [true, false])
  func overlappingRefreshesKeepTheMergedSelectionRegardlessOfCompletionOrder(olderFirst: Bool) async throws {
    let library = DelayedLibrary()
    let facts = SelectionFacts(library)
    let keys: Set<RowKey> = [first, second]
    let local = try photo(first, synced: false)
    let other = try photo(second)
    library.base.state.withLock { $0.rows = [first: local, second: other] }
    facts.select(keys)
    try await eventually { facts.isRead }
    await library.delayReads()
    let stale = Task { await facts.reread() }
    var started = library.started.stream.makeAsyncIterator()
    _ = await started.next()

    let merged = try photo(first)
    library.base.state.withLock { $0.rows[first] = merged }
    let current = Task { await facts.reread() }
    _ = await started.next()
    let reads = [stale, current]
    for index in olderFirst ? [0, 1] : [1, 0] {
      await library.release(index)
      await reads[index].value
    }
    try checkDeletion(#require(facts.known(keys)))
  }
}

private actor DelayedLibrary: SelectionLibrary {
  let base = World.Library()
  let started = AsyncStream.makeStream(of: Void.self)
  private var delay = false
  private var pending: [CheckedContinuation<Void, Never>] = []

  func delayReads() { delay = true }

  func rows(of keys: [RowKey]) async throws -> [ViewerRow] {
    let rows = try await base.rows(of: keys)
    if delay {
      await withCheckedContinuation { continuation in
        pending.append(continuation)
        started.continuation.yield()
      }
    }
    return rows
  }

  func release(_ index: Int) { pending[index].resume() }

  nonisolated func rowChanges() -> AsyncThrowingStream<Void, Error> { base.rowChanges() }
}
