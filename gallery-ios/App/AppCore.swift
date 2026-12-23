import CoreAPI
import CoreBackup
import CoreDB
import CoreHTTP
import CoreModel
import CoreREST
import CoreSync
import CoreDevice
import FeatureActions
import FeatureBackup
import FeatureCleanup
import FeatureLocked
import FeatureSettings
import Foundation
import GalleryPhotos
import GalleryStrings
import ShareHandOver
import HomeWidgets
import SessionEndSteps
import Synchronization
import UIKit
import WidgetKit

/// What there is before anything is read: the log, and whether a screen is up.
struct AppBase: Sendable {
  let redactor = Redactor()
  let log: FileLog
  /// Crashes, hangs and each day's numbers, as the system reports them later (MetricKit); shared with the log.
  let reports: SystemReports
  private let reporting: SystemReporting
  let network = SystemNetwork()
  let foreground = Foreground()
  let vault: KeychainVault
  /// The system's half of background backup: its tasks are registered before the app has finished launching.
  let system: SystemBackground
  /// Gallery's notifications as iOS shows them: their categories are registered before launching ends too.
  let notices: SystemNotices
  /// In the language of the app's start.
  let strings: Strings

  init(strings: Strings) {
    self.strings = strings
    system = SystemBackground(strings: strings)
    notices = SystemNotices(strings: strings)
    log = FileLog(folder: Self.folder.appendingPathComponent("log"), redactor: redactor)
    reports = SystemReports(folder: Self.folder.appendingPathComponent("log/system"), redactor: redactor)
    reporting = SystemReporting(reports)
    reporting.start()
    vault = KeychainVault(service: Bundle.main.bundleIdentifier ?? "gallery", group: Self.info("KeychainGroup"))
  }

  /// Not in the app group: the system ends a suspended app that holds a lock there.
  static let folder = URL.applicationSupportDirectory.appendingPathComponent("Gallery")
  /// Cleanup's pending marks, in no backup like the rest of the folder, and the account's: cleared at its end.
  static let cleanupFolder = folder.appendingPathComponent("cleanup")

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
  let log: FileLog
  let network: SystemNetwork
  /// The server's answers that outlive a request, such as its memories.
  let cache: DatabaseServerCache
  /// Favorites, archive, trash and the rest, asked of the server and written here.
  let mutations: SyncedMutations
  /// Photos of this device deleted by the actions, the locked folder and Free up space: behind
  /// `DeviceDeletionSwitch`, each copy read and the server asked first.
  let deviceDeletion: any DeviceDeletion
  let share: ShareFolder
  let downloads: PhotoDownloads
  /// The downloads for as long as the app runs: the Downloads page shows it, and what ends while the app is not in front is told
  /// in a notification. Asks for no permission: backup does.
  let downloadList: DownloadsModel
  let memories: LiveMemories
  /// Gallery's notifications: posted in the background runs and at each start in front, answered by `NoticeDelegate`.
  let notices: LiveNotices
  let backup: BackupEngine
  let system: SystemBackground
  let background: BackgroundBackup
  /// The locked folder: closed at every start, in the background and with the session.
  let locked: LiveLockedFolder
  /// Share extension and "Open in".
  let sharingParts: SharingParts
  /// See `SessionEndLater`.
  let endLater: SessionEndLater
  let shared: SharedUploads
  let shareGrants: ShareGrantKeeper
  /// The system's upload extension, off while upload keys are.
  let extensionUploads: ExtensionUploads
  let foreground: LiveValue<Bool>
  /// Nil without the app group, as in a build without signing.
  let widgets: HomeScreenWidgets?
  private let foregroundBackup: ForegroundBackup
  private let costs = NetworkCosts()
  /// Automatic URL switching.
  let addresses: AddressSwitcher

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
    let journal: Journal
    do {
      journal = try await Journal.open(path: database.appendingPathComponent("backup.sqlite").path)
    } catch {
      await db.close()
      throw error
    }
    let cache = DatabaseServerCache(db), caches = PictureCache()
    self.cache = cache
    self.log = log
    network = base.network
    // Made once the connection is: its hook is the session manager's from the start.
    let downloading = Slot<PhotoDownloads>(), handing = Slot<SystemBackgroundUploads>(), sharing = Slot<SharedUploads>()
    let extending = Slot<ExtensionUploads>()
    let sharingParts = SharingParts()
    self.sharingParts = sharingParts
    foreground = base.foreground.isUp
    let shelf = HomeScreenWidgets.folder().map { ShelfKeeper($0) }
    var clearShelf: (@Sendable () async throws -> Void)?
    if let shelf {
      clearShelf = {
        try await shelf.clear()
        WidgetCenter.shared.reloadAllTimelines()
      }
    }
    let endLater = SessionEndLater()
    self.endLater = endLater
    let hooks = sessionEndHooks(SessionEndParts(
      syncedData: clearSyncedData(db, cache), pictureFolder: PictureCache.folder, faceFolder: PictureCache.faces,
      pictures: { caches.filled }, cookies: cookies, downloads: { downloading.value }, journal: journal,
      handedOver: { handing.value }, cleanupMarks: AppBase.cleanupFolder, extensionUploads: { extending.value },
      sharing: endSharing(sharingParts.grants, sharingParts.inbox) { sharing.value },
      widgets: clearShelf, forgetPin: { account in Self.pinKeeper { "\(account.local)" }.forget() }, later: endLater
    )) + [clearAddresses(stored)]
    do {
      sessions = try await SessionManager.restore(store, hooks: hooks) { log.error("session", "end hook", $0) }
    } catch {
      // The next attempt, perhaps after everything was removed, opens it anew.
      await journal.close()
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
    // Looks at every start, with or without a screen, so background work needs no call of its own.
    addresses = AddressSwitcher(
      sessions, connection, stored, base.network, foreground: base.foreground.isUp, wifi: SystemWifi(), redactor: redactor, log: log
    )
    let facts = LiveServerFacts(sessions, link: connection.link, cache: cache) { connection.transport($0) }
    self.facts = facts
    sync = SyncCoordinator(
      sessions, connection, db, cache, foreground: base.foreground.isUp, zone: DeviceZone().zone, log: log,
      onServerChanged: { await facts.refresh() },
      // What the upload extension sent goes into the journal before the server's rows come.
      beforeSync: { _ in await extending.value?.absorb() }
    )
    signIn = ServerSignIn(sessions, store, other, stored, base.network, redactor, cookies)
    let appSettings = AppSettingsPort(DefaultsStore())
    self.appSettings = appSettings
    account = LiveAccount(
      sessions, link: connection.link, cache: cache, transport: { connection.transport($0) },
      download: { try await connection.picture($0, $1, query: $2, .thumbnail) }
    )
    library = Library(db, sessions, connection, appSettings, base)
    // What the account that ends found, opened into the app, or was told of in a notification is not the next one's.
    let rows = library.serverRows, opened = sharingParts.opened
    endLater.add(SessionEndHook { _, _ in
      rows.clear()
      opened.removeAll()
      await SystemDownloadNotices.removeDelivered()
    })
    let sessions = sessions, sync = sync
    let deviceDeletion = PhotoDeleter.checked(server: SessionCopyCheck(sessions.state) { connection.transport($0) })
    self.deviceDeletion = deviceDeletion
    mutations = SyncedMutations(
      sessions, connection, db, log: log, device: deviceDeletion, capabilities: { facts.state.value.capabilities },
      onChanged: { sync.request() }
    )
    let files: @Sendable () -> (any FileSource)? = {
      if case let .active(session) = sessions.state.value { ServerFiles(connection, session) } else { nil }
    }
    share = ShareFolder(URL.temporaryDirectory.appendingPathComponent("share"), device: PhotoExport(SystemPhotoReader()), log: log, source: files)
    share.sweep()
    let saved = SavedPhotos(library.device, SystemPhotoLibrary(), SystemPhotoReader())
    downloads = PhotoDownloads(
      AppBase.folder.appendingPathComponent("downloads"), saver: PhotoAdder(), log: log, onSaved: { _ = await saved.take($0) }
    ) { ServerFiles(connection, $0) }
    downloading.set(downloads)
    let made = downloads, said = base.strings
    downloadList = await MainActor.run { DownloadsModel(made, notices: SystemDownloadNotices(strings: said)) }
    memories = LiveMemories(
      sessions, link: connection.link, sync: sync, local: DatabaseMemories(db), cache: cache, transport: { connection.transport($0) },
      onProblem: { log.error("memories", $0, $1) }
    )
    caches.filled(by: library.pictures)
    let memories = memories, loader = library.loader, strings = base.strings
    widgets = shelf.map { HomeScreenWidgets($0, db, sessions, memories, loader, strings: strings, log: log) }
    var settings = SettingsTools(
      connection: DeviceConnectionSettings(stored, certificates, redactor) {
        connection.reconnect()
        other.reconnect()
      },
      log: LogBook(log, stored, reports: base.reports, about: AppBase.about), app: appSettings, pictures: library.caches
    )
    var noticeParts = LiveNotices.Parts(
      sessions: sessions, facts: facts.state, cache: cache, transport: { connection.transport($0) }, system: base.notices,
      times: { appSettings.value.noticeTimes }
    )
    noticeParts.log = { what, error in log.warning("notifications", what, error) }
    let notices = LiveNotices(noticeParts)
    self.notices = notices
    // Everything it posted goes with the session.
    endLater.add(notices.endHook())
    settings.notifications = .system(notices)
    settings.addresses = addresses
    settings.wifi = await MainActor.run { WifiAccess.system }
    settings.link = connection.link
    settings.sync = .app(
      db: db, database: database.appendingPathComponent("core.sqlite"), device: library.device, sync: sync, sessions: sessions,
      share: share, settings: appSettings
    )
    self.settings = settings

    // Backup: in front, handed to the system's session when the app is left, and in the system's background tasks.
    let uploads = SystemBackgroundUploads(
      (Bundle.main.bundleIdentifier ?? "gallery") + ".backup", connection, sessions, certificates, log: log
    )
    handing.set(uploads)
    var parts = BackupParts(
      sessions: sessions, connection: connection, facts: DatabaseBackupFacts(db), device: library.device,
      originals: DeviceOriginals(SystemPhotoLibrary(), SystemPhotoReader()), sync: sync, journal: journal,
      staging: Staging(AppBase.folder.appendingPathComponent("staging"), freeSpace: freeSpace), network: costs.cost
    )
    parts.handOver = HandOverParts(uploads, folder: AppBase.folder.appendingPathComponent("handed"), freeSpace: freeSpace)
    parts.log = { text, error in log.error("backup", text, error) }
    // What the upload extension's jobs send is theirs until their outcome, or a day.
    parts.elsewhere = { [jobs = sharingParts.uploadJobs] in jobs.pending($0, now: Int64(Date().timeIntervalSince1970 * 1000)) }
    let backup = BackupEngine(parts)
    self.backup = backup
    let background = BackgroundBackup(backup, sessions, library.device, sync, base.system, foreground: base.foreground.isUp)
    self.background = background
    system = base.system
    foregroundBackup = ForegroundBackup(backup, sessions, foreground: base.foreground.isUp) { await background.tookOver() }

    // The locked folder, with the vault's keychain service so that a fresh install and a reset wipe the kept PIN too.
    let locked = LiveLockedFolder(
      sessions, link: connection.link, mark: FileOpenMark(file: AppBase.folder.appendingPathComponent("locked-open")),
      transport: { connection.transport($0) }, log: { what, error in log.warning("locked", "\(what) failed", error) }
    )
    self.locked = locked
    // Re-locked in the background, as Flutter's page does when the app is paused.
    Task { for await up in base.foreground.isUp.values() where !up { locked.close() } }
    let app = Bundle.main.bundleIdentifier ?? "gallery", inbox = sharingParts.inbox, group = sharingParts.group
    let shared = SharedUploads(backup, inbox) { share, onEnded in
      group == nil ? nil : ShareSender(base: app, share: share, group: group, inbox: inbox, onEnded: { _ in onEnded() })
    }
    sharing.set(shared)
    self.shared = shared
    shareGrants = ShareGrantKeeper(ShareGrantKeeper.Parts(
      grants: sharingParts.grants, engine: backup, secret: { sessions.secret }, canSend: { group != nil && uploads.canSend($0) },
      headers: { stored.headers(for: $0) },
      language: { (UserDefaults.standard.persistentDomain(forName: app)?["AppleLanguages"] as? [String])?.first },
      // As the user's list of API keys shows it, before this install's part.
      name: "\(AppBase.name) uploads from \(AppBase.deviceModel.hasPrefix("iPad") ? "iPad" : "iPhone")"
    ))
    let extensionUploads = ExtensionUploads(ExtensionUploads.Parts(
      folder: sharingParts.uploadJobs, grants: sharingParts.grants, engine: backup, system: SystemUploadExtension(),
      takesRawUploads: { facts.state.value.features?.rawUpload }, token: { try await SystemPhotoLibrary().token() }
    ))
    extending.set(extensionUploads)
    self.extensionUploads = extensionUploads
    library.start(connection.link, appSettings)
    await backup.start()
    background.start()
    foregroundBackup.start()
    base.system.attach(background)
    base.system.noticesFollow { appSettings.value }
    let widgets = widgets
    widgets?.start(foreground: base.foreground.isUp)
    // The widgets' photos and Gallery's notifications, side by side in each refresh and processing run.
    background.alsoRun { _ in
      async let pictures: Void = widgets?.refreshInBackground() ?? ()
      await notices.run()
      await pictures
    }
    // At each start in front, at each sign-in, and once the server is known to have them: whichever comes last runs.
    Task { for await up in base.foreground.isUp.values() where up { await notices.run() } }
    Task { for await state in sessions.state.values() { if case .active = state { await notices.run() } } }
    Task {
      for await now in facts.state.values() where now.capabilities.contains(.galleryNotifications) {
        await notices.run()
        break
      }
    }
    NoticeDelegate.shared.connect(notices)
    AppDelegate.connect(uploads)
    AppDelegate.connect(shared)
    if case let .active(session) = sessions.state.value { Task { [downloads] in await downloads.begin(session) } }
    Task { @MainActor [downloadList] in await downloadList.run() }
    NoticeAsking.run(self)
  }
}

extension AppCore {
  /// Moves when something the upload extension depends on may have changed: a complete sync, the server's features, backup's
  /// standing (on, off, network).
  func extensionMoves() -> AsyncStream<Void> {
    let (moves, move) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
    let synced = Mutex<Int64?>(nil), standing = Mutex<String?>(nil)
    let sync = sync, facts = facts, backup = backup
    Task {
      for await status in sync.status.values() where synced.withLock({ $0 != status.completedAt }) {
        synced.withLock { $0 = status.completedAt }
        move.yield()
      }
    }
    Task { for await _ in facts.state.values() { move.yield() } }
    Task {
      for await status in backup.status.values() {
        let now = status.map { "\(String(describing: $0.reason)) \(String(describing: $0.photos)) \(String(describing: $0.videos))" }
        if standing.withLock({ $0 == now }) { continue }
        standing.withLock { $0 = now }
        move.yield()
      }
    }
    return moves
  }

  /// The account's PIN for Face ID, in the vault's keychain service and group, so that a fresh install and a reset wipe
  /// it too. `reason` is what the system's question says.
  static func pinKeeper(
    reason: @escaping @Sendable () -> String = { "" }, account: @escaping @Sendable () -> String?
  ) -> KeychainPinKeeper {
    KeychainPinKeeper(service: Bundle.main.bundleIdentifier ?? "gallery", group: AppBase.info("KeychainGroup"), account: account, reason: reason)
  }
}

/// Something made after the hooks that need it, which the session manager takes at its start.
final class Slot<Value: Sendable>: Sendable {
  private let held = Mutex<Value?>(nil)
  var value: Value? { held.withLock { $0 } }
  func set(_ value: Value) { held.withLock { $0 = value } }
}
