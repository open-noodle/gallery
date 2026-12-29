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
  /// How often a stack the server refused is asked for again, over some days.
  private static let refusals = 10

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

  /// Photos that wait to go into albums, or into the stack of their burst, until there are this many, unless `everything`:
  /// one request then takes them all, as Flutter's background worker does every ten uploads.
  static let albumBatch = 10
  /// Photos in one request.
  static let albumStep = 500

  /// What is due of what was left to do. A failure is kept for later or given up; it never says anything about the upload.
  /// `everything`: also photos for albums and bursts, however few; at the start and the end of a run.
  func followUp(_ session: Session, _ server: BackupServer, everything: Bool = true) async throws {
    var albums: [PendingFollowup] = [], bursts: [PendingFollowup] = []
    for todo in try await journal.followups(session.account)
    where Backoff.isDue(now(), failedAt: todo.failedAt, nextAt: todo.nextAt) {
      if case .albums = todo.what {
        albums.append(todo)
        continue
      }
      if case .burst = todo.what {
        bursts.append(todo)
        continue
      }
      do {
        if try await follow(session, server, todo) { try await journal.followupDone(todo.row) }
      } catch let error as AppError {
        // Nobody answers the next one either.
        guard try await failed(todo, error) else { return }
      }
    }
    // After the edits: a cover that was edited is on top of its original by now.
    if !bursts.isEmpty, everything || bursts.count >= Self.albumBatch {
      guard try await group(session, server, bursts) else { return }
    }
    if !albums.isEmpty, everything || albums.count >= Self.albumBatch { try await fill(session, server, albums) }
    try await putInto(session, server)
  }

  /// Puts what was uploaded for an album or a space there: one request per target, at once, since the user waits for it.
  /// What the server refuses there is tried alone, then shown as refused; when nobody answers, all of it waits for later.
  private func putInto(_ session: Session, _ server: BackupServer) async throws {
    let now = now()
    let due = try await journal.collection(session.account).filter {
      $0.remote != nil && !$0.isRefused && Backoff.isDue(now, failedAt: $0.failedAt, nextAt: $0.nextAt)
    }
    if due.isEmpty { return }
    var put = false
    defer { if put { sync.request() } }
    // Written by a later version: nothing this one knows to do.
    try await journal.collectionDone(due.filter { $0.target == nil }.map(\.id))
    var targets: [CollectionTarget] = []
    var of: [CollectionTarget: [CollectionRequest]] = [:]
    for request in due {
      guard let target = request.target else { continue }
      if of[target] == nil { targets.append(target) }
      of[target, default: []].append(request)
    }
    for target in targets {
      let all = of[target] ?? []
      for start in stride(from: 0, to: all.count, by: Self.albumStep) {
        let part = Array(all[start..<min(start + Self.albumStep, all.count)])
        // One of them may be why the server refuses: then each goes on its own.
        for group in [part] + (part.count > 1 ? part.map { [$0] } : []) {
          do {
            try await add(group, into: target, server)
            put = true
            try await journal.collectionDone(group.map(\.id))
            if group.count == part.count { break }
          } catch let error as AppError where Self.isRefusal(error) {
            if group.count > 1 { continue }
            log("refused: into an album or a space", error)
            try await journal.collectionRefused(group.map(\.id), Self.words(error))
          } catch let error as AppError {
            // Nobody answers the next one either.
            log("into an album or a space", error)
            let asked = Set(due.map(\.id))
            let left = try await journal.collection(session.account).filter { asked.contains($0.id) && !$0.isRefused }
            try await journal.collectionFailed(left.map(\.id), now: now) { Backoff.wait($0) }
            return
          }
        }
      }
    }
  }

  private func add(_ requests: [CollectionRequest], into target: CollectionTarget, _ server: BackupServer) async throws {
    let ids = unique(requests.compactMap(\.remote))
    await steps("into: before")
    switch target {
    case let .album(album), let .spaceAlbum(_, album): try await server.add(ids, toAlbum: album)
    case let .space(space): try await server.add(ids, toSpace: space)
    }
    await steps("into: after")
  }

  /// The server's no, which asking again does not change.
  private static func isRefusal(_ error: AppError) -> Bool {
    switch error {
    case .validation, .forbidden, .gone, .unsupported: true
    default: false
    }
  }

  private static func words(_ error: AppError) -> String? {
    if case let .validation(text) = error { return text }
    return nil
  }

  /// Whether the next may be tried: false when nobody answers.
  private func failed(_ todo: PendingFollowup, _ error: AppError) async throws -> Bool {
    switch error {
    case .validation, .forbidden, .gone, .unsupported, .bug:
      log("given up: a follow-up", error)
      try await journal.followupDone(todo.row)
      return true
    default:
      try await later(todo, atMost: Self.giveUp)
      return false
    }
  }

  /// Kept for another try, or dropped after `most`.
  private func later(_ todo: PendingFollowup, atMost most: Int) async throws {
    if todo.tries + 1 >= most {
      try await journal.followupDone(todo.row)
    } else {
      try await journal.followupFailed(todo.row, now: now(), nextAt: now() + Backoff.wait(todo.tries + 1))
    }
  }

  /// Puts uploaded photos into the server albums of their device albums, as they are linked now: one request per album. Never
  /// takes anything out of an album. An album the server refuses is not the user's any more: its link goes, the album stays.
  private func fill(_ session: Session, _ server: BackupServer, _ todos: [PendingFollowup]) async throws {
    let account = session.account
    guard try await journal.settings(account).syncAlbums else {
      for todo in todos { try await journal.followupDone(todo.row) }
      return
    }
    let keys = todos.map { todo in if case let .albums(key) = todo.what { key } else { DeviceKey("") } }
    // Not known before a complete sync: they wait for one.
    guard let linked = try await facts.linkedAlbums(session, of: keys) else { return }
    let assets = try await facts.assets(session, todos.map(\.remote))
    var left: [Set<RemoteId>] = linked.map(Set.init)
    var into: [RemoteId: [Int]] = [:]
    for i in todos.indices {
      // Someone else's by now, or in the trash or the locked folder: no album shows it.
      if let asset = assets[i], asset.owner != account.userId || asset.isTrashed || asset.isLocked { left[i] = [] }
      for album in left[i] { into[album, default: []].append(i) }
    }
    var stopped: AppError?
    albums: for album in into.keys.sorted(by: { $0.description < $1.description }) {
      let all = into[album] ?? []
      for start in stride(from: 0, to: all.count, by: Self.albumStep) {
        let part = Array(all[start..<min(start + Self.albumStep, all.count)])
        do {
          await steps("album: before")
          try await server.add(unique(part.map { todos[$0].remote }), toAlbum: album)
          await steps("album: after")
        } catch let error as AppError {
          switch error {
          case .validation, .forbidden, .gone:
            log("an album that is not there any more: unlinked", error)
            try await facts.unlinkAlbum(session, album)
            for i in all { left[i].remove(album) }
            continue albums
          default:
            stopped = error
            break albums
          }
        }
        for i in part { left[i].remove(album) }
      }
    }
    for (i, todo) in todos.enumerated() {
      if left[i].isEmpty {
        try await journal.followupDone(todo.row)
      } else if let stopped {
        _ = try await failed(todo, stopped)
      }
    }
  }

  /// Makes the frames of each burst that the server has one stack, under the frame Photos shows: one request per burst. Only
  /// what was just uploaded asks for it, so a stack the user took apart stays so. False when nobody answers.
  private func group(_ session: Session, _ server: BackupServer, _ todos: [PendingFollowup]) async throws -> Bool {
    var left = todos
    while let todo = left.first {
      guard case let .burst(key) = todo.what else { return true }
      guard let frames = try await facts.burst(session, of: key) else {
        // Not scanned yet, or gone from the device: looked at again, not forever.
        left.removeFirst()
        try await later(todo, atMost: Self.giveUp)
        continue
      }
      let devices = Set(frames.map(\.device)).union([key])
      func isOfThisBurst(_ other: PendingFollowup) -> Bool {
        if case let .burst(device) = other.what { devices.contains(device) } else { false }
      }
      var here = left.filter(isOfThisBurst)
      left.removeAll(where: isOfThisBurst)
      // What the server took and nobody has looked at yet may be another asset, which is no frame of anything.
      let known = try await journal.accepted(session.account, here.map(\.sha1))
      here = zip(here, known).filter { $1?.relation != .unknown }.map(\.0)
      if here.isEmpty { continue }
      do {
        if let ids = try await stack(session, of: frames) {
          await steps("burst: before")
          try await server.stack(ids)
          await steps("burst: after")
        }
        for todo in here { try await journal.followupDone(todo.row) }
      } catch let error as AppError where Self.isRefusal(error) {
        // One frame may be why, deleted or locked there since the last sync: asked again once a sync has told, or the
        // others would never be one stack.
        log("refused: a stack", error)
        for todo in here { try await later(todo, atMost: Self.refusals) }
      } catch let error as AppError {
        var goesOn = true
        for todo in here where try await !failed(todo, error) { goesOn = false }
        guard goesOn else { return false }
      }
    }
    return true
  }

  /// The frames the server has, the cover first; nil when there is nothing to make one stack of. Not one in the trash or the
  /// locked folder, nor one the user put into a stack of something else. A cover that is in a stack already brings it along, under
  /// whatever cover the user chose for it.
  private func stack(_ session: Session, of frames: [BurstFrame]) async throws -> [RemoteId]? {
    let known = try await journal.accepted(session.account, frames.map { $0.sha1 ?? Data() })
    var there: [(id: RemoteId, frame: BurstFrame)] = []
    for (frame, accepted) in zip(frames, known) {
      if frame.copy.copy == .untrashed, let id = frame.copy.id {
        there.append((id, frame))
      } else if frame.copy.copy == .none, let accepted, accepted.relation == .same, !accepted.isTrashed {
        there.append((accepted.id, frame))
      }
    }
    let ids = Set(there.map(\.id))
    there.removeAll { !$0.frame.isCover && $0.frame.stackCover.map { !ids.contains($0) } ?? false }
    guard let first = there.first else { return nil }
    var top = first.id
    if first.frame.isCover, let chosen = first.frame.stackCover, chosen != top,
       let asset = try await facts.assets(session, [chosen])[0], asset.owner == session.account.userId, !asset.isTrashed, !asset.isLocked
    {
      top = chosen
    }
    let all = unique([top] + there.map(\.id))
    if all.count < 2 || there.allSatisfy({ $0.frame.stackCover == top }) { return nil }
    return all
  }

  private func unique(_ ids: [RemoteId]) -> [RemoteId] {
    var seen = Set<RemoteId>()
    return ids.filter { seen.insert($0).inserted }
  }

  /// True when nothing is left of it.
  private func follow(_ session: Session, _ server: BackupServer, _ todo: PendingFollowup) async throws -> Bool {
    switch todo.what {
    case let .remember(key):
      try await device.rememberUploaded(key, sha1: todo.sha1)
    case .albums, .burst: return false
    case let .stack(previous):
      switch try await stackedOn(session, todo, previous) {
      case .notKnownYet: return false
      case .nothing: return true
      case let .asset(below):
        await steps("stack: before")
        try await server.stack([todo.remote, below])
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
