import CoreAPI
import CoreModel
import Foundation
import Synchronization
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
@testable import CoreSync

/// One life of the app, as far as backup goes: the real database, journal, device index and hasher, staging, engine and (against a
/// real server) sync, over a photo library in a folder. Everything is kept in `home`, so the next life finds what this one left.
struct Arguments {
  var command = "life"
  var home = URL(fileURLWithPath: "/nonexistent")
  /// Without "/api".
  var server = ""
  var userId = ""
  var token = ""
  /// "real": the app's sync. "listed": the fake server's list (`ListedSync`).
  var sync = "real"
  var kill: Killer.Target?
  var atOnce = 1
  /// Rounds of index, hash, upload and sync before the life gives up.
  var rounds = 40

  init(_ all: [String]) throws {
    var rest = all.dropFirst()
    if let first = rest.first, !first.hasPrefix("--") { command = first; rest = rest.dropFirst() }
    var killAt: String?, nth = 1
    while let name = rest.popFirst() {
      guard let value = rest.popFirst() else { throw Wrong("\(name) needs a value") }
      switch name {
      case "--home": home = URL(fileURLWithPath: value)
      case "--server": server = value
      case "--user-id": userId = value
      case "--token": token = value
      case "--sync": sync = value
      case "--kill": killAt = value
      case "--nth": nth = Int(value) ?? 1
      case "--at-once": atOnce = Int(value) ?? 1
      case "--rounds": rounds = Int(value) ?? 40
      default: throw Wrong("unknown \(name)")
      }
    }
    kill = killAt.map { Killer.Target(point: $0, nth: nth) }
  }
}

struct Wrong: Error, CustomStringConvertible {
  let description: String
  init(_ description: String) { self.description = description }
}

/// The keychain, as files: the session must outlive the process as it does on the phone.
struct FolderVault: SecretVault {
  let folder: URL
  func read(_ name: String) throws -> Data? { try? Data(contentsOf: folder.appendingPathComponent(name)) }
  func write(_ name: String, _ value: Data) throws {
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try value.write(to: folder.appendingPathComponent(name), options: .atomic)
  }
  func delete(_ name: String) throws { try? FileManager.default.removeItem(at: folder.appendingPathComponent(name)) }
  func wipe() throws { try? FileManager.default.removeItem(at: folder) }
}

/// One network, the same every time, that costs nothing.
final class HomeNetwork: NetworkState {
  func onChange(_: @escaping @Sendable () -> Void) {}
  var isConnected: Bool { true }
  func fingerprint() -> String? { "home" }
  var use: NetworkUse { NetworkUse(isCellular: false, isExpensive: false, isConstrained: false) }
  var isOnTailnet: Bool { false }
}

/// Time as the app sees it: the wall clock, plus what the harness skipped so that what waits for a retry is tried. Kept in a
/// file, so that it never runs back in the next life.
final class SkippedTime: Sendable {
  private let file: URL
  private let skipped: Mutex<Int64>

  init(_ file: URL) {
    self.file = file
    skipped = Mutex((try? String(contentsOf: file, encoding: .utf8)).flatMap { Int64($0) } ?? 0)
  }

  var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) + skipped.withLock { $0 } }

  func skip(_ millis: Int64) {
    let total = skipped.withLock { skipped in
      skipped += millis
      return skipped
    }
    try? "\(total)".write(to: file, atomically: true, encoding: .utf8)
  }
}

final class Life {
  let arguments: Arguments
  let killer: Killer
  let phase = Phase()
  let phone: FolderPhone
  let db: CoreDatabase
  let journal: Journal
  let sessions: SessionManager
  let wire: Wire
  let connection: ServerConnection
  let sync: any SyncStatusPort
  let index: DeviceIndex
  let staging: Staging
  let engine: BackupEngine
  let foreground = LiveValue(false)
  let time: SkippedTime
  let stagingFolder: URL

  init(_ arguments: Arguments) async throws {
    self.arguments = arguments
    let home = arguments.home, app = home.appendingPathComponent("app")
    try CoreDatabase.prepareFolder(app)
    // Only a life that runs says where it went; a report's opening is not part of the run.
    killer = Killer(target: arguments.kill, record: arguments.command == "life" ? home.appendingPathComponent("points.log") : nil)
    let killer = killer
    phone = FolderPhone(home.appendingPathComponent("phone"), killer: killer, phase: phase)
    time = SkippedTime(home.appendingPathComponent("skipped"))
    let time = time
    let now: @Sendable () -> Int64 = { time.now }
    // As the app opens them (`AppCore`): durable.
    db = try await CoreDatabase.open(path: app.appendingPathComponent("core.sqlite").path)
    let steps: Steps = { killer.point("step \($0)") }
    journal = try await Journal.open(path: app.appendingPathComponent("backup.sqlite").path, durable: true, steps: steps)
    let log = FileLog(folder: app.appendingPathComponent("log"), redactor: Redactor())
    let store = DeviceSessionStore(
      file: app.appendingPathComponent("session.json"), vault: FolderVault(folder: app.appendingPathComponent("vault")), log: log
    )
    sessions = try await SessionManager.restore(store, hooks: [endBackup(journal)]) { _ in }
    let network = HomeNetwork()
    wire = Wire(ClientIdentity(version: "5.12.0", deviceModel: "kill harness"), log, nil, network, anchors: .init()) { _ in }
    connection = ServerConnection(
      sessions, wire, network, foreground: foreground, log: log, resolve: { _ in [IPAddress("127.0.0.1")!] }, headers: { _ in [] }
    )
    if arguments.sync == "listed" {
      sync = ListedSync(db, sessions, address: arguments.server, now: now)
    } else {
      sync = SyncCoordinator(
        sessions, connection, db, DatabaseServerCache(db), foreground: foreground, zone: LiveValue(TimeZone.gmt), log: log, now: now
      )
    }
    index = DeviceIndex(
      phone, phone, KillingStore(store: DeviceStore(db) { .gmt }, killer: killer), session: sessions.state, foreground: foreground,
      conditions: LiveValue(HashConditions()), freeSpace: { .max }, now: now
    )
    stagingFolder = app.appendingPathComponent("staging")
    // A small part of a file in memory, so that photos of a few hundred kilobytes are written to the disk as large ones are.
    staging = Staging(stagingFolder, cap: Staging.cap, reserve: 0, localReserve: 0, inMemory: 4 * 1024, freeSpace: { .max })
    var parts = BackupParts(
      sessions: sessions, connection: connection, facts: DatabaseBackupFacts(db), device: index,
      originals: DeviceOriginals(phone, phone), sync: sync, journal: journal, staging: staging, network: LiveValue(DeviceNetwork())
    )
    parts.limits.inFront = arguments.atOnce
    parts.now = now
    parts.steps = steps
    engine = BackupEngine(parts)
  }

  var session: Session? { sessions.active?.session }

  /// Signed in once, in the first life; the session is kept as the app keeps it.
  func signIn() async throws -> Session {
    if let session { return session }
    guard let endpoint = ServerURL(arguments.server + "/api"), let user = RemoteId(arguments.userId) else {
      throw Wrong("no server or user to sign in to")
    }
    return try await sessions.signIn(
      AccountKey(userId: user, local: "harness"),
      SessionSecret(
        endpoint: endpoint.text, token: arguments.token, user: .init(name: "", email: ""), origins: [endpoint.origin],
        verified: [endpoint.origin]
      )
    )
  }

  /// Until everything selected is on the server and known to be, or `rounds` are over.
  func live() async throws -> Bool {
    phase.set("sign-in")
    let session = try await signIn()
    foreground.set(true)
    index.start()
    if !(try await engine.settings(session.account).isOn) {
      phase.set("choose")
      try await index.choose(session.account, [FolderPhone.recents: .selected])
      try await engine.choose(session.account, BackupSettings(isOn: true))
    }
    for _ in 0..<arguments.rounds {
      phase.set("index")
      await index.refresh()
      phase.set("hash")
      try await hashed()
      phase.set("upload")
      _ = try await engine.run(.front, RunBudget())
      phase.set("sync")
      _ = await sync.sync()
      phase.set("look")
      if try await isDone(session) { return true }
      // What failed waits for its retry: the harness does not.
      time.skip(Backoff.longest)
    }
    return false
  }

  /// No photo waits for its checksum.
  private func hashed() async throws {
    for _ in 0..<600 {
      let status = index.hashing.value
      if status.phase == .upToDate, status.counts.waiting == 0 { return }
      try await Task.sleep(for: .milliseconds(20))
    }
  }

  private func isDone(_ session: Session) async throws -> Bool {
    guard let totals = try await engine.backupStatus().totals, totals.total > 0 else { return false }
    return totals.waiting == 0 && totals.confirming == 0 && index.hashing.value.counts.waiting == 0
  }

  func close() async {
    await index.stop()
    await engine.stop()
    wire.endAll()
    await journal.close()
    await db.close()
  }

  // What this life knows, for the test to hold against the server.

  struct Report: Codable {
    struct Photo: Codable {
      let device: String
      let name: String
      let sha1: String?
      let paired: String?
      let copy: String
      let lacksVideo: Bool
      let standing: String
    }

    var photos: [Photo] = []
    var total = 0, backedUp = 0, waiting = 0, confirming = 0
    var hashWaiting = 0, hashFailed = 0
    var attempts = 0, followups = 0, manual = 0
    var staged: [String] = []
    var signedIn = false
  }

  func report() async throws -> Report {
    var report = Report()
    guard let session else { return report }
    report.signedIn = true
    var standings: [String: String] = [:]
    var cursor: BackupCursor?
    repeat {
      let page = try await engine.notBackedUp(after: cursor, limit: 500)
      for photo in page.photos { standings[photo.device.localIdentifier] = photo.standing.rawValue }
      cursor = page.next
    } while cursor != nil
    // A few dozen photos: one page.
    for photo in try await DatabaseBackupFacts(db).selected(session, after: nil, limit: 100_000) {
      let backedUp = (photo.copy == .untrashed || photo.copy == .locked) && !photo.lacksVideo
      report.photos.append(Report.Photo(
        device: photo.item.device.localIdentifier, name: photo.item.name, sha1: photo.item.sha1.map(hex),
        paired: photo.item.pairedSha1.map(hex), copy: photo.copy.rawValue, lacksVideo: photo.lacksVideo,
        standing: standings[photo.item.device.localIdentifier] ?? (backedUp ? "backedUp" : "unknown")
      ))
    }
    if let totals = try await engine.backupStatus().totals {
      (report.total, report.backedUp, report.waiting, report.confirming) = (totals.total, totals.backedUp, totals.waiting, totals.confirming)
    }
    let counts = try await firstCounts(session.account)
    (report.hashWaiting, report.hashFailed) = (counts.waiting, counts.failedInAll)
    report.attempts = try await journal.attempts(session.account).count
    report.followups = try await journal.followups(session.account).count
    report.manual = try await engine.manualUploads().count
    report.staged = (try? FileManager.default.contentsOfDirectory(atPath: stagingFolder.path)) ?? []
    return report
  }

  private func firstCounts(_ account: AccountKey) async throws -> HashCounts {
    for try await counts in DeviceStore(db, zone: { .gmt }).hashCounts(account) { return counts }
    return HashCounts()
  }
}

func hex(_ data: Data) -> String { data.map { String(format: "%02x", $0) }.joined() }

@main
enum BackupKillHarness {
  static func main() async {
    let out = FileHandle.standardOutput, err = FileHandle.standardError
    do {
      let arguments = try Arguments(CommandLine.arguments)
      let life = try await Life(arguments)
      switch arguments.command {
      case "life":
        let done = try await life.live()
        // Staging is emptied by the next life, not by this one: what it left is in the report.
        let report = try await life.report()
        await life.close()
        out.write(try JSONEncoder().encode(report))
        exit(done ? 0 : 3)
      case "report":
        let report = try await life.report()
        await life.close()
        out.write(try JSONEncoder().encode(report))
        exit(0)
      default:
        throw Wrong("unknown command \(arguments.command)")
      }
    } catch {
      err.write(Data("harness: \(error)\n".utf8))
      exit(2)
    }
  }
}
