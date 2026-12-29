import CoreAPI
import CoreModel
import Foundation

/// "Check every photo": asks the server about every selected photo, whatever is believed of it.
struct Verifier: Sendable {
  let session: Session
  let server: BackupServer
  let facts: any BackupFacts
  let sync: any SyncStatusPort
  let gates: Gates
  let journal: Journal
  let now: @Sendable () -> Int64
  let log: @Sendable (String, (any Error)?) -> Void

  private static let page = 500

  func verify(_ progress: @Sendable (Int) -> Void) async -> VerifyOutcome {
    do {
      var gate = try await gates.now()
      gate.hasServerTrouble = false
      gate.isQuotaFull = false
      if let reason = gate.reason(.manual) { return .notPossible(reason) }
      guard await sync.sync() else { return .notPossible(.checking) }
      return try await check(progress)
    } catch let error as AppError {
      log("verify", error)
      return switch error {
      case .unauthorized: .notPossible(.signedOut)
      case .offline: .notPossible(.offline)
      default: .notPossible(.serverUnreachable)
      }
    } catch {
      log("verify", error)
      return .notPossible(.checking)
    }
  }

  private func check(_ progress: @Sendable (Int) -> Void) async throws -> VerifyOutcome {
    if sync.status.value.holdsBackup { return .notPossible(.cannotReadServer) }
    var groups: [DeviceKey: VerifyGroup] = [:]
    var disagreed: [SelectedPhoto] = []
    var cursor: BackupCursor?
    while true {
      try Task.checkCancellation()
      let photos = try await facts.selected(session, after: cursor, limit: Self.page)
      for (photo, group) in zip(photos, try await self.groups(photos)) {
        groups[photo.item.device] = group
        if Self.disagree(group, photo.copy) { disagreed.append(photo) }
      }
      progress(groups.count)
      guard photos.count == Self.page, let last = photos.last else { break }
      cursor = BackupCursor(createdAt: last.item.version.createdAt, row: last.item.row.low)
    }
    var resynced = false
    if !disagreed.isEmpty { resynced = try await disagrees(disagreed, &groups) }
    if resynced {
      log("the server does not agree with what was synced", nil)
      _ = await sync.resync()
    }
    let byGroup = Dictionary(grouping: groups.keys) { groups[$0] ?? .missing }
    return .checked(VerifyResult(
      counts: byGroup.mapValues(\.count), photos: byGroup.filter { $0.key != .backedUp }, checkedAt: now(), resynced: resynced
    ))
  }

  /// Whether the server says something else of a photo than sync did.
  private static func disagree(_ group: VerifyGroup, _ copy: ServerCopy) -> Bool {
    switch group {
    case .backedUp, .backedUpOtherVideo: copy != .untrashed
    case .backedUpNotCheckable: copy != .locked
    case .inServerTrash: copy != .trashed
    case .keptAsDuplicate, .missing, .shared: copy != .none
    // Either: a Live Photo without its video is untrashed, what is kept instead of it in the trash is none.
    case .needsAttention: copy == .trashed || copy == .locked
    case .notHashed, .unreadable, .notSupported: false
    }
  }

  /// Once more, after another sync: something may just have been uploaded or deleted elsewhere.
  private func disagrees(_ photos: [SelectedPhoto], _ groups: inout [DeviceKey: VerifyGroup]) async throws -> Bool {
    guard await sync.sync() else { return true }
    var still = false
    for start in stride(from: 0, to: photos.count, by: Self.page) {
      let part = Array(photos[start..<min(start + Self.page, photos.count)])
      let copies = try await facts.copies(session, part.map { $0.item.sha1 ?? Data() })
      for ((photo, copy), answer) in zip(zip(part, copies), try await self.groups(part)) {
        var group = answer
        // Two assets may have the same bytes, one of them in an external library. The check tells of any of them.
        if Self.disagree(group, copy.copy), copy.copy == .untrashed, let id = copy.id,
           case let .found(_, sha1, isTrashed, _) = try await server.asset(id), !isTrashed, sha1 == photo.item.sha1 {
          group = .backedUp
        }
        groups[photo.item.device] = group
        if Self.disagree(group, copy.copy) { still = true }
      }
    }
    return still
  }

  private func groups(_ photos: [SelectedPhoto]) async throws -> [VerifyGroup] {
    let sha1s = photos.flatMap { photo in
      [photo.item.sha1, photo.item.isLivePhoto ? photo.item.pairedSha1 : nil].compactMap(\.self)
    }
    let answers = sha1s.isEmpty ? [] : try await server.check(sha1s)
    let bySha1 = Dictionary(zip(sha1s, answers)) { first, _ in first }
    var out: [VerifyGroup] = []
    for photo in photos {
      guard photo.hash == .hashed, let sha1 = photo.item.sha1 else {
        out.append(
          photo.copy != .none
            ? .notHashed : !photo.isSupported ? .notSupported : photo.hash == .unreadable ? .unreadable : .notHashed)
        continue
      }
      switch bySha1[sha1] ?? nil {
      case let .has(id, isTrashed):
        out.append(try await found(photo, sha1, id, isTrashed, video: photo.item.pairedSha1.flatMap { bySha1[$0] ?? nil }))
      case .wanted, .refused:
        out.append(!photo.isSupported ? .notSupported : photo.isShared ? .shared : .missing)
        // What the journal has of it is of a server that is no more.
        try await journal.settled(session.account, [sha1])
      case nil: out.append(.missing)
      }
    }
    return out
  }

  private func found(_ photo: SelectedPhoto, _ sha1: Data, _ id: RemoteId, _ isTrashed: Bool, video: CheckAnswer?) async throws
    -> VerifyGroup
  {
    let synced = try await facts.assets(session, [id]).first.flatMap(\.self).flatMap {
      $0.owner == session.account.userId ? $0 : nil
    }
    if let synced, synced.sha1 == sha1 {
      if isTrashed { return .inServerTrash }
      if synced.isLocked { return .backedUpNotCheckable }
      return withVideo(photo, synced.video, video)
    }
    switch try await server.asset(id) {
    // Locked: it is there and cannot be looked at.
    case .unreadable: return .backedUpNotCheckable
    case let .found(owner, has, trashed, attached):
      if owner != session.account.userId { return .missing }
      if has == sha1 { return trashed ? .inServerTrash : withVideo(photo, attached, video) }
      return trashed ? .needsAttention : .keptAsDuplicate
    }
  }

  private func withVideo(_ photo: SelectedPhoto, _ attached: RemoteId?, _ video: CheckAnswer?) -> VerifyGroup {
    guard photo.item.isLivePhoto else { return .backedUp }
    guard let attached else { return .needsAttention }
    if case let .has(id, isTrashed) = video { return id == attached && !isTrashed ? .backedUp : .backedUpOtherVideo }
    // Inherited: nobody has read the video here yet.
    return photo.item.pairedSha1 == nil ? .backedUp : .backedUpOtherVideo
  }
}
