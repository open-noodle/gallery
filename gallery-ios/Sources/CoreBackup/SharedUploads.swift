import CoreAPI
import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import ShareHandOver
import Synchronization

/// One photo or video shared into the app, as the upload page shows it.
public struct SharedUpload: Hashable, Sendable, Identifiable {
  public enum State: Hashable, Sendable {
    case waiting
    /// The system's background session has it (the share extension handed it over).
    case withTheSystem
    case sending(sent: Int64)
    case uploaded
    case failed(String?)
  }

  public let share: String
  public let item: ShareItem
  public var state: State
  public var id: String { "\(share)/\(item.file)" }
}

/// Takes over what the share extension handed over (31.1) and what was opened in the app (31.2): whatever the system's session
/// answered goes into the journal, and whatever it did not send is sent here, under the rules of a manual upload (8.5): any
/// network, never past a sign-out, an unapproved network, an unreachable server or a full account. The server is asked first
/// whether it has the bytes, and the bytes are hashed again while they go, so a hand-over that is taken up twice, or after the
/// process ended in the middle, is uploaded once.
public actor SharedUploads {
  public nonisolated let uploads = LiveValue<[SharedUpload]>([])
  /// Why what waits does not go now; nil while nothing stands in the way.
  public nonisolated let reason = LiveValue<BackupReason?>(nil)

  public nonisolated let inbox: ShareInbox
  private nonisolated let engine: BackupEngine
  /// The session of a hand-over the extension sent, by its id; nil where none is wanted.
  private nonisolated let sessionOf: @Sendable (String, @escaping @Sendable () -> Void) -> (any ShareSession)?
  private var senders: [String: any ShareSession] = [:]
  private var isRunning = false
  private var again = false

  public init(
    _ engine: BackupEngine, _ inbox: ShareInbox, sessionOf: @escaping @Sendable (String, @escaping @Sendable () -> Void) -> (any ShareSession)?
  ) {
    self.engine = engine
    self.inbox = inbox
    self.sessionOf = sessionOf
  }

  private var parts: BackupParts { engine.parts }

  /// Whatever waits, once; asked again while it runs, it runs again after.
  public func run() async {
    if isRunning {
      again = true
      return
    }
    isRunning = true
    defer { isRunning = false }
    repeat {
      again = false
      await pass()
    } while again && !Task.isCancelled
  }

  /// Everything of the account, also what the system still sends (sign-out). The server has ended the key already, or will
  /// refuse it once the grant is gone.
  public func clear() {
    for sender in senders.values { sender.cancel() }
    senders = [:]
    inbox.clear()
    uploads.set([])
    reason.set(nil)
  }

  /// What ended no longer shows.
  public func forgetEnded() {
    uploads.update { now in
      now.removeAll { upload in
        if case .failed = upload.state { return true }
        return upload.state == .uploaded
      }
    }
  }

  /// The system woke the app for a hand-over's session. `done` once its answers are written down and taken up.
  public func woken(_ share: String, _ done: @escaping @Sendable () -> Void) async {
    let finish: @Sendable () -> Void = { [weak self] in
      Task {
        await self?.run()
        done()
      }
    }
    if let sender = senders[share] {
      sender.woken(finish)
    } else if let sender = sessionOf(share, { [weak self] in Task { await self?.run() } }) {
      senders[share] = sender
      sender.woken(finish)
    } else {
      done()
    }
  }

  private func pass() async {
    guard case let .active(session) = parts.sessions.state.value else { return }
    inbox.sweep()
    let manifests = inbox.waiting(session.account)
    show(manifests)
    for manifest in manifests {
      do {
        guard try await take(manifest, session) else { return }
      } catch {
        parts.log("a shared file", error)
        return
      }
    }
    reason.set(nil)
  }

  /// False when nothing more may be sent now.
  private func take(_ manifest: ShareManifest, _ session: Session) async throws -> Bool {
    let running = manifest.isSent ? await sender(manifest.id)?.running() ?? [] : []
    var isOver = true
    // A Live Photo's video goes first, so the server pairs its photo when it comes.
    for item in manifest.items.sorted(by: { $0.isPairedVideo && !$1.isPairedVideo }) where inbox.end(manifest.id, item) == nil {
      if let outcome = inbox.outcome(manifest.id, item), try await settle(manifest, item, outcome.answer, session) { continue }
      if running.contains(item.file) {
        set(manifest.id, item, .withTheSystem)
        isOver = false
        continue
      }
      if let why = try await why() {
        reason.set(why)
        return false
      }
      reason.set(nil)
      guard try await send(manifest, item, session) else { return false }
    }
    if isOver {
      inbox.remove(manifest.id)
      senders.removeValue(forKey: manifest.id)?.release()
    }
    return true
  }

  /// What the system heard. False where the app has to send it itself.
  private func settle(_ manifest: ShareManifest, _ item: ShareItem, _ answer: ShareAnswer, _ session: Session) async throws -> Bool {
    switch answer {
    case let .taken(id, _):
      try await accepted(manifest, item, id, session)
      return true
    case let .refused(message):
      try end(manifest, item, .failed(message))
      return true
    case .unauthorized, .quota, .unknown: return false
    }
  }

  private func why() async throws -> BackupReason? {
    var facts = try await engine.gates.now()
    // A shared file is no photo of the library.
    facts.access = .full
    return facts.reason(.manual)
  }

  /// False when nothing more may be sent now.
  private func send(_ manifest: ShareManifest, _ item: ShareItem, _ session: Session) async throws -> Bool {
    let server = BackupServer(connection: parts.connection, session: session)
    guard let sha1 = Data(hex: item.sha1) else {
      try end(manifest, item, .failed(nil))
      return true
    }
    set(manifest.id, item, .sending(sent: 0))
    do {
      switch try await server.check([sha1]).first ?? nil {
      case let .has(id, _):
        try await accepted(manifest, item, id, session)
        return true
      case let .refused(message):
        try end(manifest, item, .failed(message))
        return true
      case .wanted, nil: break
      }
    } catch let error as AppError {
      return stopped(manifest, item, error)
    }
    let url = inbox.form(manifest.id, item), length = item.formLength(manifest.boundary)
    let body = UploadBody(length: length)
    let connection = parts.connection, contentType = manifest.contentType
    let upload = Task {
      try await connection.upload(
        session, ["assets"], headers: [("x-immich-checksum", item.sha1), ("Content-Type", contentType)], body, onAnyNetwork: true
      ) { [weak self] sent in
        let bytes = min(max(0, sent - item.offset), item.size)
        Task { await self?.set(manifest.id, item, .sending(sent: bytes)) }
      }
    }
    // What is not the photo that was copied never becomes a whole request: the upload is ended before its last bytes.
    let reading = Task.detached {
      let isSame = (try? Self.feed(url, item, sha1, body)) ?? false
      if !isSame { upload.cancel() }
      return isSame
    }
    defer {
      reading.cancel()
      upload.cancel()
      body.end()
    }
    let answer: Answer
    do {
      answer = try await upload.value
    } catch {
      if await reading.value == false {
        try end(manifest, item, .failed(nil))
        return true
      }
      return stopped(manifest, item, (error as? UploadFailure)?.error ?? .offline)
    }
    switch ShareAnswer.read(answer.code, answer.body) {
    case let .taken(id, _):
      try await accepted(manifest, item, id, session)
      return true
    case let .refused(message):
      try end(manifest, item, .failed(message))
      return true
    case .quota:
      engine.gates.isQuotaFull.set(true)
      set(manifest.id, item, .waiting)
      return false
    case .unauthorized, .unknown:
      set(manifest.id, item, .waiting)
      return false
    }
  }

  private func stopped(_ manifest: ShareManifest, _ item: ShareItem, _ error: AppError) -> Bool {
    parts.log("a shared file", error)
    set(manifest.id, item, .waiting)
    return false
  }

  /// The form as it lies on the disk. False, and never finished, when its photo is not the bytes that were copied.
  private static func feed(_ url: URL, _ item: ShareItem, _ sha1: Data, _ body: UploadBody) throws -> Bool {
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    var hash = Insecure.SHA1(), at: Int64 = 0
    let start = item.offset, end = item.offset + item.size
    while true {
      try Task.checkCancellation()
      let chunk = try autoreleasepool { try handle.read(upToCount: 1 << 20) } ?? Data()
      if chunk.isEmpty { break }
      let from = Int(max(0, min(Int64(chunk.count), start - at))), to = Int(max(0, min(Int64(chunk.count), end - at)))
      if from < to { hash.update(data: chunk[chunk.startIndex + from..<chunk.startIndex + to]) }
      // The tail goes only if what came before it is the photo.
      if at + Int64(chunk.count) > end, Data(hash.finalize()) != sha1 { return false }
      try body.write(chunk)
      at += Int64(chunk.count)
    }
    try body.finish()
    return true
  }

  private func accepted(_ manifest: ShareManifest, _ item: ShareItem, _ id: RemoteId, _ session: Session) async throws {
    guard let sha1 = Data(hex: item.sha1) else { return }
    let accepted = Accepted(
      sha1: sha1, id: id, relation: .unknown, isTrashed: false, acceptedAt: parts.now(),
      syncedAt: parts.sync.status.value.completedAt, absentAt: nil
    )
    // In the journal before the hand-over says so: in between, the server's check finds it again.
    try await parts.journal.accept(session.account, accepted, [], [])
    try end(manifest, item, .uploaded("\(id)"))
  }

  private func end(_ manifest: ShareManifest, _ item: ShareItem, _ end: ShareEnd) throws {
    try inbox.setEnd(end, manifest.id, item)
    switch end {
    case .uploaded: set(manifest.id, item, .uploaded)
    case let .failed(message): set(manifest.id, item, .failed(message))
    }
  }

  private func sender(_ share: String) -> (any ShareSession)? {
    if let sender = senders[share] { return sender }
    let sender = sessionOf(share) { [weak self] in Task { await self?.run() } }
    if let sender { senders[share] = sender }
    return sender
  }

  // What shows

  private func show(_ manifests: [ShareManifest]) {
    uploads.update { now in
      let known = Set(now.map(\.id))
      for manifest in manifests {
        for item in manifest.items where !known.contains("\(manifest.id)/\(item.file)") {
          let state: SharedUpload.State = switch inbox.end(manifest.id, item) {
          case .uploaded: .uploaded
          case let .failed(message): .failed(message)
          case nil: .waiting
          }
          now.append(SharedUpload(share: manifest.id, item: item, state: state))
        }
      }
    }
  }

  private func set(_ share: String, _ item: ShareItem, _ state: SharedUpload.State) {
    uploads.update { now in
      if let at = now.firstIndex(where: { $0.share == share && $0.item.file == item.file }) {
        now[at].state = state
      } else {
        now.append(SharedUpload(share: share, item: item, state: state))
      }
    }
  }
}

extension Data {
  init?(hex: String) {
    guard hex.count % 2 == 0, hex.allSatisfy(\.isHexDigit) else { return nil }
    var bytes: [UInt8] = []
    var at = hex.startIndex
    while at < hex.endIndex {
      let next = hex.index(at, offsetBy: 2)
      guard let byte = UInt8(hex[at..<next], radix: 16) else { return nil }
      bytes.append(byte)
      at = next
    }
    self.init(bytes)
  }
}

/// On sign-out and a 401: the extension's key and grant first, then every hand-over of the account.
public func endShared(_ shared: SharedUploads, grants: ShareGrants) -> SessionEndHook {
  SessionEndHook { _, _ in
    try grants.clear()
    await shared.clear()
  }
}
