import CoreAPI
import CoreModel
import Foundation
import Synchronization

/// Looks ids up, and brings what the journal says about accepted bytes to what the server says by now.
struct Settler: Sendable {
  let facts: any BackupFacts
  let device: any DeviceCatalog
  let sync: any SyncStatusPort
  let journal: Journal
  let now: @Sendable () -> Int64
  let steps: Steps
  let log: @Sendable (String, (any Error)?) -> Void

  /// After this long, what no sync brought although the server has it means that the two disagree.
  static let unseen: Int64 = 3_600_000
  /// How many ids are asked about each time.
  private static let asks = 200
  /// At a day each, in the end.
  private static let giveUp = 30

  /// What the server has under each id, for these bytes: from sync where sync knows it, else asked.
  func resolve(_ session: Session, _ server: BackupServer, _ found: [(sha1: Data, id: RemoteId, isTrashed: Bool)]) async throws
    -> [Accepted]
  {
    let now = now(), syncedAt = sync.status.value.completedAt
    let synced = try await facts.assets(session, found.map(\.id))
    var out: [Accepted] = []
    for (asked, asset) in zip(found, synced) {
      let (relation, isTrashed) = if let asset {
        Self.relation(session, asked.sha1, asset.owner, asset.sha1, asset.isTrashed)
      } else {
        try await self.asked(session, server, asked.sha1, asked.id, asked.isTrashed)
      }
      out.append(Accepted(
          sha1: asked.sha1, id: asked.id, relation: relation, isTrashed: isTrashed, acceptedAt: now, syncedAt: syncedAt,
          absentAt: nil
      ))
    }
    return out
  }

  static func relation(_ session: Session, _ sha1: Data, _ owner: RemoteId?, _ has: Data?, _ isTrashed: Bool) -> (Relation, Bool)
  {
    guard owner == session.account.userId, let has else { return (.unknown, isTrashed) }
    return (has == sha1 ? .same : .other, isTrashed)
  }

  private func asked(
    _ session: Session, _ server: BackupServer, _ sha1: Data, _ id: RemoteId, _ isTrashed: Bool
  ) async throws -> (Relation, Bool) {
    await steps("asset: before")
    let answer = try await server.asset(id)
    await steps("asset: after")
    guard case let .found(owner, has, trashed, _) = answer else { return (.unknown, isTrashed) }
    return Self.relation(session, sha1, owner, has, trashed)
  }

  /// After a sync. What sync brought needs no entry any more. What two complete syncs in a row did not bring, the second of which
  /// began after the upload, is asked about: if the server does not have it, it is uploaded again. True when the server has
  /// something that no sync brought for long.
  func settle(_ session: Session, _ server: BackupServer) async throws -> Bool {
    let account = session.account
    // Before the rows are read: a sync that ends in between must not be taken for one that did not bring them.
    guard let completedAt = sync.status.value.completedAt else { return false }
    let entries = try await journal.accepted(account)
    if entries.isEmpty { return false }
    let copies = try await facts.copies(session, entries.map(\.sha1))
    let assets = try await facts.assets(session, entries.map(\.id))
    // One that ended between the two would make something else of these bytes' own asset.
    guard sync.status.value.completedAt == completedAt else { return false }
    var disagrees = false, asks = 0
    var settled: [Data] = [], missing: [Data] = [], back: [Data] = []
    for (i, entry) in entries.enumerated() {
      if copies[i].copy != .none {
        settled.append(entry.sha1)
      } else if let asset = assets[i], asset.owner == account.userId {
        if entry.relation != .other || entry.isTrashed != asset.isTrashed {
          try await journal.resolve(account, entry.sha1, .other, isTrashed: asset.isTrashed)
        }
        if entry.absentAt != nil { back.append(entry.sha1) }
      } else if entry.relation == .unknown, asks < Self.asks, try await look(session, server, entry, &asks) {
        continue
      } else if completedAt == entry.syncedAt || completedAt == entry.absentAt {
        continue
      } else if entry.absentAt == nil {
        missing.append(entry.sha1)
      } else if asks < Self.asks {
        asks += 1
        switch try await server.asset(entry.id) {
        case let .found(owner, has, trashed, _):
          let (relation, isTrashed) = Self.relation(session, entry.sha1, owner, has, trashed)
          try await journal.resolve(account, entry.sha1, relation, isTrashed: isTrashed)
          // The server leaves out what it is changing at that moment, as it does with a new photo for a while.
          if now() - entry.acceptedAt >= Self.unseen { disagrees = true }
          back.append(entry.sha1)
        case .unreadable: settled.append(entry.sha1)
        }
      }
    }
    if !settled.isEmpty { try await journal.settled(account, settled) }
    if !missing.isEmpty { try await journal.absent(account, missing, at: completedAt) }
    if !back.isEmpty { try await journal.absent(account, back, at: nil) }
    return disagrees
  }

  /// True when it could be looked at.
  private func look(_ session: Session, _ server: BackupServer, _ entry: Accepted, _ asks: inout Int) async throws -> Bool {
    asks += 1
    guard case let .found(owner, has, trashed, _) = try await server.asset(entry.id) else { return false }
    let (relation, isTrashed) = Self.relation(session, entry.sha1, owner, has, trashed)
    if relation == .unknown { return false }
    try await journal.resolve(session.account, entry.sha1, relation, isTrashed: isTrashed)
    return true
  }

  /// What is due of what was left to do. A failure is kept for later or given up; it never says anything about the upload.
  func followUp(_ session: Session, _ server: BackupServer) async throws {
    for todo in try await journal.followups(session.account)
    where Backoff.isDue(now(), failedAt: todo.failedAt, nextAt: todo.nextAt) {
      do {
        if try await follow(session, server, todo) { try await journal.followupDone(todo.row) }
      } catch let error as AppError {
        switch error {
        case .validation, .forbidden, .gone, .unsupported, .bug:
          log("given up: a follow-up", error)
          try await journal.followupDone(todo.row)
        default:
          if todo.tries + 1 >= Self.giveUp {
            try await journal.followupDone(todo.row)
          } else {
            try await journal.followupFailed(todo.row, now: now(), nextAt: now() + Backoff.wait(todo.tries + 1))
          }
          // Nobody answers the next one either.
          return
        }
      }
    }
  }

  /// True when nothing is left of it.
  private func follow(_ session: Session, _ server: BackupServer, _ todo: PendingFollowup) async throws -> Bool {
    switch todo.what {
    case let .remember(key):
      try await device.rememberUploaded(key, sha1: todo.sha1)
    case let .stack(previous):
      switch try await stackedOn(session, todo, previous) {
      case .notKnownYet: return false
      case .nothing: return true
      case let .asset(below):
        await steps("stack: before")
        try await server.stack(todo.remote, on: below)
        await steps("stack: after")
      }
    }
    return true
  }

  private enum Below { case asset(RemoteId), nothing, notKnownYet }

  /// What the new photo goes on top of. An asset is never stacked with itself (immich-31851), nor one the server keeps for other
  /// bytes, nor one in the trash or the locked folder.
  private func stackedOn(_ session: Session, _ todo: PendingFollowup, _ previous: Data) async throws -> Below {
    guard let completedAt = sync.status.value.completedAt else { return .notKnownYet }
    let copies = try await facts.copies(session, [todo.sha1, previous])
    let known = try await journal.accepted(session.account, [todo.sha1, previous])
    // What was read while a sync began anew, or ended, is nothing to give up for.
    guard sync.status.value.completedAt == completedAt else { return .notKnownYet }
    let mine = copies[0], before = copies[1]
    if mine.id != todo.remote {
      switch known[0]?.relation {
      case .same: break
      case .unknown: return .notKnownYet
      case .other, nil: return .nothing
      }
    }
    var id = before.copy == .untrashed ? before.id : nil
    if before.id == nil, let accepted = known[1], accepted.relation == .same, !accepted.isTrashed { id = accepted.id }
    guard let id, id != todo.remote else { return .nothing }
    return .asset(id)
  }
}
