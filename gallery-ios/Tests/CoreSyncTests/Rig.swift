@testable import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreModel
@testable import CoreSync
import CryptoKit
import Foundation
import Synchronization
import Testing

// Lines as the server writes them, by short names.

let noon = "2024-01-01T12:00:00.000Z"

func sha1(_ text: String) -> String { Data(Insecure.SHA1.hash(data: Data(text.utf8))).base64EncodedString() }

func asset(_ name: String, _ owner: String = "viewer", _ more: J = [:]) -> J {
  let base: J = [
    "id": id(name), "checksum": J(sha1(name)), "originalFileName": "\(name).jpg", "type": "IMAGE", "visibility": "timeline",
    "ownerId": id(owner), "isFavorite": false, "isEdited": false, "createdAt": J(noon), "deletedAt": nil, "fileCreatedAt": J(noon),
    "fileModifiedAt": J(noon), "localDateTime": J(noon), "duration": nil, "height": 3000, "width": 4000, "libraryId": nil,
    "livePhotoVideoId": nil, "stackId": nil, "thumbhash": nil,
  ]
  return base.with(more)
}

func exif(_ name: String) -> J { ["assetId": id(name), "city": "Berlin", "fileSizeInByte": 12345, "make": "Canon"] }

func assetLine(_ name: String, _ number: Int, _ type: String = "AssetV2", owner: String = "viewer") -> String {
  line(type, asset(name, owner), "\(type)|\(number)")
}

func complete(_ number: Int = 999) -> String { line("SyncCompleteV1", [:], "SyncCompleteV1|\(number)") }
let resetLine = line("SyncResetV1", [:], "SyncResetV1|0")
let allTypes = SyncRequest.allCases.map(\.rawValue)

/// What a test reads of the database is in the canonical form.
func tables(_ db: CoreDatabase, id: @Sendable @escaping (RemoteId) -> String = \.description,
            bytes: @Sendable @escaping (Data) -> String = { $0.base64EncodedString() }) async throws -> J {
  let export = try await db.read { try $0.canonicalExport(idText: id, bytesText: bytes) }
  return .object(export.mapValues { rows in .list(rows.map { .object($0.mapValues(J.init(canonical:))) }) })
}

extension J {
  init(canonical value: CanonicalValue) {
    switch value {
    case .null: self = .null
    case let .bool(value): self = .bool(value)
    case let .int(value): self = .number(Double(value))
    case let .real(value): self = .number(value)
    case let .text(value): self = .text(value)
    case let .json(text): self = (try? J(parsing: text)) ?? .null
    }
  }
}

/// Keeps what a session store would.
final class KeptSession: SessionStore {
  private let kept: Mutex<StoredSession>
  init(_ stored: StoredSession = StoredSession()) { kept = Mutex(stored) }
  var value: StoredSession { kept.withLock { $0 } }
  func load() async throws -> StoredSession { value }
  func save(_ stored: StoredSession) async throws { kept.withLock { $0 = stored } }
  func destroySecret(_: SessionEnd) async throws { kept.withLock { $0.secret = nil } }
}

/// Gives a busy machine time: whether a server answers within seconds is not what these tests are about.
struct PatientTimers: Timers {
  private let system = SystemTimers()
  var now: Double { system.now }

  func after(_ seconds: Double, _ action: @escaping @Sendable () -> Void) -> @Sendable () -> Void {
    let patience = [Reachability.patience, Reachability.probeTimeout, Reachability.doubtAgain].contains(seconds)
    return system.after(patience ? seconds * 20 : seconds, action)
  }
}

/// A core over `folder`, as the app wires it up to the coordinator. A new one over the same folder is the process starting
/// again; `stored` is what the session store would have kept.
final class Rig: Sendable {
  let folder: URL
  let db: CoreDatabase
  let cache: DatabaseServerCache
  let store: KeptSession
  let ended = Shared<[SessionEnd]>([])
  let logged = Shared<[String]>([])
  let sessions: SessionManager
  let foreground = LiveValue(false)
  let log: FileLog
  let wire: Wire
  let connection: ServerConnection
  let engine: SyncEngine
  let session: Session
  let server: SyncServer
  /// Told of every step of the engine, besides the faults.
  let onStep = Shared<@Sendable (String) async -> Void>({ _ in })
  let now = Shared<Int64>(1_767_225_600_000)
  let network = FakeNetwork()
  private let limits: SyncServer.Limits

  /// Signs `user` in unless `stored` has a session, and nobody when there is neither.
  init(
    _ folder: URL, _ address: String, user: String? = uuid("viewer"), stored: StoredSession = StoredSession(),
    store: KeptSession? = nil, durability: CoreDatabase.Durability = .none, faults: Faults = Faults(), limits: SyncServer.Limits = .init(), steps: Int = 3,
    timers: any Timers = PatientTimers(), errorPatience: Duration = .seconds(3)
  ) async throws {
    self.folder = folder
    self.limits = limits
    let db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path, durability: durability)
    self.db = db
    let cache = DatabaseServerCache(db)
    self.cache = cache
    let kept = store ?? KeptSession(stored)
    self.store = kept
    sessions = try await SessionManager.restore(
      kept, hooks: [clearSyncedData(db, cache), SessionEndHook { [ended] _, why in ended.change { $0.append(why) } }]
    ) { Issue.record($0) }
    log = FileLog(folder: folder.appendingPathComponent("log"), redactor: Redactor())
    wire = Wire(ClientIdentity(version: "5.12.0", deviceModel: "test"), log, nil, network, anchors: .init()) { _ in }
    connection = ServerConnection(
      sessions, wire, network, foreground: foreground, log: log, resolve: systemResolve, timers: timers, errorPatience: errorPatience,
      headers: { _ in [] }
    )
    engine = SyncEngine(
      db, now: { [now] in now.value }, zone: { .gmt }, steps: steps,
      faults: Faults(
        at: { [onStep] in
          await onStep.value($0)
          try await faults.at($0)
        }, inside: faults.inside
      )
    ) { [logged] level, text in logged.change { $0.append("\(level) \(text)") } }
    if let user, sessions.active == nil { try await Self.signIn(sessions, user, address) }
    session = sessions.active?.session ?? Session(account: AccountKey(userId: remoteId("nobody"), local: ""), generation: -1)
    server = SyncServer(connection, session, limits: limits) { [logged] level, text in logged.change { $0.append("\(level) \(text)") } }
  }

  @discardableResult
  static func signIn(_ sessions: any SessionPort, _ user: String, _ address: String, token: String = "token") async throws -> Session {
    let account = AccountKey(userId: try #require(RemoteId(user)), local: "here")
    return try await sessions.signIn(
      account, SessionSecret(endpoint: address, token: token, user: SignedInUser(name: "Viewer", email: "viewer@test.local"))
    )
  }

  func server(of session: Session) -> SyncServer { SyncServer(connection, session, limits: limits) { _, _ in } }

  /// The engine alone, without the coordinator around it.
  @discardableResult
  func sync() async throws -> SyncResult {
    let features = try? await server.features()
    let facts = try #require(SyncServerFacts.of(version: try await server.version(), features: features))
    return try await engine.sync(session, server, facts)
  }

  func tables() async throws -> J { try await CoreSyncTests.tables(db) }
  func rows(_ table: String) async throws -> [J] { try await tables()[table]?.items ?? [] }

  /// Of the assets, without the extension.
  func names() async throws -> [String] {
    try await rows("remote_asset").compactMap { $0["name"]?.string }.map { $0.hasSuffix(".jpg") ? String($0.dropLast(4)) : $0 }.sorted()
  }

  func isComplete() async throws -> Bool { try await db.read { [session] in try $0.isComplete(session) } }

  func close() async {
    wire.endAll()
    await db.close()
  }
}

/// A server and a rig in a folder of their own.
func rig(
  faults: Faults = Faults(), limits: SyncServer.Limits = .init(), steps: Int = 3, seconds: Double = 120,
  errorPatience: Duration = .seconds(3), _ body: @escaping @Sendable (SyncServerModel, Rig) async throws -> Void
) async throws {
  let server = try await SyncServerModel()
  server.set { $0.types = allTypes }
  let folder = Folder()
  let rig = try await Rig(folder.url, server.address, faults: faults, limits: limits, steps: steps, errorPatience: errorPatience)
  do {
    try await within(seconds) { try await body(server, rig) }
  } catch {
    await rig.close()
    server.stop()
    throw error
  }
  await rig.close()
  server.stop()
}

struct TookTooLong: Error {}

/// Fails instead of hanging.
func within<T: Sendable>(_ seconds: Double, _ body: @escaping @Sendable () async throws -> T) async throws -> T {
  try await withThrowingTaskGroup(of: T.self) { group in
    group.addTask { try await body() }
    group.addTask {
      try await Task.sleep(for: .seconds(seconds))
      throw TookTooLong()
    }
    defer { group.cancelAll() }
    guard let first = try await group.next() else { throw TookTooLong() }
    return first
  }
}

/// What `work` fails with; records an issue when it does not.
func failure<T>(_ work: () async throws -> T, sourceLocation: SourceLocation = #_sourceLocation) async -> (any Error)? {
  do {
    let value = try await work()
    Issue.record("\(value) instead of a failure", sourceLocation: sourceLocation)
    return nil
  } catch {
    return error
  }
}

func why(_ error: (any Error)?) -> String? { (error as? BrokenStream)?.why }

/// The repository's own files.
enum Repo {
  static let root = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
  static let fixtures = root.appendingPathComponent("gallery-android/fixtures/sync")

  static func json(_ path: String) -> J {
    (try? J(parsing: Data(contentsOf: root.appendingPathComponent(path)))) ?? .null
  }

  static func fixture(_ path: String) -> String {
    (try? String(contentsOf: fixtures.appendingPathComponent(path), encoding: .utf8)) ?? ""
  }
}
