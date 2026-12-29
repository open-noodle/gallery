import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver

/// The app's half of the upload extension: the rules it writes for the extension, the switch the system
/// has, and the outcomes it takes into the journal.
///
/// The extension sends with the share extension's upload key, which exists only while `ShareUploadKeys.isOn`; without it it
/// is never offered: the rules are never written, the system never calls it, and background backup takes over. The rest of the conditions: iOS 27, signed in, backup on, a complete sync of
/// the session, full access to the library, an address the share extension may send to, and a server that declares
/// `rawUpload`; and photos that others share are not left out. Any one missing removes the rules and turns the system's switch off.
public actor ExtensionUploads {
  public struct Parts: Sendable {
    let folder: UploadJobsFolder
    let grants: ShareGrants
    let engine: BackupEngine
    let system: any UploadExtensionSwitch
    /// The server's `rawUpload`; nil while its features are not known.
    let takesRawUploads: @Sendable () -> Bool?
    /// The library's change token now.
    let token: @Sendable () async throws -> Data
    let isOffered: Bool

    public init(
      folder: UploadJobsFolder, grants: ShareGrants, engine: BackupEngine, system: any UploadExtensionSwitch,
      takesRawUploads: @escaping @Sendable () -> Bool?, token: @escaping @Sendable () async throws -> Data,
      isOffered: Bool = ShareUploadKeys.isOn
    ) {
      self.folder = folder
      self.grants = grants
      self.engine = engine
      self.system = system
      self.takesRawUploads = takesRawUploads
      self.token = token
      self.isOffered = isOffered
    }
  }

  public nonisolated let state = LiveValue<UploadExtensionState>(.none)
  public nonisolated let parts: Parts
  private var isRefreshing = false
  private var again = false

  public init(_ parts: Parts) { self.parts = parts }

  private var backup: BackupParts { parts.engine.parts }

  /// Whenever something it depends on may have changed; asked again while it runs, it runs again after.
  public func refresh() async {
    if isRefreshing {
      again = true
      return
    }
    isRefreshing = true
    defer { isRefreshing = false }
    repeat {
      again = false
      do {
        try await decide()
      } catch {
        backup.log("the upload extension", error)
      }
    } while again && !Task.isCancelled
  }

  private func decide() async throws {
    guard parts.isOffered, case let .active(session) = backup.sessions.state.value else { return try await stop(.none) }
    guard try await parts.engine.settings(session.account).isOn else { return try await stop(.none) }
    guard parts.system.isAvailable else { return try await stop(.oldSystem) }
    // The extension has no database: it cannot tell a shared photo from any other, and would upload it. The app itself can.
    var skipsShared = false
    for try await skips in parts.engine.skipsShared(session.account) {
      skipsShared = skips
      break
    }
    let synced = backup.sync.status.value
    // Before a complete sync, or while a held type decides what the server has, the extension would send what it has.
    let index = backup.device.index.value
    guard synced.completedAt != nil, !synced.holdsBackup, index.access == .full else { return try await stop(.none) }
    // The token handed over must be one the app's index has seen everything before; until then the last rules stay.
    // None may stay while shared photos are left out.
    guard index.phase == .upToDate || skipsShared else { return }
    guard let grant = parts.grants.grant(), grant.account == session.account, grant.generation == session.generation,
          let key = parts.grants.key(for: grant), ShareSender.canSend(grant.endpoint), !key.secret.isEmpty
    else { return try await stop(.cannotSendHere) }
    switch parts.takesRawUploads() {
    case nil: return try await stop(.none)
    case false?: return try await stop(.oldServer)
    case true?: break
    }
    // Last, so that it is only named where the extension could send otherwise.
    if skipsShared { return try await stop(.skipsShared) }
    let settings = try await parts.engine.settings(session.account)
    let albums = try await chosenAlbums(session.account)
    var known: [String] = []
    for upload in parts.engine.running.value {
      if let item = try await backup.facts.find(upload.device) { known.append(UploadVersion.id(item.device, item.version)) }
    }
    let rules = UploadRules(
      account: session.account, generation: session.generation, endpoint: grant.endpoint, deviceId: grant.deviceId,
      everything: albums.everything, albums: albums.included, excluded: albums.excluded,
      photosOnCellular: settings.rules.photosOnCellular, videosOnCellular: settings.rules.videosOnCellular, since: try await parts.token(),
      known: known.sorted(), fetchesFromCloud: true, writtenAt: backup.now()
    )
    guard backup.sessions.state.value == .active(session) else { return }
    // The same rules again would only make the extension start over from a newer token.
    if let written = parts.folder.rules(), written.sameChoices(as: rules) {
      // Nothing to write.
    } else {
      try parts.folder.write(rules)
    }
    if !parts.system.isEnabled || parts.system.preventsExpensiveNetwork != rules.preventsExpensiveNetwork {
      try parts.system.enable(preventsExpensiveNetwork: rules.preventsExpensiveNetwork)
    }
    state.set(.on)
  }

  /// Without rules the extension makes no job; what the system still has is cancelled and the system stops calling it.
  private func stop(_ reason: UploadExtensionState) async throws {
    state.set(reason)
    try parts.folder.clearRules()
    if parts.system.isEnabled {
      await parts.system.cancelAll()
      try parts.system.disable()
    }
  }

  private func chosenAlbums(_ account: AccountKey) async throws -> (everything: Bool, included: [String], excluded: [String]) {
    var albums: [DeviceAlbum] = []
    for try await now in backup.device.albums(account) {
      albums = now
      break
    }
    let included = albums.filter { $0.selection == .selected }, excluded = albums.filter { $0.selection == .excluded }
    return (
      included.contains { $0.kind == .library }, included.filter { $0.kind != .library }.map(\.id).sorted(), excluded.map(\.id).sorted()
    )
  }

  /// Takes what the extension heard into the journal, before any sync: a server row that arrived before the checksum
  /// would make a second row of the same photo. Each outcome is removed only once the journal has it; a process that ends in
  /// between takes it again, which changes nothing.
  public func absorb() async {
    let outcomes = parts.folder.outcomes()
    guard !outcomes.isEmpty || !parts.folder.records().isEmpty else { return }
    let session: Session? = if case let .active(session) = backup.sessions.state.value { session } else { nil }
    for outcome in outcomes {
      do {
        // Another account's is not this journal's. A refusal or a failure leaves the photo to the app's own plan. Only the bytes
        // of the photo itself are its checksum: the video of a Live Photo was taken for the photo, which then never went.
        if let session, outcome.record.account == session.account, outcome.record.part == .photo || outcome.record.part == .video,
           case let .taken(id, sha1, _) = outcome.answer, let remote = RemoteId(id), let bytes = Data(hex: sha1)
        {
          try await parts.engine.absorb([
            UploadOutcome(
              account: outcome.record.account, device: outcome.record.device, version: outcome.record.version, sha1: bytes,
              isRead: outcome.isRead, remote: remote, finishedAt: outcome.finishedAt
            ),
          ])
        }
        try parts.folder.removeOutcome(outcome.record.id)
      } catch {
        backup.log("an outcome of the upload extension", error)
        return
      }
    }
    // A record whose job never came, because the extension ended before it asked the system.
    let now = backup.now()
    for record in parts.folder.records() where now - record.createdAt >= UploadJobRecord.patience {
      try? parts.folder.removeRecord(record.id)
    }
  }

  /// Sign-out and a 401: the server has already ended the token, but an upload key outlives it, so the system's jobs end here.
  public func end() async {
    state.set(.none)
    if parts.system.isEnabled {
      await parts.system.cancelAll()
      try? parts.system.disable()
    }
    try? parts.folder.clear()
  }
}

/// On sign-out and a 401.
public func endExtensionUploads(_ uploads: @escaping @Sendable () -> ExtensionUploads?) -> SessionEndHook {
  SessionEndHook { _, _ in await uploads()?.end() }
}

extension UploadRules {
  /// Everything but when they were written and from which token.
  func sameChoices(as other: UploadRules) -> Bool {
    account == other.account && generation == other.generation && endpoint == other.endpoint && deviceId == other.deviceId
      && everything == other.everything && albums == other.albums && excluded == other.excluded
      && photosOnCellular == other.photosOnCellular && videosOnCellular == other.videosOnCellular && known == other.known
      && fetchesFromCloud == other.fetchesFromCloud
  }
}
