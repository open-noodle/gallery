import CoreAPI
import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// A file the system sends.
struct HandedFile: Hashable, Sendable {
  let id: String
  let account: AccountKey
  let device: DeviceKey
  let version: DeviceVersion
  /// The photo's, and those of the file, which may be the video of a Live Photo.
  let sha1: Data
  let sent: Data
  let part: OriginalPart
  /// What the photo is an edit of.
  let previous: Data?
  let size: Int64
  let type: DeviceAssetType
  let kind: UploadKind
  let onAnyNetwork: Bool
  let beganAt: Int64
}

/// Whole forms on the disk, handed to the system's background session, which sends them whether the app runs or not. Every
/// file is in the journal before the system has it, and stays there until its end is written down. Until then its photo is
/// nobody else's.
final class HandOver: Sendable {
  let uploads: any BackgroundUploads
  private let folder: URL
  private let journal: Journal
  private let freeSpace: @Sendable () -> Int64
  private let now: @Sendable () -> Int64
  private let steps: Steps
  private let log: @Sendable (String, (any Error)?) -> Void
  /// In the journal and not with the system yet.
  private let starting = Mutex<Set<String>>([])

  init(
    _ uploads: any BackgroundUploads, _ folder: URL, _ journal: Journal, freeSpace: @escaping @Sendable () -> Int64,
    now: @escaping @Sendable () -> Int64, steps: @escaping Steps, log: @escaping @Sendable (String, (any Error)?) -> Void
  ) {
    self.uploads = uploads
    self.folder = folder
    self.journal = journal
    self.freeSpace = freeSpace
    self.now = now
    self.steps = steps
    self.log = log
  }

  enum End: Hashable, Sendable {
    case handed
    /// Not over this server.
    case notPossible
    case noSpace
    /// What lay on the disk was not what was read.
    case unreadable
  }

  /// `file` is checked again while its form is written: what leaves from here is hashed by nobody on its way.
  func hand(
    _ context: UploadContext, _ job: UploadJob, _ part: OriginalPart, _ file: StagedFile, _ form: UploadForm, onAnyNetwork: Bool
  ) async throws -> End {
    let session = context.session
    guard uploads.canSend(session) else { return .notPossible }
    if freeSpace() - form.length(of: file.size) < Staging.localReserve { return .noSpace }
    let id = UUID().uuidString, url = url(of: id)
    do {
      guard try await onThread({ [self] in try write(form, file, to: url) }) else {
        delete(id)
        return .unreadable
      }
    } catch {
      delete(id)
      log("a form", error)
      return .noSpace
    }
    let handed = HandedFile(
      id: id, account: session.account, device: job.key, version: job.item.version, sha1: job.sha1, sent: file.sha1, part: part,
      previous: job.item.previousSha1, size: file.size, type: job.item.type, kind: job.kind, onAnyNetwork: onAnyNetwork,
      beganAt: now()
    )
    starting.withLock { _ = $0.insert(id) }
    defer { starting.withLock { _ = $0.remove(id) } }
    do {
      try await journal.hand(handed)
      let isStarted = Box(false)
      await steps("hand over: before")
      let outcome = try await context.sessions.run(session, work: { [uploads] in
        isStarted.value = try await uploads.start(
          session, id: id, path: ["assets"],
          headers: [("x-immich-checksum", file.sha1.hex), ("Content-Type", form.contentType)], file: url,
          onAnyNetwork: onAnyNetwork)
      }) { _ in }
      await steps("hand over: after")
      if outcome == .dropped { throw CancellationError() }
      if isStarted.value { return .handed }
      try await forget([id])
      return .notPossible
    } catch {
      await uploads.cancel([id])
      // Whatever is thrown here is found again at the next start.
      try? await forget([id])
      throw error
    }
  }

  private func url(of id: String) -> URL { folder.appendingPathComponent(id) }
  private func delete(_ id: String) { try? FileManager.default.removeItem(at: url(of: id)) }

  /// False when it is not what was read.
  private func write(_ form: UploadForm, _ file: StagedFile, to url: URL) throws -> Bool {
    var attributes: [FileAttributeKey: Any] = [:]
    #if os(iOS)
    attributes[.protectionKey] = FileProtectionType.completeUntilFirstUserAuthentication
    #endif
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: attributes)
    guard FileManager.default.createFile(atPath: url.path, contents: nil, attributes: attributes) else {
      throw Staging.Refused.noSpace
    }
    let handle = try FileHandle(forWritingTo: url)
    defer { try? handle.close() }
    var sha1 = Insecure.SHA1()
    try handle.write(contentsOf: form.head)
    try file.read { data in
      sha1.update(data: data)
      try handle.write(contentsOf: data)
    }
    if Data(sha1.finalize()) != file.sha1 { return false }
    try handle.write(contentsOf: form.tail)
    try handle.close()
    return true
  }

  private func forget(_ ids: [String]) async throws {
    for id in ids { delete(id) }
    try await journal.takeBack(ids)
  }

  // Taking back

  /// Those of them that are the system's go on no further. Nobody knows what has arrived of them.
  func takeBack(_ account: AccountKey, where wanted: (HandedFile) -> Bool) async throws {
    let files = try await journal.handed(account).filter(wanted)
    if files.isEmpty { return }
    await uploads.cancel(Set(files.map(\.id)))
    try await forget(files.map(\.id))
  }

  /// What others share with the user by now, who chose to leave such out. What they asked for themselves goes on.
  func takeBackShared(_ session: Session, _ facts: any BackupFacts) async throws {
    let files = try await journal.handed(session.account).filter { $0.kind == .automatic }
    if files.isEmpty { return }
    let photos = try await facts.selected(session, keys: files.map(\.device))
    var shared = Set<String>()
    for (file, photo) in zip(files, photos) where photo?.isShared == true {
      if try await !journal.isRequested(session.account, file.device) { shared.insert(file.id) }
    }
    try await takeBack(session.account) { shared.contains($0.id) }
  }

  /// What has not begun to go out, when the app is there to send it itself.
  func takeBackIdle(_ account: AccountKey) async throws {
    let running = await uploads.running()
    let starting = starting.withLock { $0 }
    try await takeBack(account) { (running[$0.id] ?? 0) == 0 && !starting.contains($0.id) }
  }

  /// What the system does not have any more and said nothing about, and files nobody knows.
  func reconcile(_ account: AccountKey) async throws {
    let before = try await journal.handed(account)
    let running = await uploads.running(), known = try await journal.handedIds()
    let starting = starting.withLock { $0 }
    try await forget(before.map(\.id).filter { running[$0] == nil && !starting.contains($0) })
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    for id in files where !known.contains(id) && !starting.contains(id) && running[id] == nil { delete(id) }
  }

  /// What may not go any more as it was handed over, and what may now go over more.
  func apply(_ account: AccountKey, _ settings: BackupSettings) async throws {
    try await takeBack(account) { file in
      guard file.kind == .automatic else { return false }
      let rules = settings.rules
      return !settings.isOn || file.onAnyNetwork != (file.type == .video ? rules.videosOnCellular : rules.photosOnCellular)
    }
  }

  // Answers

  /// What the server said of a file, as what it says to one sent from here. Nil when that is nothing.
  static func read(_ end: BackgroundAnswer.End) -> ServerAnswer? {
    switch end {
    case .cancelled: nil
    case .unknown: .unknown
    case let .answered(code, body, isServers): isServers ? BackupServer.read(code, body, isWhole: true) : .unknown
    }
  }

  func answered(_ answer: BackgroundAnswer, _ engine: BackupEngine) async {
    defer {
      delete(answer.id)
      uploads.settled(answer.id)
    }
    do {
      guard let file = try await journal.handed(answer.id) else { return }
      guard let server = Self.read(answer.end) else { return try await journal.takeBack([file.id]) }
      await engine.answered(file, server)
    } catch {
      // It stays in the journal, is found without a task, and its photo is asked about.
      log("an answer", error)
    }
  }
}

/// What the end of a session ends of what the system sends for it. After a 401 the token is worth nothing, too.
public func endHandedOver(_ journal: Journal, _ uploads: any BackgroundUploads) -> SessionEndHook {
  SessionEndHook { account, _ in
    let ids = try await journal.handed(account).map(\.id)
    await uploads.cancel(Set(ids))
    try await journal.takeBack(ids)
  }
}
