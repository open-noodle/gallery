import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// Asks the server in steps and writes what it confirmed: at once for the screen, and so that a sync already under way cannot
/// take it back (`Patches.swift`). Leaving a screen ends nothing. Nothing is kept for later: what the server could not be asked
/// failed.
public final class SyncedMutations: AssetMutations {
  private struct Running {
    let id: Int
    let mutation: Mutation
    let task: Task<MutationResult, Never>
  }

  private struct State {
    var next = 0
    var running: [Running] = []
  }

  private let sessions: any SessionPort
  private let connection: ServerConnection
  private let db: CoreDatabase
  private let capabilities: @Sendable () -> Capabilities
  private let device: any DeviceDeletion
  /// The server has more to say about it, such as what else a stack changed.
  private let onChanged: @Sendable () -> Void
  private let log: any AppLog
  private let now: @Sendable () -> Int64
  private let step: Int
  private let state = Mutex(State())

  public init(
    _ sessions: any SessionPort, _ connection: ServerConnection, _ db: CoreDatabase, log: any AppLog,
    device: any DeviceDeletion = NoDeviceDeletion(), capabilities: @escaping @Sendable () -> Capabilities,
    now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }, step: Int = 500,
    onChanged: @escaping @Sendable () -> Void = {}
  ) {
    self.sessions = sessions
    self.connection = connection
    self.db = db
    self.log = log
    self.device = device
    self.capabilities = capabilities
    self.now = now
    self.step = step
    self.onChanged = onChanged
  }

  public func start(_ mutation: Mutation) -> Task<MutationResult, Never> {
    // The session that asked, even if it is over by the time this runs.
    let session: Session? = if case let .active(session) = sessions.state.value { session } else { nil }
    return state.withLock { state in
      state.next += 1
      let id = state.next
      let before = state.running.filter { Self.overlap($0.mutation, mutation) }.map(\.task)
      let task = Task.detached { [self] in
        for task in before { _ = await task.value }
        let result = if let session { await perform(session, mutation) } else { Self.failed(mutation, .unauthorized) }
        self.state.withLock { $0.running.removeAll { $0.id == id } }
        return result
      }
      state.running.append(Running(id: id, mutation: mutation, task: task))
      return task
    }
  }

  private static func overlap(_ a: Mutation, _ b: Mutation) -> Bool {
    !Set(a.assets).isDisjoint(with: b.assets) || !Set(a.copies).isDisjoint(with: b.copies)
  }

  private static func failed(_ mutation: Mutation, _ error: AppError) -> MutationResult {
    MutationResult(failed: Dictionary(mutation.assets.map { ($0, error) }) { a, _ in a }, copiesKept: mutation.copies.count, error: error)
  }

  private func perform(_ session: Session, _ mutation: Mutation) async -> MutationResult {
    let server = MutationServer(
      transport: connection.transport(session), viewerFavorites: capabilities().contains(.viewerFavorites)
    )
    let run = Performing(session: session, server: server, sessions: sessions, db: db, now: now, step: step)
    let result = await perform(mutation, run)
    switch result.error {
    case nil: break
    case let .bug(cause): log.error("mutation", "\(mutation.name) failed", cause)
    case let error?: log.warning("mutation", "\(mutation.name): \(result.failed.count) of \(mutation.assets.count) failed, \(error)")
    }
    if !result.done.isEmpty { onChanged() }
    return result
  }

  private func perform(_ mutation: Mutation, _ run: Performing) async -> MutationResult {
    switch mutation {
    case let .favorite(ids, favorite):
      await run.steps(ids) { try await $0.setFavorites($1, favorite) } patch: { try $0.patchFavorites($1, favorite, at: $2) }
      return await run.result()
    case let .archive(ids):
      await visibility(ids, "archive", run)
      return await run.result { .unarchive($0) }
    case let .unarchive(ids):
      await visibility(ids, "timeline", run)
      return await run.result { .archive($0) }
    case let .unlock(ids):
      await visibility(ids, "timeline", run)
      return await run.result { .lock($0) }
    case let .lock(ids, copies):
      // Its bytes are on the server alone then, so it has to have them; locked, it does not say so any more.
      let checked = device.isAllowed && !copies.isEmpty ? await device.check(copies) : CheckedCopies()
      await visibility(ids, "locked", run)
      return await afterwards(await run.result(), copies) { device, _ in await device.remove(checked) }
    case let .trash(ids, copies):
      return await deviceFirst(copies, run) { run in
        await run.steps(ids) { try await $0.delete($1, forGood: false) } patch: { try $0.patchTrashed($1, at: $2) }
        return await run.result { .restore($0) }
      }
    case let .restore(ids):
      await run.steps(ids) { try await $0.restore($1) } patch: { try $0.patchRestored($1, at: $2) }
      return await run.result { .trash($0) }
    case let .deleteForGood(ids, copies):
      return await deviceFirst(copies, run) { run in
        await run.steps(ids) { try await $0.delete($1, forGood: true) } patch: { try $0.patchDeleted($1, at: $2) }
        return await run.result()
      }
    case let .stack(ids):
      await run.stack(ids)
      return await run.result()
    case let .unstack(ids, stacks):
      await run.whole(ids) { try await $0.unstack(stacks) } patch: { try $0.patchUnstacked(stacks, at: $1) }
      return await run.result()
    case let .setStackCover(id, stack):
      await run.whole([id]) { try await $0.setStackCover(id, stack: stack) } patch: { try $0.patchStackCover(stack, id, at: $1) }
      return await run.result()
    case let .removeCopies(copies): return await onDevice(copies) { await $0.remove(await $0.check($1)) }
    case let .deleteDevicePhotos(copies): return await onDevice(copies) { await $0.deleteEverywhere($1) }
    }
  }

  private func visibility(_ ids: [RemoteId], _ visibility: String, _ run: Performing) async {
    await run.steps(ids) { try await $0.setVisibility($1, visibility) } patch: { try $0.patchVisibility($1, visibility, at: $2) }
  }

  /// Deleting everywhere, to the trash or for good: the system's question about the copies on this device comes first,
  /// and who declines it declines the server's half too.
  private func deviceFirst(
    _ copies: [DeviceKey], _ run: Performing, server: (Performing) async -> MutationResult
  ) async -> MutationResult {
    var gone = CopyDeletion()
    if device.isAllowed, !copies.isEmpty {
      gone = await device.deleteEverywhere(copies)
      // Only a refusal stops the server's half: a copy that was already gone from Photos deleted nothing here.
      if gone.declined { return MutationResult(declined: true, copiesKept: copies.count) }
    }
    var result = await server(run)
    result.copiesDeleted = gone.deleted.count
    result.copiesKept = copies.count - gone.deleted.count
    return result
  }

  /// Copies on this device go last, and only when the server did all that was asked.
  private func afterwards(
    _ result: MutationResult, _ copies: [DeviceKey], _ delete: (any DeviceDeletion, [DeviceKey]) async -> CopyDeletion
  ) async -> MutationResult {
    var result = result
    let gone = device.isAllowed && !copies.isEmpty && result.error == nil ? await delete(device, copies).deleted.count : 0
    result.copiesDeleted = gone
    result.copiesKept = copies.count - gone
    return result
  }

  private func onDevice(
    _ copies: [DeviceKey], _ delete: (any DeviceDeletion, [DeviceKey]) async -> CopyDeletion
  ) async -> MutationResult {
    guard device.isAllowed else { return MutationResult(copiesKept: copies.count, error: .unsupported) }
    let gone = await delete(device, copies)
    return MutationResult(
      declined: gone.declined, copiesDeleted: gone.deleted.count, copiesKept: copies.count - gone.deleted.count
    )
  }
}

/// One mutation of one session.
private actor Performing {
  private let session: Session
  private let server: MutationServer
  private let sessions: any SessionPort
  private let db: CoreDatabase
  private let now: @Sendable () -> Int64
  private let step: Int
  private var done: [RemoteId] = []
  private var failed: [RemoteId: AppError] = [:]
  private var error: AppError?

  /// Every refused photo costs about this many more requests; a whole selection of them is not looked for one by one.
  private static let splits = 100

  init(
    session: Session, server: MutationServer, sessions: any SessionPort, db: CoreDatabase, now: @escaping @Sendable () -> Int64, step: Int
  ) {
    self.session = session
    self.server = server
    self.sessions = sessions
    self.db = db
    self.now = now
    self.step = step
  }

  func result(undo: ([RemoteId]) -> Mutation) -> MutationResult {
    MutationResult(done: done, failed: failed, undo: done.isEmpty ? nil : undo(done), error: error)
  }

  func result() -> MutationResult { MutationResult(done: done, failed: failed, error: error) }

  /// In steps, and of a step that is refused for the sake of one photo the rest. Stops when the server cannot be asked.
  func steps(
    _ ids: [RemoteId], ask: @escaping @Sendable (MutationServer, [RemoteId]) async throws -> Void,
    patch: @escaping @Sendable (Transaction, [RemoteId], Int64) throws -> Void
  ) async {
    var waiting = Array(Self.parts(Self.unique(ids), step).reversed())
    var budget = Self.splits
    while let part = waiting.popLast() {
      let (server, now) = (server, now)
      guard let error = await attempt({ try await ask(server, part) }, patch: { try patch($0, part, now()) }) else {
        done += part
        continue
      }
      if !MutationServer.mayBeAboutOne(error) {
        fail(part, error)
        for rest in waiting { fail(rest, error) }
        return
      }
      guard part.count > 1, budget > 0 else {
        fail(part, error)
        continue
      }
      budget -= 1
      waiting += Self.parts(part, (part.count + 1) / 2).reversed()
    }
  }

  /// In one request: it is done or it is not.
  func whole(
    _ ids: [RemoteId], ask: @escaping @Sendable (MutationServer) async throws -> Void,
    patch: @escaping @Sendable (Transaction, Int64) throws -> Void
  ) async {
    let (server, now) = (server, now)
    if let error = await attempt({ try await ask(server) }, patch: { try patch($0, now()) }) { fail(ids, error) } else { done += ids }
  }

  func stack(_ ids: [RemoteId]) async {
    let made = Mutex<MutationServer.Stacked?>(nil)
    let owner = session.account.userId
    await whole(ids) { server in
      let stacked = try await server.stack(ids)
      made.withLock { $0 = stacked }
    } patch: { tx, at in
      if let stack = made.withLock({ $0 }) { try tx.patchStacked(stack.id, owner: owner, cover: stack.cover, stack.members, at: at) }
    }
  }

  /// Nil when the server did it. Nothing is written of a session that has ended, nor into another account's tables.
  private func attempt(
    _ ask: @escaping @Sendable () async throws -> Void, patch: @escaping @Sendable (Transaction) throws -> Void
  ) async -> AppError? {
    do {
      let (db, account) = (db, session.account)
      let outcome = try await sessions.run(session, work: ask) { _ in
        try await db.write { if try $0.belongs(to: account) { try patch($0) } }
      }
      return outcome == .committed ? nil : .unauthorized
    } catch let error as AppError {
      return error
    } catch is CancellationError {
      return .unauthorized
    } catch {
      return .bug(error)
    }
  }

  private func fail(_ ids: [RemoteId], _ reason: AppError) {
    error = error ?? reason
    for id in ids { failed[id] = reason }
  }

  private static func unique(_ ids: [RemoteId]) -> [RemoteId] {
    var seen = Set<RemoteId>()
    return ids.filter { seen.insert($0).inserted }
  }

  private static func parts(_ ids: [RemoteId], _ size: Int) -> [[RemoteId]] {
    stride(from: 0, to: ids.count, by: size).map { Array(ids[$0..<min($0 + size, ids.count)]) }
  }
}
