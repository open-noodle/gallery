import CoreAPI
@testable import CoreBackup
import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import CoreSync
import Foundation
import HomeWidgets
import SessionEndSteps
import ShareHandOver
import Synchronization
import Testing

/// The whole list of a session's end, with real parts on temporary files, run by the real session manager. Each step's own
/// tests are next to it; these say that every step is in the list, and what each kind of end clears of the account (Android
/// 4.4, rule 9).
@Suite(.timeLimit(.minutes(1)))
struct SessionEndStepsTests {
  /// What each end leaves of what the account had. Only backup's switch tells them apart: after a 401 it stays on for the same
  /// account to resume (`SessionEnd.clears`).
  struct Left: Equatable, CustomStringConvertible {
    var syncedRows = false
    var serverCache = false
    var pictures = false
    var faces = false
    var cookies = false
    var downloads = false
    var backupOn = false
    var cleanupMarks = false
    var shareGrant = false
    var shareKey = false
    var shared = false
    var widgetWishes = false
    var pin = false
    /// Never cleared: the user's choices and the device's own.
    var backupChoices = true
    var deviceRows = true
    var widgetLanguage = true

    var description: String {
      Mirror(reflecting: self).children.map { "\($0.label ?? "?")=\($0.value)" }.joined(separator: " ")
    }
  }

  static let truth: [SessionEnd: Left] = [
    .signedOut: Left(),
    .replaced: Left(),
    .expired: Left(backupOn: true),
  ]

  @Test(arguments: SessionEnd.allCases)
  func eachEndClearsWhatItSaysAndKeepsTheRest(_ end: SessionEnd) async throws {
    let rig = try await Rig()
    let session = try await rig.sessions.signIn(Rig.alice, Rig.secret)
    try await rig.fill(Rig.alice)
    switch end {
    case .signedOut: try await rig.sessions.signOut()
    case .expired: await rig.sessions.onUnauthorized(session, fromVerifiedServer: true)
    case .replaced: _ = try await rig.sessions.signIn(Rig.bob, Rig.secret)
    }
    #expect(rig.failures.value.isEmpty)
    #expect(try await rig.left(Rig.alice) == Self.truth[end])
    #expect(rig.events.value == Rig.steps(Rig.alice), "every step that is asked for a part ran once, in the list's order")
    #expect(rig.store.value.unfinished == nil, "the end is done")
    await rig.close()
  }

  /// What is made after the session manager joins its end, before the next account can sign in, and one part that fails stops
  /// none of the others.
  @Test func whatJoinsLaterIsClearedAtTheEndTooBeforeTheNextAccount() async throws {
    let rig = try await Rig()
    _ = try await rig.sessions.signIn(Rig.alice, Rig.secret)
    struct Cannot: Error {}
    let events = rig.events
    rig.later.add(SessionEndHook { account, _ in events.withLock { $0.append("later \(account.local)") } })
    rig.later.add(SessionEndHook { _, _ in throw Cannot() })
    rig.later.add(SessionEndHook { _, _ in events.withLock { $0.append("after the one that failed") } })
    _ = try? await rig.sessions.signIn(Rig.bob, Rig.secret)
    #expect(Array(rig.events.value.suffix(2)) == ["later a", "after the one that failed"])
    #expect(rig.failures.value.count == 1)
    #expect(rig.store.value.unfinished == UnfinishedEnd(Rig.alice, .replaced), "and nobody is signed in before it worked")
    await rig.close()
  }

  /// One step that cannot clear stops none of the others; the end stays unfinished and runs again at the next start.
  @Test func aFailingStepStopsNoneOfTheOthersAndRunsAgainAtTheNextStart() async throws {
    let rig = try await Rig()
    _ = try await rig.sessions.signIn(Rig.alice, Rig.secret)
    try await rig.fill(Rig.alice)
    rig.vault.failsDelete.withLock { $0 = true }
    try await rig.sessions.signOut()
    #expect(rig.failures.value.count == 1)
    var others = try await rig.left(Rig.alice)
    #expect(others.cookies, "the step that failed")
    others.cookies = false
    #expect(others == Left(), "every other step cleared")
    #expect(rig.store.value.unfinished == UnfinishedEnd(Rig.alice, .signedOut))

    rig.vault.failsDelete.withLock { $0 = false }
    rig.events.withLock { $0 = [] }
    _ = try await SessionManager.restore(rig.store, hooks: rig.hooks) { error in Issue.record(error) }
    #expect(try await rig.left(Rig.alice) == Left())
    #expect(rig.events.value == Rig.steps(Rig.alice), "all of them again: each may run twice for the same end")
    #expect(rig.store.value.unfinished == nil)
    await rig.close()
  }
}

/// The app's parts, each on its own temporary file or folder, and fakes only where the real one needs the system.
final class Rig: Sendable {
  static let alice = AccountKey(userId: RemoteId("00000000-0000-4000-8000-00000000000a")!, local: "a")
  static let bob = AccountKey(userId: RemoteId("00000000-0000-4000-8000-00000000000b")!, local: "b")
  static let secret = SessionSecret(endpoint: "https://photos.test/api", token: "token", user: .init(name: "Alice", email: "alice@test.local"))

  /// What the steps that are asked for a part record, in the list's order.
  static func steps(_ account: AccountKey) -> [String] {
    ["pictures", "downloads", "handed over", "cancel 0", "extension uploads", "shared", "widgets", "pin \(account.local)"]
  }

  let folder: URL
  let db: CoreDatabase
  let cache: DatabaseServerCache
  let journal: Journal
  /// The cookies', and the share extension's in a keychain group of its own.
  let vault = Vault(), shareVault = Vault()
  let cookies: ProxyCookies
  let downloads: PhotoDownloads
  let grants: ShareGrants
  let inbox: ShareInbox
  let shelf: ShelfFolder
  let store = Store()
  let events = Shared<[String]>([])
  let failures = Shared<[String]>([])
  let hooks: [SessionEndHook]
  let sessions: SessionManager
  let pins = Shared<Set<String>>([])
  let later = SessionEndLater()

  var pictures: URL { folder.appendingPathComponent("pictures") }
  var faces: URL { pictures.appendingPathComponent("faces") }
  var cleanup: URL { folder.appendingPathComponent("cleanup") }

  init() async throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("session-end-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    self.folder = folder
    db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path)
    cache = DatabaseServerCache(db)
    journal = try await Journal.open(path: folder.appendingPathComponent("backup.sqlite").path)
    cookies = ProxyCookies(vault)
    downloads = PhotoDownloads(
      folder.appendingPathComponent("downloads"), saver: Saver(), log: Quiet(), onSaved: { _ in }, source: { _ in fatalError("no file is fetched") }
    )
    grants = ShareGrants(file: folder.appendingPathComponent("share-grant.json"), vault: shareVault)
    inbox = ShareInbox(folder.appendingPathComponent("Share"))
    shelf = ShelfFolder(folder.appendingPathComponent("widgets"))
    let events = events, pins = pins, failures = failures, downloads = downloads
    let record: @Sendable (String) -> Void = { name in events.withLock { $0.append(name) } }
    hooks = sessionEndHooks(SessionEndParts(
      syncedData: clearSyncedData(db, cache), pictureFolder: folder.appendingPathComponent("pictures"),
      faceFolder: folder.appendingPathComponent("pictures/faces"), pictures: { record("pictures"); return nil }, cookies: cookies,
      downloads: { record("downloads"); return downloads }, journal: journal,
      handedOver: { record("handed over"); return Handed(record) }, cleanupMarks: folder.appendingPathComponent("cleanup"),
      extensionUploads: { record("extension uploads"); return nil }, sharing: endSharing(grants, inbox) { record("shared"); return nil },
      widgets: { [keeper = ShelfKeeper(shelf)] in try await keeper.clear(); record("widgets") },
      forgetPin: { account in
        record("pin \(account.local)")
        _ = pins.withLock { $0.remove(account.local) }
      },
      later: later
    ))
    sessions = try await SessionManager.restore(store, hooks: hooks) { error in failures.withLock { $0.append("\(error)") } }
  }

  /// Something of every kind the account has on the device.
  func fill(_ account: AccountKey) async throws {
    try await db.write { sql in
      try sql.execute("INSERT INTO sync_ack (type, ack, sent) VALUES ('AssetV1', 'ack', 0)")
      try sql.execute("INSERT INTO device_album (id, name, kind) VALUES ('album', 'Camera', 'user')")
    }
    try await cache.write(account, "memories", "[]")
    for place in [pictures.appendingPathComponent("squares"), faces, cleanup, downloadsHome(account), inbox.folder(UUID().uuidString)] {
      try FileManager.default.createDirectory(at: place, withIntermediateDirectories: true)
      try Data("x".utf8).write(to: place.appendingPathComponent("file"))
    }
    try vault.write("cookies", Data("[]".utf8))
    try await journal.choose(account, BackupSettings(isOn: true, syncAlbums: true))
    let grant = ShareGrant(
      account: account, generation: 1, endpoint: "https://photos.test", server: "photos.test", user: "alice", deviceId: "device", language: nil
    )
    try grants.write(grant, key: ShareKey(id: "k", secret: "upload-only", headers: []))
    try shelf.wish(RemoteId("00000000-0000-4000-8000-0000000000a1")!, now: Int64(Date().timeIntervalSince1970 * 1000))
    try JSONEncoder().encode("de").write(to: shelf.url.appendingPathComponent("language.json"))
    _ = pins.withLock { $0.insert(account.local) }
  }

  func left(_ account: AccountKey) async throws -> SessionEndStepsTests.Left {
    let files = FileManager.default
    let rows = try await db.read { sql in
      (
        try sql.single("SELECT count(*) FROM sync_ack") { $0.long(0) } ?? 0,
        try sql.single("SELECT count(*) FROM device_album") { $0.long(0) } ?? 0
      )
    }
    let settings = try await journal.settings(account)
    return SessionEndStepsTests.Left(
      syncedRows: rows.0 > 0, serverCache: try await cache.read(account, "memories") != nil,
      pictures: files.fileExists(atPath: pictures.path), faces: files.fileExists(atPath: faces.path),
      cookies: try vault.read("cookies") != nil, downloads: files.fileExists(atPath: downloadsHome(account).path),
      backupOn: settings.isOn, cleanupMarks: files.fileExists(atPath: cleanup.path), shareGrant: grants.grant() != nil,
      shareKey: grants.anyKey() != nil, shared: !((try? files.contentsOfDirectory(atPath: inbox.root.path)) ?? []).isEmpty,
      widgetWishes: !shelf.wishes().isEmpty, pin: pins.withLock { $0.contains(account.local) }, backupChoices: settings.syncAlbums,
      deviceRows: rows.1 > 0, widgetLanguage: shelf.language() == "de"
    )
  }

  /// Where `PhotoDownloads` keeps an account's files.
  func downloadsHome(_ account: AccountKey) -> URL {
    folder.appendingPathComponent("downloads").appendingPathComponent("\(account.userId)-\(account.local)")
  }

  func close() async {
    await journal.close()
    await db.close()
    try? FileManager.default.removeItem(at: folder)
  }
}

final class Shared<Value: Sendable>: Sendable {
  private let held: Mutex<Value>
  init(_ value: Value) { held = Mutex(value) }
  var value: Value { held.withLock { $0 } }
  func withLock<T>(_ body: (inout Value) -> T) -> T { held.withLock { body(&$0) } }
}

final class Vault: SecretVault {
  private let items = Mutex<[String: Data]>([:])
  let failsDelete = Shared(false)
  func read(_ name: String) throws -> Data? { items.withLock { $0[name] } }
  func write(_ name: String, _ value: Data) throws { items.withLock { $0[name] = value } }
  func delete(_ name: String) throws {
    if failsDelete.value { throw CocoaError(.fileWriteNoPermission) }
    _ = items.withLock { $0.removeValue(forKey: name) }
  }
  func wipe() throws { items.withLock { $0 = [:] } }
}

final class Store: SessionStore {
  private let kept = Shared(StoredSession())
  var value: StoredSession { kept.value }
  func load() async throws -> StoredSession { value }
  func save(_ stored: StoredSession) async throws { kept.withLock { $0 = stored } }
  func destroySecret(_: SessionEnd) async throws { kept.withLock { $0.secret = nil } }
}

/// The system's background session: what was cancelled.
private struct Handed: BackgroundUploads {
  let record: @Sendable (String) -> Void
  init(_ record: @escaping @Sendable (String) -> Void) { self.record = record }
  func canSend(_ session: Session) -> Bool { false }
  func start(_ session: Session, id: String, path: [String], headers: [(String, String)], file: URL, onAnyNetwork: Bool) async throws -> Bool {
    false
  }
  func running() async -> [String: Int64] { [:] }
  func cancel(_ ids: Set<String>) async { record("cancel \(ids.count)") }
  func events() -> AsyncStream<BackgroundEvent> { AsyncStream { $0.finish() } }
  func settled(_ id: String) {}
}

private struct Saver: PhotoSaver {
  func mayAdd() async -> Bool { false }
  func save(_ media: SavedMedia, name: String) async throws -> DeviceKey? { nil }
}

private struct Quiet: AppLog {
  func write(_ level: LogLevel, _ tag: String, _ message: String, _ error: (any Error)?) {}
  func setLevel(_ level: LogLevel) {}
  func read(limit: Int) async -> [String] { [] }
  func export(about: [String]) async -> Data { Data() }
  func clear() async {}
}
