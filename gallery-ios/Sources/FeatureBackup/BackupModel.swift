import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import Observation

/// What the device says and does for backup's screens, which the core does not know of.
public protocol BackupDevice: Sendable {
  var facts: LiveValue<SystemFacts> { get }
  /// Reads again what may have changed in the Settings app.
  func refresh() async
  /// The app's page in the Settings app.
  func openSettings()
  func askForNotices() async
}

/// What the backup screens work on.
public struct BackupPorts: Sendable {
  public let backup: any Backup
  public let background: any BackgroundBackups
  public let catalog: any DeviceCatalog
  public let links: any ServerLinks
  public let sessions: any SessionPort
  public let device: any BackupDevice
  /// Device albums to server albums. Nil: the option is not offered.
  public let albumSync: (any DeviceAlbumSync)?
  /// Epoch milliseconds.
  public let now: @Sendable () -> Int64
  /// Whether new photos go while the app is closed.
  public let closed: LiveValue<UploadExtensionState>
  /// Deletes from this device what the server deleted, only what was offered and only after the system asked.
  /// Without one nothing is deleted.
  public let deletedOnServer: any DeletedOnServerRemoval
  /// A device photo's picture, its shorter side about `side` pixels; nil: none.
  public let thumbnail: @Sendable (RowKey, Int) async -> CGImage?
  /// What Free up space offers. Nil, or without deletion of photos of this device, it is not shown.
  public let freeUp: (any FreeUpSource)?
  public let deviceDeletion: any DeviceDeletion
  /// Where Free up space keeps its choices; nil: for as long as the screens last.
  public let settings: AppSettingsPort?

  public init(
    backup: any Backup, background: any BackgroundBackups, catalog: any DeviceCatalog, links: any ServerLinks,
    sessions: any SessionPort, device: any BackupDevice, albumSync: (any DeviceAlbumSync)? = nil,
    now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
    closed: LiveValue<UploadExtensionState> = .fixed(.none),
    deletedOnServer: any DeletedOnServerRemoval = NoDeletedOnServerRemoval(),
    thumbnail: @escaping @Sendable (RowKey, Int) async -> CGImage? = { _, _ in nil },
    freeUp: (any FreeUpSource)? = nil, deviceDeletion: any DeviceDeletion = NoDeviceDeletion(), settings: AppSettingsPort? = nil
  ) {
    self.settings = settings
    self.freeUp = freeUp
    self.deviceDeletion = deviceDeletion
    self.deletedOnServer = deletedOnServer
    self.thumbnail = thumbnail
    self.closed = closed
    self.backup = backup
    self.background = background
    self.catalog = catalog
    self.links = links
    self.sessions = sessions
    self.device = device
    self.albumSync = albumSync
    self.now = now
  }
}

/// The groups of photos that are not simply backed up.
public enum BackupGroup: String, CaseIterable, Hashable, Sendable {
  case failed, waiting, inCloud, confirming, kept, trash, keptOff, shared, unsupported

  static func of(_ photo: StandingPhoto) -> BackupGroup? {
    switch photo.standing {
    case .backedUp, .backedUpNotCheckable: return nil
    case .confirming: return .confirming
    case .inServerTrash: return .trash
    case .keptAsDuplicate: return .kept
    case .keptOff: return .keptOff
    case .unreadable: return .failed
    // On a card of their own.
    case .noMotion: return nil
    case .shared: return .shared
    case .notSupported: return .unsupported
    case .waiting:
      switch photo.reason {
      case .inCloud, .noSpace: return .inCloud
      case .unreadable, .changed, .cloud, .tooLarge, .rejected, .failed: return .failed
      case .next, .video, .hashing, .noRoom, nil: return .waiting
      }
    }
  }
}

/// How many of each group there are, from the totals.
func count(_ group: BackupGroup, _ totals: BackupTotals) -> Int {
  switch group {
  case .failed: totals.troubled
  case .waiting: max(0, totals.waiting - totals.failingInAll - totals.inCloud)
  case .inCloud: totals.inCloud
  case .confirming: totals.confirming
  case .kept: totals.keptAsDuplicate
  case .trash: totals.inServerTrash
  case .keptOff: totals.keptOff
  case .shared: totals.shared
  case .unsupported: totals.notSupported
  }
}

/// How a restore from the server's trash ended, for the toast that says so.
public enum RestoreOutcome: Hashable, Sendable {
  case restored(Int)
  /// `away`: the server could not be reached.
  case failed(away: Bool)
}

/// How deleting photos the server deleted from this device ended, for the toast that says so.
public struct DeviceDeletionOutcome: Hashable, Sendable {
  public var deleted = 0
  /// Changed since, gone, unreadable, or declined.
  public var kept = 0
  /// The user said no to the system's question.
  public var declined = false
  /// Nothing could be read.
  public var failed = false
}

/// How the user's choice to keep photos off the server, or to let them be uploaded again, ended.
public enum ChoiceOutcome: Hashable, Sendable {
  case keptOff(Int)
  case allowed(Int)
  /// Live Photos whose motion cannot be read go without it.
  case withoutMotion(Int)
  /// Tried again now.
  case retried(Int)
  case failed
}

/// What restoring these photos brings back from the server's trash: each asset once, as a duplicate kept instead may stand for
/// several photos.
func trashedAssets(_ photos: [StandingPhoto]) -> [RemoteId] {
  var seen = Set<RemoteId>()
  return photos.compactMap { $0.trashed?.id }.filter { seen.insert($0).inserted }
}

/// Checking every photo goes on when its page is left, and ends with the session.
public enum VerifyState: Sendable {
  case idle
  case running(checked: Int?)
  case done(VerifyResult)
  case refused(BackupReason)
}

/// The last pass of album sync in this screen.
public enum AlbumSyncState: Hashable, Sendable {
  case idle, running
  case done(AlbumSyncResult)
  case refused(BackupReason)
  /// `away`: the server could not be reached.
  case failed(away: Bool)
}

/// The backup screens' state, kept true by following the core.
@MainActor @Observable
public final class BackupModel {
  public private(set) var situation = Situation()
  public private(set) var system = SystemFacts()
  public private(set) var settings: BackupSettings?
  /// Photos that others share with the user are left out. Nil while that is not known.
  public private(set) var skipsShared: Bool?
  public private(set) var verify = VerifyState.idle
  public private(set) var begun: BackUpNowBegun?
  public private(set) var hasFailed = false
  public private(set) var albumSync = AlbumSyncState.idle
  /// The upload extension's line, if it has one.
  public private(set) var closed = UploadExtensionState.none

  @ObservationIgnored let ports: BackupPorts
  @ObservationIgnored private var verifying: Task<Void, Never>?
  /// Free up space: its choices are kept in the app's settings.
  @ObservationIgnored public let freeUp: FreeUpModel

  public init(_ ports: BackupPorts) {
    self.ports = ports
    freeUp = FreeUpModel(source: ports.freeUp, deletion: ports.deviceDeletion, now: ports.now, kept: ports.settings)
  }

  public var said: Said { say(situation) }
  public var problems: [Problem] { problemsOf(situation, system) }
  public var account: AccountKey? { if case let .active(session) = ports.sessions.state.value { session.account } else { nil } }

  /// Until it is cancelled.
  public func follow() async {
    async let status: Void = followStatus()
    async let index: Void = followIndex()
    async let hashing: Void = followHashing()
    async let link: Void = followLink()
    async let report: Void = followReport()
    async let facts: Void = followFacts()
    async let sessions: Void = followSessions()
    async let closed: Void = followClosed()
    await ports.device.refresh()
    _ = await (status, index, hashing, link, report, facts, sessions, closed)
  }

  private func followStatus() async {
    for await status in ports.backup.status.values() {
      latest = status
      showStatus()
    }
    askAgain?.cancel()
  }

  /// The engine's last word, and what keeps the page still between two uploads (`BetweenUploads`).
  @ObservationIgnored private var latest: BackupStatus?
  @ObservationIgnored private var between = BetweenUploads()
  @ObservationIgnored private var askAgain: Task<Void, Never>?

  /// `due`: the hold this asks again for has ended, whatever a clock that stands still says.
  private func showStatus(due: Int64 = 0) {
    askAgain?.cancel()
    askAgain = nil
    let now = max(ports.now(), due)
    guard let latest else {
      situation.status = nil
      return tick()
    }
    let (status, at) = between.show(latest, now: now)
    situation.status = status
    tick()
    if let at {
      askAgain = Task { @MainActor [weak self] in
        try? await Task.sleep(for: .milliseconds(max(0, at - now)))
        if !Task.isCancelled { self?.showStatus(due: at) }
      }
    }
  }

  private func followIndex() async { for await index in ports.catalog.index.values() { situation.index = index } }
  private func followHashing() async { for await hashing in ports.catalog.hashing.values() { situation.hashing = hashing } }
  private func followLink() async { for await link in ports.links.link.values() { situation.link = link } }
  private func followReport() async { for await report in ports.background.report.values() { situation.report = report } }
  private func followFacts() async { for await facts in ports.device.facts.values() { system = facts } }
  private func followClosed() async { for await state in ports.closed.values() { closed = state } }

  private func followSessions() async {
    for await _ in ports.sessions.state.values() {
      verifying?.cancel()
      verify = .idle
      await readSettings()
      await followAlbums()
      followShared()
    }
    albumsTask?.cancel()
    sharedTask?.cancel()
  }

  private var sharedTask: Task<Void, Never>?

  private func followShared() {
    sharedTask?.cancel()
    skipsShared = nil
    guard let account else { return }
    let backup = ports.backup
    sharedTask = Task { @MainActor [weak self] in
      do {
        for try await skips in backup.skipsShared(account) { self?.skipsShared = skips }
      } catch {
        if !Task.isCancelled { self?.hasFailed = true }
      }
    }
  }

  private var albumsTask: Task<Void, Never>?

  private func followAlbums() async {
    albumsTask?.cancel()
    let ports = ports, account = account
    albumsTask = Task { @MainActor [weak self] in
      do {
        for try await albums in ports.catalog.albums(account) { self?.situation.albums = albums }
      } catch {
        if !Task.isCancelled { self?.hasFailed = true }
      }
    }
  }

  private func tick() {
    situation.now = ports.now()
    situation.settings = settings
  }

  private func readSettings() async {
    guard let account else { return settings = nil }
    settings = try? await ports.backup.settings(account)
    situation.settings = settings
  }

  // What the user does

  public func choose(_ new: BackupSettings) async {
    guard let account else { return }
    let before = settings
    settings = new
    situation.settings = new
    do {
      try await ports.backup.choose(account, new)
    } catch {
      settings = before
      situation.settings = before
      hasFailed = true
    }
  }

  /// Whether photos that others share with the user are left out.
  public func skipShared(_ skip: Bool) async {
    guard let account else { return }
    let before = skipsShared
    skipsShared = skip
    do {
      try await ports.backup.skipShared(account, skip)
    } catch {
      skipsShared = before
      hasFailed = true
    }
  }

  // Device albums to server albums

  /// The server is out of reach: what needs it is disabled, and says so.
  public var isAway: Bool {
    if situation.link?.offline == true { return true }
    switch situation.status?.reason {
    case .offline, .serverUnreachable, .notThisServer, .networkNotApproved, .localNetworkNotAllowed: return true
    default: return false
    }
  }

  /// As Flutter's switch: turning it on makes the albums at once.
  public func syncAlbums(_ isOn: Bool) async {
    var new = settings ?? BackupSettings()
    new.syncAlbums = isOn
    await choose(new)
    if isOn, settings?.syncAlbums == true { await runAlbumSync(organize: false) }
  }

  /// "Organize now".
  public func organizeAlbums() async { await runAlbumSync(organize: true) }

  /// The album choice was left: new choices get their albums, as Flutter does when its page is popped.
  public func albumsChosen() async {
    if settings?.syncAlbums == true, !isAway { await runAlbumSync(organize: false) }
  }

  private func runAlbumSync(organize: Bool) async {
    guard let port = ports.albumSync else { return }
    if case .running = albumSync { return }
    albumSync = .running
    let outcome = organize ? await port.organize() : await port.link()
    albumSync = switch outcome {
    case let .done(result): .done(result)
    case let .notPossible(reason): .refused(reason)
    case let .failed(error): .failed(away: isAboutTheServer(error))
    }
  }

  private func isAboutTheServer(_ error: AppError) -> Bool {
    switch error {
    case .offline, .unreachable, .localNetworkNotAllowed, .unverifiedNetwork: true
    default: false
    }
  }

  public func turnOn(_ isOn: Bool) async {
    var new = settings ?? BackupSettings()
    new.isOn = isOn
    await choose(new)
  }

  public func backUpNow() async { begun = await ports.background.backUpNow() }

  public func retryFailed() async {
    do {
      try await ports.backup.retryFailed()
    } catch {
      hasFailed = true
    }
  }

  public func tryNow() async {
    _ = await ports.links.check()
    await retryFailed()
  }

  /// Nothing when it is under way.
  public func startVerify() {
    if case .running = verify { return }
    verify = .running(checked: nil)
    let backup = ports.backup
    verifying = Task { @MainActor [weak self] in
      let outcome = await backup.verify { checked in Task { @MainActor in self?.checked(checked) } }
      guard let self, !Task.isCancelled else { return }
      switch outcome {
      case let .checked(result): verify = .done(result)
      case let .notPossible(reason): verify = .refused(reason)
      }
    }
  }

  private func checked(_ count: Int) { if case .running = verify { verify = .running(checked: count) } }

  // Deleted on the server, still on this device

  /// What is offered now; nil when it could not be read.
  public func deletedOnServer() async -> [DeletedOnServer]? { try? await ports.backup.deletedOnServer() }

  /// Deletes `chosen` from this device, of what is offered now: one the server has again, or that the user kept meanwhile, is
  /// not among them. Each is read again before the system asks the user. Nil: all of them.
  public func deleteFromDevice(_ chosen: Set<DeviceKey>?) async -> DeviceDeletionOutcome {
    await Self.delete(chosen, of: await deletedOnServer(), with: ports.deletedOnServer)
  }

  /// The copies on this device of assets deleted on the server elsewhere in the app, as Cleanup does: their bytes are read before the server's word reaches this device, `synced` waits for it, and then they go
  /// as the backup screen's do: only those offered as deleted on the server, each read again, the system asking once. Nil
  /// where none of them is on this device, or when the caller went away while the sync was awaited.
  public func deleteCopies(of assets: [RemoteId], synced: @Sendable () async -> Void) async -> DeviceDeletionOutcome? {
    guard let sums = try? await ports.backup.checksums(of: assets), !sums.isEmpty else { return nil }
    await synced()
    guard !Task.isCancelled, let offered = await deletedOnServer() else { return nil }
    let keys = Self.copies(of: sums, in: offered)
    guard !keys.isEmpty else { return nil }
    return await Self.delete(keys, of: offered, with: ports.deletedOnServer)
  }

  /// Those offered that are these bytes, and no other.
  nonisolated static func copies(of sums: Set<Data>, in offered: [DeletedOnServer]) -> Set<DeviceKey> {
    Set(offered.filter { sums.contains($0.sha1) }.map(\.device))
  }

  /// `chosen` of `offered`, and nothing that is not offered any more.
  nonisolated static func delete(
    _ chosen: Set<DeviceKey>?, of offered: [DeletedOnServer]?, with removal: any DeletedOnServerRemoval
  ) async -> DeviceDeletionOutcome {
    guard let offered else { return DeviceDeletionOutcome(failed: true) }
    let photos = offered.filter { chosen?.contains($0.device) ?? true }
    if photos.isEmpty { return DeviceDeletionOutcome(kept: chosen?.count ?? 0) }
    let done = await removal.remove(photos)
    let kept = photos.count - done.deleted.count
    return DeviceDeletionOutcome(deleted: done.deleted.count, kept: kept, declined: done.declined && done.deleted.isEmpty)
  }

  /// Kept on this device and off the server for good, as the "Kept off the server" group lists them. Nil: all of them.
  public func keepOnDevice(_ chosen: Set<DeviceKey>?) async -> ChoiceOutcome {
    guard let offered = await deletedOnServer() else { return .failed }
    let keys = offered.map(\.device).filter { chosen?.contains($0) ?? true }
    do {
      try await ports.backup.keepOff(keys)
      return .keptOff(keys.count)
    } catch {
      return .failed
    }
  }

  /// Pages of one group, the newest first. A page may hold none of it.
  public func photos(_ group: BackupGroup, after: BackupCursor?) async throws -> ([StandingPhoto], BackupCursor?) {
    let page = try await ports.backup.notBackedUp(after: after, limit: 200)
    return (page.photos.filter { BackupGroup.of($0) == group }, page.next)
  }

  /// What the last check found missing. The uploader finds them by their device key.
  public func uploadMissing(_ keys: [DeviceKey]) async {
    do {
      _ = try await ports.backup.upload(keys.compactMap { AssetRef(row: RowKey(low: 0), device: $0) })
    } catch {
      hasFailed = true
    }
  }

  /// Out of the server's trash. They leave the trash group once sync says so.
  public func restore(_ photos: [StandingPhoto]) async -> RestoreOutcome {
    let assets = trashedAssets(photos)
    do {
      try await ports.backup.restore(assets)
      return .restored(assets.count)
    } catch {
      return .failed(away: isAway || (error as? AppError).map(isAboutTheServer) == true)
    }
  }

  /// Every photo of the trash group, also those its page has not shown yet.
  public func restoreAll() async -> RestoreOutcome {
    guard let all = try? await all(.trash) else { return .failed(away: isAway) }
    return await restore(all)
  }

  /// Never uploaded again. Nil: every photo of the trash group.
  public func keepOff(_ photos: [StandingPhoto]?) async -> ChoiceOutcome {
    do {
      let keys = try await (photos == nil ? all(.trash) : photos ?? []).map(\.device)
      try await ports.backup.keepOff(keys)
      return .keptOff(keys.count)
    } catch {
      return .failed
    }
  }

  /// Backed up again as any other photo. Nil: every photo kept off.
  public func allowAgain(_ photos: [StandingPhoto]?) async -> ChoiceOutcome {
    do {
      let keys = try await (photos == nil ? all(.keptOff) : photos ?? []).map(\.device)
      try await ports.backup.allowAgain(keys)
      return .allowed(keys.count)
    } catch {
      return .failed
    }
  }

  /// Also those a page has not shown yet.
  private func all(_ group: BackupGroup) async throws -> [StandingPhoto] {
    var all: [StandingPhoto] = [], cursor: BackupCursor?
    repeat {
      let (page, next) = try await photos(group, after: cursor)
      all += page
      cursor = next
    } while cursor != nil
    return all
  }

  // Live Photos whose motion cannot be read on this device

  /// All of them, the newest first; nil when they could not be read.
  public func noMotion() async -> [StandingPhoto]? {
    var all: [StandingPhoto] = [], cursor: BackupCursor?
    repeat {
      guard let page = try? await ports.backup.notBackedUp(after: cursor, limit: 200) else { return nil }
      all += page.photos.filter { $0.standing == .noMotion }
      cursor = page.next
    } while cursor != nil
    return all
  }

  /// Their photo goes alone, or the one the server has is enough.
  public func withoutMotion(_ photos: [StandingPhoto]) async -> ChoiceOutcome {
    do {
      try await ports.backup.withoutMotion(photos.map(\.device))
      return .withoutMotion(photos.count)
    } catch {
      return .failed
    }
  }

  /// Read again now.
  public func retry(_ photos: [StandingPhoto]) async -> ChoiceOutcome {
    do {
      try await ports.backup.retry(photos.map(\.device))
      return .retried(photos.count)
    } catch {
      return .failed
    }
  }

  /// Kept off the server, as photos deleted there are: only those whose photo it does not have already.
  public func leaveOut(_ photos: [StandingPhoto]) async -> ChoiceOutcome {
    let keys = photos.filter { !$0.photoIsOnServer }.map(\.device)
    if keys.isEmpty { return .keptOff(0) }
    do {
      try await ports.backup.keepOff(keys)
      return .keptOff(keys.count)
    } catch {
      return .failed
    }
  }

  public func upload(_ photos: [StandingPhoto]) async {
    do {
      _ = try await ports.backup.upload(photos.compactMap { AssetRef(row: $0.row, device: $0.device) })
    } catch {
      hasFailed = true
    }
  }
}
