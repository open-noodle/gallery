import CoreAPI
import CoreModel
import Foundation

/// Photos only on this device, put into an album or a space (17, 18): asked for as the user's own uploads, so they go whether
/// backup is on or not and over the networks those may use, and put there by the follow-ups once the server has them, by
/// whichever run uploads them. All of it is in the journal, so it goes on after the app was started again.
extension BackupEngine: CollectionUploads {
  public func request(_ files: [DeviceKey], into target: CollectionTarget) async -> Set<DeviceKey> {
    guard let account = active?.account else { return [] }
    do {
      var found: [BackupItem] = []
      for key in files { if let item = try await parts.facts.find(key) { found.append(item) } }
      if found.isEmpty { return [] }
      _ = try await parts.journal.request(account, found.map { ($0.device, $0.name, $0.type) }, into: target)
      for item in found where board.tiles.value[item.row] == nil || board.tiles.value[item.row] == .failed {
        board.tile(item.row, .queued)
      }
      return Set(found.map(\.device))
    } catch {
      parts.log("uploads into an album or a space", error)
      return []
    }
  }

  public nonisolated func pending(into target: CollectionTarget) -> AsyncStream<[PendingUpload]> {
    AsyncStream(bufferingPolicy: .bufferingNewest(1)) { put in
      let task = Task { [self] in
        let (moved, move) = AsyncStream<Void>.makeStream(bufferingPolicy: .bufferingNewest(1))
        let journal = parts.journal.version, running = board.running, sessions = parts.sessions.state
        let watching = [
          Task { for await _ in journal.values() { move.yield() } },
          Task { for await _ in running.values() { move.yield() } },
          Task { for await _ in sessions.values() { move.yield() } },
        ]
        defer { for task in watching { task.cancel() } }
        var last: [PendingUpload]?
        for await _ in moved {
          guard let now = await pendingNow(target) else { continue }
          if now != last { put.yield(now) }
          last = now
        }
      }
      put.onTermination = { _ in task.cancel() }
    }
  }

  /// Those that are not refused, nor failed to upload.
  public func cancel(into target: CollectionTarget) async {
    await forget(target) { request, failed in !request.isRefused && !(request.remote == nil && failed.contains(request.device)) }
  }

  public func clearFailed(into target: CollectionTarget) async {
    await forget(target) { request, failed in request.isRefused || (request.remote == nil && failed.contains(request.device)) }
  }

  /// Nil when the journal cannot be read: what was shown stays.
  nonisolated func pendingNow(_ target: CollectionTarget) async -> [PendingUpload]? {
    guard let account = active?.account else { return [] }
    do {
      let requests = try await parts.journal.collection(account, into: target)
      if requests.isEmpty { return [] }
      let failed = Dictionary(try await parts.journal.manual(account).filter(\.isFailed).map { ($0.device, $0) }) { a, _ in a }
      let running = board.running.value
      return requests.map { request in
        if request.isRefused {
          return PendingUpload(request.device, name: request.name, fraction: 1, isFailed: true, reason: request.detail)
        }
        // On the server: it only waits to be put there.
        if request.remote != nil { return PendingUpload(request.device, name: request.name, fraction: 1) }
        if let asked = failed[request.device] {
          return PendingUpload(request.device, name: request.name, isFailed: true, reason: asked.detail)
        }
        let sending = running.first { $0.device == request.device && $0.step == .sending }
        let fraction = sending.flatMap { now in now.total.map { $0 > 0 ? min(1, Double(now.sent) / Double($0)) : 0 } } ?? 0
        return PendingUpload(request.device, name: request.name, fraction: fraction)
      }
    } catch {
      parts.log("uploads into an album or a space", error)
      return nil
    }
  }

  /// What `which` picks of `target` is not put there; the uploads of those that nothing else waits for are cancelled.
  private func forget(_ target: CollectionTarget, _ which: (CollectionRequest, Set<DeviceKey>) -> Bool) async {
    guard let account = active?.account else { return }
    do {
      let manual = try await parts.journal.manual(account)
      let failed = Set(manual.filter(\.isFailed).map(\.device))
      let gone = try await parts.journal.collection(account, into: target).filter { which($0, failed) }
      if gone.isEmpty { return }
      try await parts.journal.collectionDone(gone.map(\.id))
      let wanted = Set(try await parts.journal.collection(account).map(\.device)), devices = Set(gone.map(\.device))
      try await cancel(manual.filter { devices.contains($0.device) && !wanted.contains($0.device) }.map(\.id))
    } catch {
      parts.log("uploads into an album or a space", error)
    }
  }
}
