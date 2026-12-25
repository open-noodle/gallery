@testable import CoreAPI
import CoreModel
import FeatureBackup
import CoreGraphics
import Foundation
import SwiftUI
import Synchronization

/// The backup screens in one of their states, to look at: `-screen backup -state queued|done|...`.
struct BackupScreens: View {
  let state: String
  @State private var model: BackupModel

  init(state: String) {
    self.state = state
    _model = State(initialValue: BackupModel(Shown.ports(state)))
  }

  var body: some View {
    BackupScreen(model, links: BackupLinks(albumPage: { AnyView(Text($1).navigationTitle($1)) }, openPhoto: { _ in }))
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
      device: ShownDevice(state), now: { now }, closed: LiveValue(state == "shared" ? .skipsShared : .none), thumbnail: { row, side in picture(row, side) })
  }

  static let now: Int64 = Int64(Date().timeIntervalSince1970 * 1000)

  /// A made-up picture: a gradient of its own colours for each row.
  static func picture(_ row: RowKey, _ side: Int) -> CGImage? {
    let side = max(side, 8), hue = CGFloat((row.low * 37) % 100) / 100
    guard let context = CGContext(
      data: nil, width: side, height: side, bitsPerComponent: 8, bytesPerRow: 0, space: CGColorSpaceCreateDeviceRGB(),
      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)
    else { return nil }
    func channel(_ h: CGFloat, _ b: CGFloat) -> CGFloat {
      let angle: CGFloat = 2 * CGFloat.pi * h
      return b * (0.5 + 0.5 * cos(angle))
    }
    func color(_ h: CGFloat, _ b: CGFloat) -> CGColor {
      CGColor(red: channel(h, b), green: channel(h - 0.33, b), blue: channel(h - 0.66, b), alpha: 1)
    }
    let gradient = CGGradient(colorsSpace: nil, colors: [color(hue, 0.95), color(hue + 0.15, 0.55)] as CFArray, locations: [0, 1])!
    context.drawLinearGradient(gradient, start: .zero, end: CGPoint(x: side, y: side), options: [])
    return context.makeImage()
  }

  static func totals(_ state: String) -> BackupTotals? {
    var t = BackupTotals()
    t.total = 48_213
    t.backedUp = 48_213
    switch state {
    case "checking", "noaccess", "signedout": return nil
    case "queued", "wifi", "uploading", "stale", "away", "between":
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
    // Live Photos whose motion cannot be read.
    case "nomotion":
      t.backedUp = 48_207
      t.noMotion = 6
    // Left out, because others share them.
    case "shared":
      t.shared = 5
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
    if state == "between" { Task { [status] in await Self.oneAfterAnother(status) } }
  }

  /// `-state between`: one upload after another, with the second the engine takes to pick the next one between them, in
  /// which nothing is on its way (issue 1419).
  private static func oneAfterAnother(_ status: LiveValue<BackupStatus?>) async {
    for n in 0..<10_000 {
      let name = "IMG_\(4300 + n).HEIC", total: Int64 = 3_100_000
      for step in 0...8 {
        let upload = RunningUpload(
          device: DeviceKey("\(n)"), row: nil, name: name, kind: .automatic, step: .sending, sent: total * Int64(step) / 8,
          total: total, speed: 2_400_000)
        status.update { $0?.running = [upload] }
        try? await Task.sleep(for: .milliseconds(150))
      }
      status.update {
        $0?.running = []
        $0?.totals?.backedUp += 1
        $0?.totals?.waiting -= 1
      }
      try? await Task.sleep(for: .milliseconds(1200))
    }
  }

  func settings(_: AccountKey) async throws -> BackupSettings { BackupSettings(isOn: !["never", "off"].contains(state)) }
  func choose(_: AccountKey, _: BackupSettings) async throws {}
  func skipsShared(_: AccountKey) -> AsyncThrowingStream<Bool, any Error> {
    let skips = state == "shared"
    return AsyncThrowingStream { $0.yield(skips) }
  }
  func skipShared(_: AccountKey, _: Bool) async throws {}
  func run(_: RunReason, _: RunBudget) async throws -> RunResult { RunResult(stop: .done) }
  private let asked = Mutex(Set<DeviceKey>())
  func upload(_ photos: [AssetRef]) async throws -> [ManualUpload] {
    asked.withLock { $0.formUnion(photos.compactMap(\.device)) }
    return []
  }
  func manualUploads() async throws -> [ManualUpload] { [] }
  func cancel(_: [Int64]) async throws {}
  func retryFailed() async throws {}
  func restore(_: [RemoteId]) async throws {}
  func keepOff(_: [DeviceKey]) async throws {}
  func allowAgain(_: [DeviceKey]) async throws {}
  func withoutMotion(_: [DeviceKey]) async throws {}
  func retry(_: [DeviceKey]) async throws {}
  func notBackedUp(after _: BackupCursor?, limit _: Int) async throws -> StandingPage {
    if state == "nomotion" {
      let photos: [StandingPhoto] = (0..<6).map { (i: Int) -> StandingPhoto in
        let at: Int64 = Shown.now - Int64(i) * 777_600_000
        let albums: [String] = i == 0 ? ["Recents", "Holidays in the mountains with everybody"] : ["Recents"]
        return StandingPhoto(
          device: DeviceKey("m\(i)"), row: RowKey(low: Int64(i + 1)), name: "IMG_48\(20 + i).HEIC", createdAt: at,
          sha1: Data(repeating: UInt8(i + 1), count: 20), standing: .noMotion, reason: nil, albums: albums,
          photoIsOnServer: i == 1)
      }
      return StandingPage(photos: photos, next: nil)
    }
    if state == "shared" {
      let asked = asked.withLock { $0 }
      let photos: [StandingPhoto] = (0..<5).map { (i: Int) -> StandingPhoto in
        StandingPhoto(
          device: DeviceKey("s\(i)"), row: RowKey(low: Int64(i + 1)), name: "IMG_47\(20 + i).HEIC", createdAt: Shown.now - Int64(i) * 86_400_000,
          sha1: Data(repeating: UInt8(i + 1), count: 20), standing: .shared, reason: asked.contains(DeviceKey("s\(i)")) ? .next : nil,
          albums: ["Recents"])
      }
      return StandingPage(photos: photos, next: nil)
    }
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
