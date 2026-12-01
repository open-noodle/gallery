import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

enum SignedIn: CaseIterable, Sendable { case no, endedByServer, yes }

/// What decides about all uploads at once, as it is now.
struct GateFacts: Hashable, Sendable {
  var signedIn = SignedIn.yes
  var isOn = true
  var access = PhotoAccess.full
  var isJournalWritable = true
  var link: ServerLink?
  var network = DeviceNetwork()
  var rules = NetworkRules()
  /// The core does not know yet what the server has.
  var isChecking = false
  var isHeld = false
  var hasServerTrouble = false
  var isQuotaFull = false

  /// Nil: nothing is in the way of such an upload. In the order of `BackupReason`.
  func reason(_ kind: UploadKind, _ type: DeviceAssetType) -> BackupReason? {
    let isAutomatic = kind == .automatic
    if signedIn == .no { return .signedOut }
    if signedIn == .endedByServer { return .signedOutByServer }
    if isAutomatic, !isOn { return .off }
    if !access.canRead { return .noPhotoAccess }
    if !isJournalWritable { return .deviceFull }
    if link?.localNetworkDenied == true { return .localNetworkNotAllowed }
    if link?.unverifiedNetwork != nil { return .networkNotApproved }
    if !network.isConnected || link?.offline == true { return .offline }
    if link?.notThisServer == true { return .notThisServer }
    if link?.state == .unreachable { return .serverUnreachable }
    if isAutomatic, isHeld { return .cannotReadServer }
    if isAutomatic, isChecking { return .checking }
    if hasServerTrouble { return .serverTrouble }
    if isQuotaFull { return .quotaFull }
    if isAutomatic, !rules.allow(type, on: network) { return .noWiFi }
    return nil
  }

  /// What neither photos nor videos get past.
  func reason(_ kind: UploadKind) -> BackupReason? {
    let photos = reason(kind, .image)
    return reason(kind, .video) == nil ? nil : photos
  }
}

/// Gathers them.
final class Gates: Sendable {
  private struct State {
    var account: AccountKey?
    var version: Int64 = -1
    var settings = BackupSettings()
  }

  private let sessions: any SessionPort
  private let link: LiveValue<ServerLink?>
  private let device: any DeviceCatalog
  private let sync: any SyncStatusPort
  private let journal: Journal
  private let network: LiveValue<DeviceNetwork>
  private let cached = Mutex(State())

  let hasServerTrouble = LiveValue(false)
  let isQuotaFull = LiveValue(false)
  let isJournalWritable = LiveValue(true)
  /// Moves whenever one of them may have changed.
  let moves = LiveValue<Int64>(0)

  init(
    _ sessions: any SessionPort, _ link: LiveValue<ServerLink?>, _ device: any DeviceCatalog, _ sync: any SyncStatusPort,
    _ journal: Journal,
    _ network: LiveValue<DeviceNetwork>
  ) {
    self.sessions = sessions
    self.link = link
    self.device = device
    self.sync = sync
    self.journal = journal
    self.network = network
    let moved: @Sendable () -> Void = { [weak moves] in moves?.update { $0 += 1 } }
    sessions.state.observe(moved)
    link.observe(moved)
    device.index.observe(moved)
    sync.status.observe(moved)
    journal.version.observe(moved)
    network.observe(moved)
    hasServerTrouble.observe(moved)
    isQuotaFull.observe(moved)
    isJournalWritable.observe(moved)
  }

  func now() async throws -> GateFacts {
    var facts = GateFacts()
    switch sessions.state.value {
    case let .active(session):
      let settings = try await settings(session.account)
      facts.isOn = settings.isOn
      facts.rules = settings.rules
    case .expired: facts.signedIn = .endedByServer
    case .signedOut: facts.signedIn = .no
    }
    let synced = sync.status.value
    facts.access = device.index.value.access
    facts.isJournalWritable = isJournalWritable.value
    facts.link = link.value
    facts.network = network.value
    facts.isChecking = synced.completedAt == nil
    facts.isHeld = synced.holdsBackup
    facts.hasServerTrouble = hasServerTrouble.value
    facts.isQuotaFull = isQuotaFull.value
    return facts
  }

  private func settings(_ account: AccountKey) async throws -> BackupSettings {
    let version = journal.version.value
    if let known = cached.withLock({ $0.account == account && $0.version == version ? $0.settings : nil }) { return known }
    let settings = try await journal.settings(account)
    cached.withLock { $0 = State(account: account, version: version, settings: settings) }
    return settings
  }
}
