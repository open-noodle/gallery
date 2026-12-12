@testable import CoreAPI
import CoreModel
import FeatureBackup
import Foundation
import SwiftUI

/// The backup screens of slice 10 in one of their states, to look at: `-screen backup -state queued|done|...`.
struct BackupScreens: View {
  let state: String
  @State private var model: BackupModel

  init(state: String) {
    self.state = state
    _model = State(initialValue: BackupModel(Shown.ports(state)))
  }

  var body: some View {
    BackupScreen(model, links: BackupLinks(openAlbum: { _ in }, openPhoto: { _ in }))
  }
}

/// Made-up facts for each state.
enum Shown {
  static let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "here")

  static func ports(_ state: String) -> BackupPorts {
    let catalog = ShownCatalog(access: state == "limited" ? .limited : state == "noaccess" ? .denied : .full)
    catalog.index.set(IndexStatus(access: catalog.index.value.access, phase: .upToDate, completedAt: 1))
    if state == "never" { Task { try? await catalog.choose(account, ["Recents": .none, "Holidays in the mountains with everybody": .none, "Family": .none]) } }
    let backup = ShownBackup(state)
    return BackupPorts(
      backup: backup, background: ShownBackground(state), catalog: catalog, links: ShownLinks(state), sessions: ShownSessions(),
      device: ShownDevice(state), now: { now })
  }

  static let now: Int64 = Int64(Date().timeIntervalSince1970 * 1000)

  static func totals(_ state: String) -> BackupTotals? {
    var t = BackupTotals()
    t.total = 48_213
    t.backedUp = 48_213
    switch state {
    case "checking", "noaccess", "signedout": return nil
    case "queued", "wifi", "uploading", "stale", "away":
      t.backedUp = 48_081
      t.waiting = 132
    case "handed":
      t.backedUp = 48_201
      t.waiting = 12
      t.handed = 12
    case "incloud":
      t.backedUp = 48_200
      t.waiting = 13
      t.inCloud = 13
    case "failed":
      t.backedUp = 48_210
      t.waiting = 3
      t.failing = [.tooLarge: 1, .changed: 1, .failed: 1]
    case "attention":
      t.backedUp = 48_212
      t.unreadable = 1
    default: break
    }
    return t
  }
}

private final class ShownBackup: Backup {
  let status: LiveValue<BackupStatus?>
  let running: LiveValue<[RunningUpload]>
  let tiles = LiveValue<[RowKey: TileUpload]>([:])
  let lastRun = LiveValue<RunStop?>(nil)
  let state: String

  init(_ state: String) {
    self.state = state
    let reason: BackupReason? = switch state {
    case "wifi": .noWiFi
    case "away": .serverUnreachable
    case "never", "off": .off
    case "noaccess": .noPhotoAccess
    case "signedout": .signedOut
    case "checking": .checking
    case "stale": .noWiFi
    default: nil
    }
    let uploads = state == "uploading" ? [
      RunningUpload(device: DeviceKey("1"), row: nil, name: "IMG_4211.HEIC", kind: .automatic, step: .sending, sent: 1_800_000, total: 3_100_000, speed: 2_400_000),
      RunningUpload(device: DeviceKey("2"), row: nil, name: "IMG_4210.MOV", kind: .automatic, step: .fetching(0.4)),
    ] : []
    running = LiveValue(uploads)
    status = LiveValue(BackupStatus(
      sentence: .blocked(.checking), reason: reason, photos: reason, videos: reason, totals: Shown.totals(state),
      onlyPicked: state == "limited", running: uploads, checkedAt: Shown.now - (state == "away" ? 30 * 3_600_000 : 240_000), held: []))
  }

  func settings(_: AccountKey) async throws -> BackupSettings { BackupSettings(isOn: !["never", "off"].contains(state)) }
  func choose(_: AccountKey, _: BackupSettings) async throws {}
  func run(_: RunReason, _: RunBudget) async throws -> RunResult { RunResult(stop: .done) }
  func upload(_: [AssetRef]) async throws -> [ManualUpload] { [] }
  func manualUploads() async throws -> [ManualUpload] { [] }
  func cancel(_: [Int64]) async throws {}
  func retryFailed() async throws {}
  func restore(_: [RemoteId]) async throws {}
  func keepOff(_: [DeviceKey]) async throws {}
  func allowAgain(_: [DeviceKey]) async throws {}
  func notBackedUp(after _: BackupCursor?, limit _: Int) async throws -> StandingPage {
    let reasons: [PhotoReason] = state == "failed"
      ? [.tooLarge(retryAt: 0), .changed(retryAt: 0), .rejected(message: "Unsupported file type", retryAt: 0)]
      : [.next, .next, .hashing]
    let photos = reasons.enumerated().map { i, reason in
      StandingPhoto(
        device: DeviceKey("\(i)"), row: RowKey(low: Int64(i)), name: "IMG_42\(10 + i).HEIC", createdAt: Shown.now - Int64(i) * 86_400_000,
        sha1: Data(repeating: UInt8(i + 1), count: 20), standing: .waiting, reason: reason, albums: ["Recents", "Holidays"])
    }
    return StandingPage(photos: photos, next: nil)
  }
  func verify(progress _: @escaping @Sendable (Int) -> Void) async -> VerifyOutcome {
    .checked(VerifyResult(counts: [.backedUp: 48_210, .missing: 3], photos: [:], checkedAt: Shown.now, resynced: false))
  }
  func absorb(_: [UploadOutcome]) async throws {}
}

private final class ShownBackground: BackgroundBackups {
  let report: LiveValue<BackgroundReport>
  init(_ state: String) {
    let runs = [
      BackgroundRun(id: 3, kind: .refresh, beganAt: Shown.now - 3_600_000, conditions: "", endedAt: Shown.now - 3_590_000, end: RunEnd(.done), uploaded: 0, handed: 12, failed: 0),
      BackgroundRun(id: 2, kind: .processing, beganAt: Shown.now - 9 * 3_600_000, conditions: "", endedAt: Shown.now, end: RunEnd(.expired), uploaded: 40, handed: 0, failed: 0),
      BackgroundRun(id: 1, kind: .left, beganAt: Shown.now - 30 * 3_600_000, conditions: "", endedAt: Shown.now, end: RunEnd(.blocked, "noWiFi"), uploaded: 0, handed: 0, failed: 0),
    ]
    report = LiveValue(BackgroundReport(runs: runs, goodAt: state == "stale" ? Shown.now - 5 * 86_400_000 : Shown.now - 3_600_000, onSince: 1))
  }
  func backUpNow() async -> BackUpNowBegun { .continued }
}

private final class ShownLinks: ServerLinks {
  let link: LiveValue<ServerLink?>
  init(_ state: String) {
    link = LiveValue(ServerLink(address: "photos.example.org", state: state == "away" ? .unreachable : .reachable))
  }
  func approveNetwork(_: Session, _: UnverifiedNetwork) async -> Bool { true }
  func check() async -> Bool { true }
}

private final class ShownDevice: BackupDevice {
  let facts: LiveValue<SystemFacts>
  init(_ state: String) {
    facts = LiveValue(SystemFacts(backgroundRefresh: state != "norefresh", lowPower: state == "lowpower", notices: .allowed))
  }
  func refresh() async {}
  func openSettings() {}
  func askForNotices() async {}
}

private final class ShownSessions: SessionPort {
  let state = LiveValue(SessionState.active(Session(account: Shown.account, generation: 1)))
  func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { Session(account: Shown.account, generation: 1) }
  func signOut() async throws {}
  func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
  func run<T: Sendable>(
    _: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
  ) async throws -> Outcome {
    try await commit(try await work())
    return .committed
  }
}
