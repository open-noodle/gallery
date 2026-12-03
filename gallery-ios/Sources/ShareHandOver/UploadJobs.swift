import CoreAPI
import CoreModel
import CryptoKit
import Foundation

// The upload extension's files in the app group (spec 4.1, 4.5, slice 9c). The extension handles photos the app has never seen,
// so it gets rules, not a list:
//
// - `rules.json`, written whole by the app, only after a complete sync of the session, and removed when backup is turned off,
//   on sign-out, on a 401 and on a sync reset. Without it the extension makes no job.
// - `jobs/<id>.json`, one per job, written by the extension *before* it asks the system for the job; the job's request names
//   the id. A record whose job never came is swept after a day.
// - `outcomes/<id>.json`, what the server answered, written by the extension before it acknowledges the job. The app absorbs
//   it into its journal before any sync and only then removes it with its record; a process that ends in between absorbs it
//   again, which changes nothing.
// - `state.json`, the extension's own: how far into the library's history it has looked, for which rules.
//
// No secret is in any of them: the extension's credentials are the share extension's upload key (ShareGrants).

/// What the app allows the extension, for one session.
public struct UploadRules: Codable, Hashable, Sendable {
  public static let currentFormat = 1

  public var format = Self.currentFormat
  public let account: AccountKey
  public let generation: Int64
  /// The address uploads go to, ending in `/api`, as in the share grant.
  public let endpoint: String
  public let deviceId: String
  /// Recents is chosen: every photo goes, but those in `excluded`.
  public let everything: Bool
  /// Device albums whose photos go.
  public let albums: [String]
  /// Their photos never go, whatever else they are in.
  public let excluded: [String]
  public let photosOnCellular: Bool
  public let videosOnCellular: Bool
  /// The library's change token when the app's index had seen everything: what is older is the app's to send.
  public let since: Data
  /// Versions (`UploadVersion.id`) the server has or the app is sending now. The extension cancels its jobs for them.
  public let known: [String]
  /// Whether a photo only in iCloud may be fetched to this device for the app to hash it (download jobs).
  public let fetchesFromCloud: Bool
  /// When the app wrote them. Another time means the extension starts again from `since`.
  public let writtenAt: Int64

  public init(
    account: AccountKey, generation: Int64, endpoint: String, deviceId: String, everything: Bool, albums: [String], excluded: [String],
    photosOnCellular: Bool, videosOnCellular: Bool, since: Data, known: [String], fetchesFromCloud: Bool, writtenAt: Int64
  ) {
    self.account = account
    self.generation = generation
    self.endpoint = endpoint
    self.deviceId = deviceId
    self.everything = everything
    self.albums = albums
    self.excluded = excluded
    self.photosOnCellular = photosOnCellular
    self.videosOnCellular = videosOnCellular
    self.since = since
    self.known = known
    self.fetchesFromCloud = fetchesFromCloud
    self.writtenAt = writtenAt
  }

  /// The system has one network option for photos and videos alike: the stricter switch wins (4.5). Where only photos may use
  /// cellular data, the extension waits for Wi-Fi and the app's other paths send photos over cellular.
  public var preventsExpensiveNetwork: Bool { !(photosOnCellular && videosOnCellular) }
}

/// One version of one photo, as both processes name it.
public enum UploadVersion {
  public static func id(_ device: DeviceKey, _ version: DeviceVersion) -> String {
    let text = [
      device.localIdentifier, version.adjustedAt.map(String.init) ?? "-", String(version.createdAt), version.width.map(String.init) ?? "-",
      version.height.map(String.init) ?? "-", version.resourceName,
    ].joined(separator: "\u{1F}")
    return Insecure.SHA1.hash(data: Data(text.utf8)).map { String(format: "%02x", $0) }.joined()
  }
}

/// Which file of a photo a job sends.
public enum JobPart: String, Codable, Hashable, Sendable {
  case photo, video
  /// The video of a Live Photo: sent first and hidden, the photo's job follows its answer.
  case pairedVideo
  /// Only fetched from iCloud to this device, for the app's hasher; nothing is sent.
  case download
}

/// What the extension asked the system for.
public struct UploadJobRecord: Codable, Hashable, Sendable {
  /// Named in the job's request, so a job and its record find each other in every process.
  public let id: String
  public let account: AccountKey
  public let generation: Int64
  public let device: DeviceKey
  public let version: DeviceVersion
  public let part: JobPart
  /// The bytes the extension read here, hex; nil when the file was only in iCloud and the server computes it.
  public let sha1: String?
  /// For a Live Photo's video: its photo is sent when this is acknowledged.
  public let hasPhoto: Bool
  public let createdAt: Int64
  /// Whether the system was asked once more after a failure; it allows that once.
  public var isRetried = false

  public init(
    id: String, account: AccountKey, generation: Int64, device: DeviceKey, version: DeviceVersion, part: JobPart, sha1: String?,
    hasPhoto: Bool = false, createdAt: Int64
  ) {
    self.id = id
    self.account = account
    self.generation = generation
    self.device = device
    self.version = version
    self.part = part
    self.sha1 = sha1
    self.hasPhoto = hasPhoto
    self.createdAt = createdAt
  }

  public var versionId: String { UploadVersion.id(device, version) }

  /// Long enough for the system to send it; after that the app stops waiting for it (4.5: "until its outcome, or a day").
  public static let patience: Int64 = 86_400_000
}

/// What the server answered to one job, as the extension read it from the answer's headers.
public struct UploadJobOutcome: Codable, Hashable, Sendable {
  public enum Answer: Codable, Hashable, Sendable {
    /// `isCreated` is false where the server had the bytes already.
    case taken(id: String, sha1: String, isCreated: Bool)
    /// The server said why (`x-gallery-upload-error`); the app's own upload decides what happens next.
    case refused(String)
    /// No answer of the server's: the system gave up, or something else answered.
    case failed
    /// Cancelled, because the app had it.
    case cancelled
  }

  public let record: UploadJobRecord
  public let answer: Answer
  public let finishedAt: Int64

  public init(record: UploadJobRecord, answer: Answer, finishedAt: Int64) {
    self.record = record
    self.answer = answer
    self.finishedAt = finishedAt
  }

  /// Whether these bytes were read on this device: only then is the checksum the photo's for sure. Otherwise the photo stays
  /// "uploaded, confirming" until the hasher agrees (4.5).
  public var isRead: Bool {
    guard case let .taken(_, sha1, _) = answer, let mine = record.sha1 else { return false }
    return mine.lowercased() == sha1.lowercased()
  }
}

/// How far the extension has looked into the library, for which rules.
public struct UploadJobsState: Codable, Hashable, Sendable {
  public let rulesWrittenAt: Int64
  public let generation: Int64
  public let token: Data

  public init(rulesWrittenAt: Int64, generation: Int64, token: Data) {
    self.rulesWrittenAt = rulesWrittenAt
    self.generation = generation
    self.token = token
  }
}

/// The files themselves. Readable after the first unlock, so a locked phone backs up, and in no backup of the device.
public struct UploadJobsFolder: Sendable {
  public let root: URL

  public init(_ root: URL) { self.root = root }

  private var rulesFile: URL { root.appendingPathComponent("rules.json") }
  private var stateFile: URL { root.appendingPathComponent("state.json") }
  private var jobsFolder: URL { root.appendingPathComponent("jobs", isDirectory: true) }
  private var outcomesFolder: URL { root.appendingPathComponent("outcomes", isDirectory: true) }

  /// What may name a file: the ids this makes.
  public static func isId(_ id: String) -> Bool { UUID(uuidString: id)?.uuidString == id }

  // Rules: the app writes, the extension reads.

  public func rules() -> UploadRules? {
    guard let rules: UploadRules = read(rulesFile), rules.format == UploadRules.currentFormat else { return nil }
    return rules
  }

  public func write(_ rules: UploadRules) throws { try write(rules, to: rulesFile) }

  public func clearRules() throws {
    try remove(rulesFile)
    try remove(stateFile)
  }

  // The extension's own progress.

  public func state() -> UploadJobsState? { read(stateFile) }
  public func write(_ state: UploadJobsState) throws { try write(state, to: stateFile) }

  // Jobs: the extension writes, both read, the app removes with the outcome.

  public func add(_ record: UploadJobRecord) throws {
    guard Self.isId(record.id) else { return }
    try write(record, to: jobsFolder.appendingPathComponent("\(record.id).json"))
  }

  public func record(_ id: String) -> UploadJobRecord? {
    guard Self.isId(id), let record: UploadJobRecord = read(jobsFolder.appendingPathComponent("\(id).json")), record.id == id else {
      return nil
    }
    return record
  }

  public func records() -> [UploadJobRecord] {
    names(in: jobsFolder).compactMap { record($0) }.sorted { ($0.createdAt, $0.id) < ($1.createdAt, $1.id) }
  }

  public func removeRecord(_ id: String) throws {
    guard Self.isId(id) else { return }
    try remove(jobsFolder.appendingPathComponent("\(id).json"))
  }

  /// Versions with a job that has no outcome yet, younger than a day: the app leaves them to the system.
  public func pending(_ account: AccountKey, now: Int64) -> Set<String> {
    let ended = Set(names(in: outcomesFolder))
    return Set(
      records().filter { $0.account == account && $0.part != .download && !ended.contains($0.id) && now - $0.createdAt < UploadJobRecord.patience }
        .map(\.versionId)
    )
  }

  // Outcomes: the extension writes, the app absorbs and removes.

  public func write(_ outcome: UploadJobOutcome) throws {
    guard Self.isId(outcome.record.id) else { return }
    try write(outcome, to: outcomesFolder.appendingPathComponent("\(outcome.record.id).json"))
  }

  public func outcomes() -> [UploadJobOutcome] {
    names(in: outcomesFolder).compactMap { id in
      guard Self.isId(id), let outcome: UploadJobOutcome = read(outcomesFolder.appendingPathComponent("\(id).json")), outcome.record.id == id
      else { return nil }
      return outcome
    }.sorted { ($0.finishedAt, $0.record.id) < ($1.finishedAt, $1.record.id) }
  }

  /// The outcome first: a record without one still holds the version back, never the other way round.
  public func removeOutcome(_ id: String) throws {
    guard Self.isId(id) else { return }
    try remove(outcomesFolder.appendingPathComponent("\(id).json"))
    try removeRecord(id)
  }

  /// Everything, as on sign-out: the next session starts from its own rules.
  public func clear() throws { try remove(root) }

  // Files

  private func names(in folder: URL) -> [String] {
    let files = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
    return files.filter { $0.hasSuffix(".json") }.map { String($0.dropLast(5)) }
  }

  private func read<T: Decodable>(_ url: URL) -> T? {
    guard let data = try? Data(contentsOf: url), data.count <= 1 << 20, isShallowJSON(data) else { return nil }
    return try? JSONDecoder().decode(T.self, from: data)
  }

  private func write<T: Encodable>(_ value: T, to url: URL) throws {
    let folder = url.deletingLastPathComponent()
    if !FileManager.default.fileExists(atPath: folder.path) {
      try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: ShareInbox.protection)
      var values = URLResourceValues()
      values.isExcludedFromBackup = true
      var excluded = root
      try? excluded.setResourceValues(values)
    }
    try JSONEncoder().encode(value).write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
  }

  private func remove(_ url: URL) throws {
    do {
      try FileManager.default.removeItem(at: url)
    } catch let error as CocoaError where error.code == .fileNoSuchFile {}
  }
}
