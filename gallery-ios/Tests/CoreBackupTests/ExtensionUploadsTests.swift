@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver
import Synchronization
import Testing

/// The upload extension, as the app sees it: the rules it writes, the system's switch, and outcomes taken in exactly once.
@Suite(.timeLimit(.minutes(2)))
struct ExtensionUploadsTests {
  final class Switch: UploadExtensionSwitch, @unchecked Sendable {
    let available: Bool
    private let state = Mutex<(enabled: Bool, expensive: Bool?, calls: [String])>((false, nil, []))
    init(available: Bool = true) { self.available = available }
    var isAvailable: Bool { available }
    var isEnabled: Bool { state.withLock { $0.enabled } }
    var preventsExpensiveNetwork: Bool? { state.withLock { $0.expensive } }
    var calls: [String] { state.withLock { $0.calls } }
    func enable(preventsExpensiveNetwork: Bool) throws {
      state.withLock { $0 = (true, preventsExpensiveNetwork, $0.calls + ["enable \(preventsExpensiveNetwork)"]) }
    }
    func disable() throws { state.withLock { $0 = (false, nil, $0.calls + ["disable"]) } }
    func cancelAll() async { state.withLock { $0.calls.append("cancel") } }
  }

  private final class Vault: SecretVault, @unchecked Sendable {
    private let items = Mutex<[String: Data]>([:])
    func read(_ name: String) throws -> Data? { items.withLock { $0[name] } }
    func write(_ name: String, _ data: Data) throws { items.withLock { $0[name] = data } }
    func delete(_ name: String) throws { _ = items.withLock { $0.removeValue(forKey: name) } }
    func wipe() throws { items.withLock { $0 = [:] } }
  }

  final class Raw: Sendable {
    private let value = Mutex<Bool?>(true)
    func set(_ new: Bool?) { value.withLock { $0 = new } }
    var now: Bool? { value.withLock { $0 } }
  }

  struct Rig {
    let app: App
    let cloud: Cloud
    let uploads: ExtensionUploads
    let folder: UploadJobsFolder
    let grants: ShareGrants
    let system: Switch
    let raw: Raw

    /// The grant and key the share extension's keeper would write for this session.
    func grant(key: Bool = true) throws {
      let session = app.session
      let grant = ShareGrant(
        account: session.account, generation: session.generation, endpoint: cloud.server.endpoint.text, server: "", user: "anna",
        deviceId: "device", language: nil
      )
      try grants.write(grant, key: key ? ShareKey(id: "k", secret: "upload-only", headers: []) : nil)
    }

    func photo(_ name: String) throws -> (DeviceKey, DeviceVersion) {
      let photo = try #require(app.phone.visible().first { $0.name == name })
      return (DeviceKey(photo.id), Phone.version(photo))
    }

    func record(_ name: String, at: Int64? = nil, account: AccountKey? = nil) throws -> UploadJobRecord {
      let (device, version) = try photo(name)
      return UploadJobRecord(
        id: UUID().uuidString, account: account ?? app.account, generation: app.session.generation, device: device, version: version,
        part: .photo, sha1: app.sha1(bytes(name)), createdAt: at ?? app.install.wall.value
      )
    }
  }

  private func rig(
    _ photos: [String] = ["a.HEIC"], offered: Bool = true, available: Bool = true, _ body: (Rig) async throws -> Void
  ) async throws {
    let cloud = try await Cloud(isGallery: true)
    let install = Install()
    let folder = UploadJobsFolder(install.folder.url.appendingPathComponent("group/Upload"))
    let app = try await App(install, cloud, adjust: { $0.elsewhere = { [now = install.wall] in folder.pending($0, now: now.value) } })
    let raw = Raw(), system = Switch(available: available)
    let grants = ShareGrants(file: install.folder.url.appendingPathComponent("group/share-grant.json"), vault: Vault())
    let uploads = ExtensionUploads(ExtensionUploads.Parts(
      folder: folder, grants: grants, engine: app.engine, system: system, takesRawUploads: { raw.now },
      token: { Data([7]) }, isOffered: offered
    ))
    do {
      try await app.signIn()
      for name in photos { app.phone.add(name) }
      try await app.scan()
      try await app.choose()
      try await body(Rig(app: app, cloud: cloud, uploads: uploads, folder: folder, grants: grants, system: system, raw: raw))
    } catch {
      await app.close()
      cloud.stop()
      throw error
    }
    await app.close()
    cloud.stop()
  }

  // When it is offered

  @Test func notOfferedWithoutUploadKeys() async throws {
    try await rig(offered: false) { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil)
      #expect(rig.system.calls.isEmpty)
      #expect(rig.uploads.state.value == .none)
    }
  }

  @Test func rulesAreWrittenAfterACompleteSyncAndTheSystemIsToldTheStricterNetwork() async throws {
    try await rig { rig in
      try rig.grant()
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil, "no complete sync yet")
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      let rules = try #require(rig.folder.rules())
      #expect(rules.account == rig.app.account && rules.generation == rig.app.session.generation)
      #expect(rules.endpoint == rig.cloud.server.endpoint.text && rules.deviceId == "device")
      #expect(rules.everything && rules.albums.isEmpty && rules.since == Data([7]))
      #expect(rig.system.calls == ["enable true"])
      #expect(rig.uploads.state.value == .on)
      try await rig.app.choose(rules: NetworkRules(photosOnCellular: true, videosOnCellular: false))
      await rig.uploads.refresh()
      #expect(rig.system.calls == ["enable true"], "photos alone on cellular: still Wi-Fi only")
      try await rig.app.choose(rules: NetworkRules(photosOnCellular: true, videosOnCellular: true))
      await rig.uploads.refresh()
      #expect(rig.system.calls == ["enable true", "enable false"])
    }
  }

  @Test func aServerWithoutTheEndpointKeepsItOffAndTheAppSends() async throws {
    try await rig { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      rig.raw.set(false)
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil)
      #expect(rig.system.calls == ["enable true", "cancel", "disable"])
      #expect(rig.uploads.state.value == .oldServer)
      try await rig.app.run()
      #expect(rig.cloud.uploads == ["a.HEIC"], "9b sends it")
    }
  }

  @Test func featuresNotKnownYetAreNotANo() async throws {
    try await rig { rig in
      try rig.grant()
      rig.raw.set(nil)
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil && rig.uploads.state.value == .none)
    }
  }

  /// It has no database, so it would send what others share like any other photo. The app sends the rest itself.
  @Test func whileSharedPhotosAreLeftOutTheAppSends() async throws {
    try await rig { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      #expect(rig.uploads.state.value == .on)
      try await rig.app.engine.skipShared(rig.app.account, true)
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil && rig.uploads.state.value == .skipsShared)
      #expect(rig.system.calls == ["enable true", "cancel", "disable"])
      try await rig.app.run()
      #expect(rig.cloud.uploads == ["a.HEIC"])
      try await rig.app.engine.skipShared(rig.app.account, false)
      await rig.uploads.refresh()
      #expect(rig.folder.rules() != nil && rig.uploads.state.value == .on)
    }
  }

  /// Turning the choice off again would change nothing there, so it is not what is named.
  @Test func sharedPhotosAreNotBlamedWhereItCouldNotSendAnyway() async throws {
    try await rig { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      try await rig.app.engine.skipShared(rig.app.account, true)
      for (server, state) in [(false, UploadExtensionState.oldServer), (nil, .none), (true, .skipsShared)] {
        rig.raw.set(server)
        await rig.uploads.refresh()
        #expect(rig.uploads.state.value == state)
        #expect(rig.folder.rules() == nil && rig.system.calls.isEmpty)
      }
    }
    try await rig { rig in
      try rig.grant(key: false)
      _ = await rig.app.sync.sync()
      try await rig.app.engine.skipShared(rig.app.account, true)
      await rig.uploads.refresh()
      #expect(rig.uploads.state.value == .cannotSendHere)
    }
  }

  /// Rules stay while the index is behind, but not those that would send what is shared.
  @Test func whileSharedPhotosAreLeftOutNoRulesStayAlsoWhereTheIndexIsBehind() async throws {
    try await rig { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      let current = rig.app.index.index.value
      rig.app.index.index.set(IndexStatus(access: current.access, phase: .unknown, completedAt: current.completedAt))
      await rig.uploads.refresh()
      #expect(rig.folder.rules() != nil && rig.uploads.state.value == .on)
      try await rig.app.engine.skipShared(rig.app.account, true)
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil && !rig.system.isEnabled && rig.uploads.state.value == .skipsShared)
    }
  }

  @Test func anOlderSystemSaysSo() async throws {
    try await rig(available: false) { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil && rig.uploads.state.value == .oldSystem)
      #expect(rig.system.calls.isEmpty)
    }
  }

  @Test func withoutAnUploadKeyItCannotSendHere() async throws {
    try await rig { rig in
      try rig.grant(key: false)
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil && rig.uploads.state.value == .cannotSendHere)
    }
  }

  @Test func backupOffRemovesTheRulesAndCancelsTheJobs() async throws {
    try await rig { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      try await rig.app.choose(false)
      await rig.uploads.refresh()
      #expect(rig.folder.rules() == nil)
      #expect(rig.system.calls == ["enable true", "cancel", "disable"])
    }
  }

  @Test func signingOutCancelsEverythingAndForgetsTheFiles() async throws {
    try await rig { rig in
      try rig.grant()
      _ = await rig.app.sync.sync()
      await rig.uploads.refresh()
      try rig.folder.add(try rig.record("a.HEIC"))
      try await endExtensionUploads { rig.uploads }.onEnd(rig.app.account, .signedOut)
      #expect(rig.system.calls == ["enable true", "cancel", "disable"])
      #expect(rig.folder.rules() == nil && rig.folder.records().isEmpty)
    }
  }

  // Two uploaders, one photo

  @Test func theAppLeavesAVersionWithAJobToTheSystemForADay() async throws {
    try await rig(["a.HEIC", "b.HEIC"]) { rig in
      _ = await rig.app.sync.sync()
      try rig.folder.add(try rig.record("a.HEIC"))
      try await rig.app.run()
      #expect(rig.cloud.uploads == ["b.HEIC"])
      rig.app.later(UploadJobRecord.patience)
      try await rig.app.run()
      #expect(rig.cloud.uploads == ["b.HEIC", "a.HEIC"])
    }
  }

  @Test func aJobThatFailedGivesThePhotoBack() async throws {
    try await rig { rig in
      _ = await rig.app.sync.sync()
      let record = try rig.record("a.HEIC")
      try rig.folder.add(record)
      try await rig.app.run()
      #expect(rig.cloud.uploads.isEmpty)
      try rig.folder.write(UploadJobOutcome(record: record, answer: .refused("Quota has been exceeded!"), finishedAt: 1))
      await rig.uploads.absorb()
      #expect(rig.folder.outcomes().isEmpty && rig.folder.records().isEmpty)
      try await rig.app.run()
      #expect(rig.cloud.uploads == ["a.HEIC"])
    }
  }

  // Outcomes

  private func taken(_ rig: Rig, _ name: String, sha1: String? = nil) throws -> UploadJobOutcome {
    let remote = rig.cloud.store("anna", bytes(name), name: name).id
    return UploadJobOutcome(
      record: try rig.record(name), answer: .taken(id: "\(remote)", sha1: sha1 ?? rig.app.sha1(bytes(name)), isCreated: true),
      finishedAt: rig.app.install.wall.value
    )
  }

  @Test func anOutcomeIsTakenInOnceAndThePhotoIsNotSentAgain() async throws {
    try await rig { rig in
      let outcome = try taken(rig, "a.HEIC")
      try rig.folder.add(outcome.record)
      try rig.folder.write(outcome)
      await rig.uploads.absorb()
      #expect(rig.folder.outcomes().isEmpty && rig.folder.records().isEmpty)
      _ = await rig.app.sync.sync()
      let rows = try await rig.app.db.read { sql in
        (try sql.long("SELECT count(*) FROM device_asset"), try sql.long("SELECT count(*) FROM remote_asset"))
      }
      #expect(rows.0 == 1 && rows.1 == 1)
      rig.cloud.forget()
      try await rig.app.run()
      #expect(rig.cloud.uploads.isEmpty)
      #expect(try await rig.app.totals().backedUp == 1)
    }
  }

  /// The process ended after the journal took it and before the file went: the next process takes it in again, and nothing
  /// changes.
  @Test func anOutcomeTakenInTwiceAfterADeathChangesNothing() async throws {
    let cloud = try await Cloud(isGallery: true), install = Install()
    let folder = UploadJobsFolder(install.folder.url.appendingPathComponent("group/Upload"))
    let first = try await App(install, cloud)
    try await first.signIn()
    first.phone.add("a.HEIC")
    try await first.scan()
    try await first.choose()
    let photo = try #require(first.phone.visible().first)
    let remote = cloud.store("anna", bytes("a.HEIC"), name: "a.HEIC").id
    let outcome = UploadJobOutcome(
      record: UploadJobRecord(
        id: UUID().uuidString, account: first.account, generation: first.session.generation, device: DeviceKey(photo.id),
        version: Phone.version(photo), part: .photo, sha1: first.sha1(bytes("a.HEIC")), createdAt: install.wall.value
      ),
      answer: .taken(id: "\(remote)", sha1: first.sha1(bytes("a.HEIC")), isCreated: true), finishedAt: install.wall.value
    )
    try folder.write(outcome)
    await uploads(first, folder).absorb()
    // As if the removal never happened.
    try folder.write(outcome)
    await first.close()
    let again = try await App(install, cloud)
    await uploads(again, folder).absorb()
    #expect(folder.outcomes().isEmpty)
    _ = await again.sync.sync()
    cloud.forget()
    try await again.run()
    #expect(cloud.uploads.isEmpty)
    #expect(try await again.totals().backedUp == 1)
    let rows = try await again.db.read { sql in try sql.long("SELECT count(*) FROM remote_asset") }
    #expect(rows == 1)
    await again.close()
    cloud.stop()
  }

  private func uploads(_ app: App, _ folder: UploadJobsFolder) -> ExtensionUploads {
    ExtensionUploads(ExtensionUploads.Parts(
      folder: folder, grants: ShareGrants(file: app.install.folder.url.appendingPathComponent("grant.json"), vault: Vault()),
      engine: app.engine, system: Switch(), takesRawUploads: { true }, token: { Data() }, isOffered: true
    ))
  }

  @Test func anotherAccountsOutcomeIsNotThisJournals() async throws {
    try await rig([]) { rig in
      // Indexed, not hashed: only an outcome taken in could give it a checksum.
      rig.app.phone.add("b.HEIC")
      await rig.app.index.refresh()
      let ben = AccountKey(userId: Cloud.id("ben"), local: "here")
      let remote = rig.cloud.store("anna", bytes("b.HEIC"), name: "b.HEIC").id
      let outcome = UploadJobOutcome(
        record: try rig.record("b.HEIC", account: ben), answer: .taken(id: "\(remote)", sha1: rig.app.sha1(bytes("b.HEIC")), isCreated: true),
        finishedAt: 1
      )
      try rig.folder.write(outcome)
      await rig.uploads.absorb()
      #expect(rig.folder.outcomes().isEmpty)
      let (key, _) = try rig.photo("b.HEIC")
      #expect(try await rig.app.engine.parts.facts.find(key)?.sha1 == nil)
    }
  }

  /// Found in review: the video of a Live Photo, sent first by the extension, gave the photo its checksum. Sync then found the
  /// hidden video as the photo, which counted as backed up while the photo itself never arrived.
  @Test func theVideoOfALivePhotoIsNotThePhoto() async throws {
    try await rig([]) { rig in
      // Indexed, not hashed: only an outcome taken in could give it a checksum.
      rig.app.phone.add("b.HEIC")
      await rig.app.index.refresh()
      let video = bytes("b.MOV")
      let remote = rig.cloud.store("anna", video, name: "b.MOV").id
      let photo = try rig.record("b.HEIC")
      let outcome = UploadJobOutcome(
        record: UploadJobRecord(
          id: photo.id, account: photo.account, generation: photo.generation, device: photo.device, version: photo.version,
          part: .pairedVideo, sha1: rig.app.sha1(video), createdAt: photo.createdAt
        ),
        answer: .taken(id: "\(remote)", sha1: rig.app.sha1(video), isCreated: true), finishedAt: 1
      )
      try rig.folder.write(outcome)
      await rig.uploads.absorb()
      #expect(rig.folder.outcomes().isEmpty)
      let (key, _) = try rig.photo("b.HEIC")
      #expect(try await rig.app.engine.parts.facts.find(key)?.sha1 != CoreBackupTests.sha1(Data(video.utf8)))
      try await rig.app.scan()
      _ = await rig.app.sync.sync()
      try await rig.app.run()
      #expect(rig.cloud.uploads.contains("b.HEIC"), "the photo is sent")
    }
  }

  @Test func aFileOnlyInICloudIsConfirmingUntilTheHasherAgrees() async throws {
    try await rig { rig in
      var outcome = try taken(rig, "a.HEIC")
      outcome = UploadJobOutcome(
        record: UploadJobRecord(
          id: outcome.record.id, account: outcome.record.account, generation: outcome.record.generation, device: outcome.record.device,
          version: outcome.record.version, part: .photo, sha1: nil, createdAt: outcome.record.createdAt
        ),
        answer: outcome.answer, finishedAt: outcome.finishedAt
      )
      #expect(!outcome.isRead)
      try rig.folder.write(outcome)
      await rig.uploads.absorb()
      _ = await rig.app.sync.sync()
      try await rig.app.run()
      #expect(rig.cloud.uploads.isEmpty, "the server has the bytes the hasher reads")
      #expect(try await rig.app.totals().backedUp == 1)
    }
  }

  @Test func aRecordWhoseJobNeverCameIsSweptAfterADay() async throws {
    try await rig { rig in
      try rig.folder.add(try rig.record("a.HEIC"))
      await rig.uploads.absorb()
      #expect(rig.folder.records().count == 1)
      rig.app.later(UploadJobRecord.patience)
      await rig.uploads.absorb()
      #expect(rig.folder.records().isEmpty)
    }
  }
}
