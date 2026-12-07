import CoreAPI
import CoreDB
import CoreModel
import Foundation
import Synchronization

enum SyncResult: Equatable, Sendable {
  /// A whole stream. `held` are types whose lines could not be read; the server keeps them for a version that can.
  case complete(held: Set<String>)
  /// The server ended the stream without `SyncCompleteV1`: nothing is known to be missing, so nothing was removed.
  case incomplete
}

/// Where a test may stop the process.
struct Faults: Sendable {
  /// Between two steps.
  var at: @Sendable (String) async throws -> Void = { _ in }
  /// Inside a write, before it is committed.
  var inside: @Sendable (String) throws -> Void = { _ in }
}

/// The server asked for a second reset in one sync.
struct ResetLoop: Error {}

/// One sync of one session: write, then acknowledge, in the order of the stream (Android 4.4). One at a time: a cancelled one
/// has written its last before the next begins, or it could put older rows over newer ones.
final class SyncEngine: Sendable {
  private let db: CoreDatabase
  private let now: @Sendable () -> Int64
  private let zone: @Sendable () -> TimeZone
  private let log: SyncLog
  private let faults: Faults
  private let onProgress: @Sendable (SyncEntity, Int) -> Void
  private let steps: Int
  /// Something may have lost its last path since the last prune; after a start nobody knows.
  private let pruneDue = Atomic(true)
  private let running = SyncLock()

  init(
    _ db: CoreDatabase, now: @escaping @Sendable () -> Int64, zone: @escaping @Sendable () -> TimeZone, steps: Int = 2_000,
    faults: Faults = Faults(), onProgress: @escaping @Sendable (SyncEntity, Int) -> Void = { _, _ in }, log: @escaping SyncLog
  ) {
    self.db = db
    self.now = now
    self.zone = zone
    self.steps = steps
    self.faults = faults
    self.onProgress = onProgress
    self.log = log
  }

  /// Rows were written by other means than a stream.
  func rowsChanged() { pruneDue.store(true, ordering: .sequentiallyConsistent) }

  func viewer(_ session: Session) -> Viewer { Viewer(id: session.account.userId, now: now(), zone: zone()) }

  /// Everything again, with what is here staying visible meanwhile.
  func forget(_ session: Session) async throws {
    try await running.withLock {
      try await db.write {
        try $0.startSession(session)
        try $0.beginReset()
      }
    }
  }

  func sync(_ session: Session, _ server: SyncServer, _ facts: SyncServerFacts) async throws -> SyncResult {
    try await running.withLock {
      let types = requestTypes(facts)
      try await db.write { try $0.startSession(session) }
      let now = now()
      if try await db.read({ try $0.mayHaveMissedDeletions(now: now) }) { try await db.write { try $0.beginReset() } }
      try await faults.at("started")
      // A reset ends the stream that asks for it; the next one starts over.
      for _ in 1...2 {
        switch try await stream(session, server, types) {
        case .ended: return .incomplete
        case let .complete(held): return .complete(held: held)
        case .reset: continue
        }
      }
      throw AppError.bug(ResetLoop())
    }
  }

  private enum End {
    case ended
    case reset
    case complete(Set<String>)
  }

  private func stream(_ session: Session, _ server: SyncServer, _ types: [SyncRequest]) async throws -> End {
    // Nothing received: the server's checkpoints, if it has any for this session, are of rows that are not here.
    let reset = try await db.read { try !$0.hasReceived() }
    // Before it is asked: what the user changes from here on may be newer than what the stream says.
    try await db.write { try $0.beginStream() }
    let runs = try await server.stream(types, reset: reset)
    defer { runs.cancel() }
    var end = End.ended
    var sent: [Run.Ack] = []
    while let run = try await runs.next() {
      switch run.entity {
      case .SyncResetV1:
        try await write(run, sent) { try $0.beginReset() }
        end = .reset
      case .SyncCompleteV1:
        try await complete(session, run, sent, spacePeople: spacePeopleSynced(types, held: run.held))
        end = .complete(run.held)
      default:
        let viewer = viewer(session)
        try await write(run, sent) {
          try $0.write(run.changes, viewer)
          for ack in run.acks { try $0.noteAck(type: ack.type, ack: ack.ack) }
        }
        if run.entity != .SyncAckV1 { rowsChanged() }
      }
      sent = []
      onProgress(run.entity, run.changes.count)
      if run.acks.isEmpty { continue }
      try await server.ack(run.acks)
      if run.entity != .SyncResetV1 { sent = run.acks }
      try await faults.at("acked \(run.entity)")
    }
    return end
  }

  /// `sent` is what the server has been told since the last write.
  private func write(_ run: Run, _ sent: [Run.Ack], _ block: @escaping @Sendable (Transaction) throws -> Void) async throws {
    let (faults, entity) = (faults, run.entity)
    try await db.write { tx in
      try block(tx)
      for ack in sent { try tx.ackSent(type: ack.type, ack: ack.ack) }
      try faults.inside("writing \(entity)")
    }
    try await faults.at("written \(entity)")
  }

  private func complete(_ session: Session, _ run: Run, _ sent: [Run.Ack], spacePeople: Bool) async throws {
    let held = heldBack(run.held)
    let steps = steps
    while try await db.write({ try $0.sweep(limit: steps, keep: held.keep) }) > 0 { try await faults.at("swept") }
    // A type that could not be read may be a path to what would now be removed.
    if run.held.isEmpty, pruneDue.exchange(false, ordering: .sequentiallyConsistent) {
      do {
        try await prune(session)
      } catch {
        rowsChanged()
        throw error
      }
    }
    let now = now()
    try await write(run, sent) {
      try $0.completeSync(session, now: now, held: held, spacePeople: spacePeople)
      for ack in run.acks { try $0.noteAck(type: ack.type, ack: ack.ack) }
    }
  }

  private func prune(_ session: Session) async throws {
    let steps = steps
    var removed = 0
    while true {
      let now = try await db.write { try $0.prune(viewer: session.account.userId, limit: steps) }
      if now == 0 { break }
      removed += now
      try await faults.at("pruned")
    }
    if removed > 0 { log(.info, "\(removed) photos are out of reach") }
  }
}
