import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import CoreSync
import FeatureSettings
import Foundation
import UIKit

/// What there is before anything is read: the log, and whether a screen is up.
struct AppBase: Sendable {
  let redactor = Redactor()
  let log: FileLog
  let network = SystemNetwork()
  let foreground = Foreground()
  let vault: KeychainVault

  init() {
    log = FileLog(folder: Self.folder.appendingPathComponent("log"), redactor: redactor)
    vault = KeychainVault(service: Bundle.main.bundleIdentifier ?? "gallery", group: Self.info("KeychainGroup"))
  }

  /// Not in the app group: the system ends a suspended app that holds a lock there (spec 2.9).
  static let folder = URL.applicationSupportDirectory.appendingPathComponent("Gallery")

  static func info(_ key: String) -> String? { Bundle.main.object(forInfoDictionaryKey: key) as? String }
  static let version = info("CFBundleShortVersionString") ?? "0"
  static let name = info("CFBundleDisplayName") ?? "Gallery"
  /// The Gallery version this app speaks.
  static let speaks = info("GalleryVersion").flatMap { ServerVersion($0) } ?? ServerVersion(0, 0, 0)
  /// And the Immich it is based on, which a stock server is compared with.
  static let spoken = SpokenVersions(
    gallery: speaks, immich: info("ImmichVersion").flatMap { ServerVersion($0) } ?? ServerVersion(0, 0, 0)
  )

  /// As the Flutter app names it, such as "iPhone17,1".
  static let deviceModel: String = {
    var system = utsname()
    uname(&system)
    let machine = withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    return ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] ?? machine
  }()

  static func about() -> [String] {
    [
      "app \(Bundle.main.bundleIdentifier ?? "?") \(version) (\(info("CFBundleVersion") ?? "?"))",
      "device \(deviceModel), \(ProcessInfo.processInfo.operatingSystemVersionString)",
    ]
  }

  /// Everything of the app, as after installing it: the database, the session and the log are in its folder, pictures in the
  /// caches.
  func clear() throws {
    if let id = Bundle.main.bundleIdentifier { UserDefaults.standard.removePersistentDomain(forName: id) }
    try InstallMarker.clear(vault, folders: [Self.folder, .cachesDirectory, .temporaryDirectory])
  }
}

/// What needs the disk and the keychain to come up. No network is involved.
final class AppCore: Sendable {
  let sessions: SessionManager
  let connection: ServerConnection
  let facts: LiveServerFacts
  let db: CoreDatabase
  let sync: any SyncStatusPort
  let signIn: any SignIn
  let settings: SettingsTools
  let appSettings: AppSettingsPort
  let account: any Account
  let library: Library

  init(_ base: AppBase) async throws {
    let log = base.log, vault = base.vault, redactor = base.redactor
    let folder = AppBase.folder.appendingPathComponent("connection")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    var outOfBackups = URLResourceValues()
    outOfBackups.isExcludedFromBackup = true
    var all = AppBase.folder
    try all.setResourceValues(outOfBackups)
    try InstallMarker.check(folder.appendingPathComponent("installed"), vault)

    let problem: @Sendable (any Error) -> Void = { log.error("storage", "cannot be read", $0) }
    let stored = try NetworkSettings(vault, onProblem: problem)
    let certificates = ClientCertificates(vault, stored, onProblem: problem)
    let cookies = ProxyCookies(vault, onProblem: problem)
    let store = DeviceSessionStore(file: folder.appendingPathComponent("session.json"), vault: vault, log: log)
    let database = AppBase.folder.appendingPathComponent("database")
    try CoreDatabase.prepareFolder(database)
    let db = try await CoreDatabase.open(path: database.appendingPathComponent("core.sqlite").path)
    self.db = db
    let cache = DatabaseServerCache(db), caches = PictureCache()
    let hooks = [clearSyncedData(db, cache), caches.hook, SessionEndHook { _, _ in try cookies.clear() }]
    do {
      sessions = try await SessionManager.restore(store, hooks: hooks) { log.error("session", "end hook", $0) }
    } catch {
      // The next attempt, perhaps after everything was removed, opens it anew.
      await db.close()
      throw error
    }
    if let secret = sessions.secret {
      redactor.remember(secret.token)
      if let url = ServerURL(secret.endpoint) { redactor.remember(url) }
    }
    let identity = ClientIdentity(version: AppBase.version, deviceModel: AppBase.deviceModel)
    let wire = Wire(identity, log, certificates, base.network), other = wire.another()
    let connection = ServerConnection(
      sessions, wire, base.network, foreground: base.foreground.isUp, log: log, cookies: cookies,
      headers: { stored.headers(for: $0) }, onServer: { try? store.link($0, $1) }
    )
    self.connection = connection
    let facts = LiveServerFacts(sessions, link: connection.link, cache: cache) { connection.transport($0) }
    self.facts = facts
    sync = SyncCoordinator(
      sessions, connection, db, cache, foreground: base.foreground.isUp, zone: DeviceZone().zone, log: log,
      onServerChanged: { await facts.refresh() }
    )
    signIn = ServerSignIn(sessions, store, other, stored, base.network, redactor, cookies)
    let appSettings = AppSettingsPort(DefaultsStore())
    self.appSettings = appSettings
    account = LiveAccount(
      sessions, link: connection.link, cache: cache, transport: { connection.transport($0) },
      download: { try await connection.picture($0, $1, query: $2, .thumbnail) }
    )
    library = Library(db, sessions, connection, appSettings, base)
    caches.filled(by: library.pictures)
    settings = SettingsTools(
      connection: DeviceConnectionSettings(stored, certificates, redactor) {
        connection.reconnect()
        other.reconnect()
      },
      log: LogBook(log, stored, about: AppBase.about), app: appSettings, pictures: library.caches
    )
    library.start(connection.link, appSettings)
  }
}
