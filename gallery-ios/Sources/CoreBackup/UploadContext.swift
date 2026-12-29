import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

public struct UploadLimits: Sendable {
  public var inFront = 3
  public var inBackground = 1
  /// Photos that are asked about at once.
  public var check = 50
  public var page = 100
  /// The newest, which are looked at before wherever a pass has come to.
  public var top = 20
  /// Failures in a row after which it is the server that is in trouble.
  public var trouble = 5
  /// Without a byte from the library, or to the server, for so long an upload is given up.
  public var stall: Duration = .seconds(30)
  /// Before iCloud is tried again after the network was missing.
  public var cloudPause: Int64 = 60_000
  /// Photos that were fetched and wait to be sent.
  public var fetchedAhead = 2
  /// When to look again for what sync has not brought yet.
  public var confirm: Int64 = 60_000
  /// What the system is given at most, all in all: what it holds nobody else sends.
  public var handedFiles = 50
  public var handedBytes: Int64 = 1 << 30

  public init() {}
}

/// One version of one photo. `videoAnswer` is what the server said about the video of a Live Photo.
struct UploadJob: Sendable {
  let item: BackupItem
  let kind: UploadKind
  let sha1: Data
  var videoAnswer: CheckAnswer?
  var staged: StagedPhoto?

  var key: DeviceKey { item.device }
  var pairedSha1: Data? { staged?[.pairedVideo]?.sha1 ?? item.pairedSha1 }
  /// What its bytes are known by: one upload of them at a time. A repair sends other bytes than the photo's.
  var busyBytes: Data {
    if case .attachVideo = item.task { return pairedSha1 ?? Data("video of \(key.localIdentifier)".utf8) }
    return sha1
  }
}

/// Why an upload gave up before it was whole.
enum GaveUp: Hashable, Sendable {
  /// The photo is not what was hashed.
  case changed
  case gone
  case unreadable
  case cloud
  /// Nobody wants it now.
  case withdrawn
}

/// How sending one file ended.
enum Sent: Hashable, Sendable {
  case taken(RemoteId, isCreated: Bool)
  /// Nothing of it went out.
  case notSent(isUnauthorized: Bool)
  case networkCosts
  /// The connection or the server failed on the way. It may have it.
  case unknown
  /// The body stopped itself: the last boundary was not sent, so the server does not have it.
  case givenUp(GaveUp)
  /// Stopped from outside, at whatever point. The server may have it.
  case aborted(GaveUp)
  case refused(Refusal, String?)
}

/// One after the other is over: an upload that ended, however it did.
enum UploadEnd: Hashable, Sendable {
  /// So many bytes.
  case uploaded(Int64)
  /// The system sends it.
  case handed
  case failed, outdated, trouble, withdrawn, quota, unauthorized, noServer, networkCosts, noAccess, journalBroken, sessionOver
  /// The account has no room for so many bytes.
  case noRoom(Int64)
  /// It has to be read alone, or fetched from iCloud, first.
  case needsReading(isInCloud: Bool)
  case noSpace
}

/// What one session's uploads need.
final class UploadContext: Sendable {
  let session: Session
  let server: BackupServer
  let sessions: any SessionPort
  let facts: any BackupFacts
  let device: any DeviceCatalog
  let originals: any Originals
  let sync: any SyncStatusPort
  let journal: Journal
  let settler: Settler
  let staging: Staging
  let kept: Kept
  let gates: Gates
  let board: UploadBoard
  let limits: UploadLimits
  let clock: any Clock<Duration>
  let now: @Sendable () -> Int64
  let steps: Steps
  let log: @Sendable (String, (any Error)?) -> Void
  let following: AsyncLock
  let handOver: HandOver?
  let elsewhere: @Sendable (AccountKey) -> Set<String>

  init(
    session: Session, server: BackupServer, sessions: any SessionPort, facts: any BackupFacts, device: any DeviceCatalog,
    originals: any Originals, sync: any SyncStatusPort, journal: Journal, settler: Settler, staging: Staging, kept: Kept,
    gates: Gates,
    board: UploadBoard, limits: UploadLimits, clock: any Clock<Duration>, now: @escaping @Sendable () -> Int64,
    steps: @escaping Steps,
    log: @escaping @Sendable (String, (any Error)?) -> Void, following: AsyncLock, handOver: HandOver?,
    elsewhere: @escaping @Sendable (AccountKey) -> Set<String> = { _ in [] }
  ) {
    self.elsewhere = elsewhere
    self.session = session
    self.server = server
    self.sessions = sessions
    self.facts = facts
    self.device = device
    self.originals = originals
    self.sync = sync
    self.journal = journal
    self.settler = settler
    self.staging = staging
    self.kept = kept
    self.gates = gates
    self.board = board
    self.limits = limits
    self.clock = clock
    self.now = now
    self.steps = steps
    self.log = log
    self.following = following
    self.handOver = handOver
  }

  var account: AccountKey { session.account }

  /// `everything`: also photos for albums when there are few.
  func followUp(everything: Bool = true) async throws {
    try await following.withLock { try await settler.followUp(session, server, everything: everything) }
  }

  /// Why an upload that is on its way must not go on. That its album was deselected is no reason.
  func reasonToStop(_ item: BackupItem, _ kind: UploadKind) async throws -> GaveUp? {
    let isAsked = try await journal.isRequested(account, item.device)
    if !isAsked {
      if kind == .manual { return .withdrawn }
      let reason = try await gates.now().reason(.automatic, item.type)
      if reason == .off || reason == .noWiFi { return .withdrawn }
    }
    guard let now = try await facts.find(item.device) else { return .gone }
    return now.version == item.version ? nil : .changed
  }

  /// Returns once it must not go on; nil when the caller is cancelled.
  func untilStopped(_ item: BackupItem, _ kind: UploadKind) async -> GaveUp? {
    while !Task.isCancelled {
      let at = gates.moves.value
      do {
        if let why = try await reasonToStop(item, kind) { return why }
      } catch {
        // What cannot be read now says nothing. What has to be written will say it.
      }
      if await gates.moves.first(where: { $0 != at }) == nil { return nil }
    }
    return nil
  }
}

/// Photos that were fetched from iCloud and not sent yet, for the next run of this process.
final class Kept: Sendable {
  private let photos = Mutex<[DeviceKey: StagedPhoto]>([:])

  func put(_ key: DeviceKey, _ photo: StagedPhoto) {
    photos.withLock { $0.updateValue(photo, forKey: key) }?.delete()
  }

  /// One of another version is of no use any more.
  func get(_ key: DeviceKey, _ version: DeviceVersion) -> StagedPhoto? {
    let found = photos.withLock { $0[key] }
    if let found, found.version != version {
      drop(key)
      return nil
    }
    return found
  }

  func drop(_ key: DeviceKey) { photos.withLock { $0.removeValue(forKey: key) }?.delete() }
  var keys: [DeviceKey] { photos.withLock { Array($0.keys) } }
  var count: Int { photos.withLock { $0.count } }
}

/// What others see of uploads.
final class UploadBoard: Sendable {
  let running = LiveValue<[RunningUpload]>([])
  let tiles = LiveValue<[RowKey: TileUpload]>([:])
  private struct Sample { let at: Int64, bytes: Int64 }
  private let samples = Mutex<[DeviceKey: [Sample]]>([:])
  private let confirming = Mutex<[RowKey: Data]>([:])
  private let newest = Mutex<Int64?>(nil)
  /// When the newest photo was taken that this run has begun with by itself. Nil outside a run and before its first one.
  var newestBegun: Int64? { newest.withLock { $0 } }
  private let now: @Sendable () -> Int64
  /// How long speed is an average of.
  private static let window: Int64 = 3_000
  /// How many bytes are worth telling anybody.
  private static let step: Int64 = 256 * 1024

  init(now: @escaping @Sendable () -> Int64) { self.now = now }

  func show(_ item: BackupItem, _ kind: UploadKind, _ step: RunningUpload.Step, sent: Int64 = 0, total: Int64? = nil) {
    let key = item.device, at = now()
    if kind == .automatic { newest.withLock { $0 = max($0 ?? .min, item.version.createdAt) } }
    let before = running.value.first { $0.device == key }
    if let before, before.step == step, before.total == total, sent < before.sent + Self.step, sent != total { return }
    let speed = samples.withLock { samples -> Double in
      if before?.step != step { samples[key] = [] }
      var mine = (samples[key] ?? []).filter { at - $0.at <= Self.window && $0.at <= at }
      mine.append(Sample(at: at, bytes: sent))
      samples[key] = mine
      guard let first = mine.first, at > first.at else { return before?.speed ?? 0 }
      return max(0, Double(sent - first.bytes) / Double(at - first.at) * 1000)
    }
    let now = RunningUpload(
      device: key, row: item.row, name: item.name, createdAt: item.version.createdAt, kind: kind, step: step, sent: sent,
      total: total, speed: speed)
    running.update { list in
      if let i = list.firstIndex(where: { $0.device == key }) { list[i] = now } else { list.append(now) }
    }
    let fraction = total.map { $0 > 0 ? min(1, Double(sent) / Double($0)) : 0 } ?? 0
    tile(item.row, .sending(step == .sending ? fraction : 0))
  }

  func over(_ key: DeviceKey) {
    samples.withLock { _ = $0.removeValue(forKey: key) }
    running.update { $0.removeAll { $0.device == key } }
  }

  func uploaded(_ row: RowKey, _ sha1: Data) {
    confirming.withLock { $0[row] = sha1 }
    tile(row, .uploaded)
  }

  /// Those that are not waited for any more show what sync says.
  func settle(waiting: Set<Data>) {
    let over = confirming.withLock { confirming in
      let over = confirming.filter { !waiting.contains($0.value) }.keys
      for row in over { confirming[row] = nil }
      return Array(over)
    }
    tiles.update { tiles in for row in over where tiles[row] == .uploaded { tiles[row] = nil } }
  }

  func tile(_ row: RowKey, _ state: TileUpload?) { tiles.update { $0[row] = state } }

  func clear() {
    samples.withLock { $0 = [:] }
    newest.withLock { $0 = nil }
    running.set([])
  }
}
