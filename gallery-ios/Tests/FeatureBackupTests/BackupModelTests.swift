import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import FeatureBackup

/// What the backup screen's model does with the core: Cleanup's deletion of device copies waits for the server's word and takes
/// only what it then offers; a choice the server refuses is undone; failures are said.
@MainActor struct BackupModelTests {
  static let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "here")

  /// What the model asked, in order, across all the fakes.
  final class Calls: Sendable {
    private let list = Mutex<[String]>([])
    var all: [String] { list.withLock { $0 } }
    func add(_ call: String) { list.withLock { $0.append(call) } }
  }

  final class FakeBackup: Backup, @unchecked Sendable {
    struct Answers {
      var checksums: Result<Set<Data>, AppError> = .success([])
      var offered: Result<[DeletedOnServer], AppError> = .success([])
      var choose: AppError?
      var retryFailed: AppError?
      var keepOff: AppError?
      var notBackedUp: [StandingPhoto] = []
      var withoutMotion: AppError?
      var skipShared: AppError?
    }

    let calls: Calls
    let answers = Mutex(Answers())
    let chosen = Mutex<[BackupSettings]>([])
    let keptOff = Mutex<[[DeviceKey]]>([])
    let withoutMotion = Mutex<[[DeviceKey]]>([])
    let retried = Mutex<[[DeviceKey]]>([])
    let status = LiveValue<BackupStatus?>(nil)
    let running = LiveValue<[RunningUpload]>([])
    let tiles = LiveValue<[RowKey: TileUpload]>([:])
    let lastRun = LiveValue<RunStop?>(nil)

    init(_ calls: Calls) { self.calls = calls }

    func settings(_: AccountKey) async throws -> BackupSettings { BackupSettings() }
    func choose(_: AccountKey, _ settings: BackupSettings) async throws {
      calls.add("choose")
      chosen.withLock { $0.append(settings) }
      if let error = answers.withLock({ $0.choose }) { throw error }
    }
    let skips = LiveValue(false)
    func skipsShared(_: AccountKey) -> AsyncThrowingStream<Bool, any Error> {
      AsyncThrowingStream { [skips] sink in
        let task = Task {
          for await skip in skips.values() { sink.yield(skip) }
          sink.finish()
        }
        sink.onTermination = { _ in task.cancel() }
      }
    }
    func skipShared(_: AccountKey, _ skip: Bool) async throws {
      calls.add("skipShared \(skip)")
      if let error = answers.withLock({ $0.skipShared }) { throw error }
      skips.set(skip)
    }
    func run(_: RunReason, _: RunBudget) async throws -> RunResult { RunResult(stop: .done) }
    func upload(_ photos: [AssetRef]) async throws -> [ManualUpload] {
      calls.add("upload \(photos.compactMap { $0.device?.localIdentifier }.joined(separator: " "))")
      return []
    }
    func manualUploads() async throws -> [ManualUpload] { [] }
    func cancel(_: [Int64]) async throws {}
    func retryFailed() async throws {
      calls.add("retryFailed")
      if let error = answers.withLock({ $0.retryFailed }) { throw error }
    }
    func notBackedUp(after _: BackupCursor?, limit _: Int) async throws -> StandingPage {
      StandingPage(photos: answers.withLock { $0.notBackedUp }, next: nil)
    }
    func withoutMotion(_ photos: [DeviceKey]) async throws {
      calls.add("withoutMotion")
      withoutMotion.withLock { $0.append(photos) }
      if let error = answers.withLock({ $0.withoutMotion }) { throw error }
    }
    func retry(_ photos: [DeviceKey]) async throws {
      calls.add("retry")
      retried.withLock { $0.append(photos) }
    }
    func restore(_: [RemoteId]) async throws {}
    func keepOff(_ photos: [DeviceKey]) async throws {
      calls.add("keepOff")
      keptOff.withLock { $0.append(photos) }
      if let error = answers.withLock({ $0.keepOff }) { throw error }
    }
    func allowAgain(_: [DeviceKey]) async throws {}
    func deletedOnServer() async throws -> [DeletedOnServer] {
      calls.add("offered")
      return try answers.withLock { $0.offered }.get()
    }
    func checksums(of _: [RemoteId]) async throws -> Set<Data> {
      calls.add("checksums")
      return try answers.withLock { $0.checksums }.get()
    }
    func verify(progress _: @escaping @Sendable (Int) -> Void) async -> VerifyOutcome {
      .checked(VerifyResult(counts: [:], photos: [:], checkedAt: 0, resynced: false))
    }
    func absorb(_: [UploadOutcome]) async throws {}
  }

  final class Removal: DeletedOnServerRemoval {
    let calls: Calls
    let asked = Mutex<[[DeviceKey]]>([])
    init(_ calls: Calls) { self.calls = calls }
    func remove(_ photos: [DeletedOnServer]) async -> CopyDeletion {
      calls.add("remove")
      asked.withLock { $0.append(photos.map(\.device)) }
      return CopyDeletion(deleted: Set(photos.map(\.device)))
    }
  }

  final class Links: ServerLinks {
    let calls: Calls
    let link = LiveValue<ServerLink?>(nil)
    init(_ calls: Calls) { self.calls = calls }
    func approveNetwork(_: Session, _: UnverifiedNetwork) async -> Bool { true }
    func check() async -> Bool {
      calls.add("check")
      return true
    }
  }

  final class Background: BackgroundBackups {
    let report = LiveValue(BackgroundReport(runs: [], goodAt: nil, onSince: nil))
    func backUpNow() async -> BackUpNowBegun { .continued }
  }

  final class Catalog: DeviceCatalog {
    let index = LiveValue(IndexStatus(access: .full, phase: .upToDate))
    let hashing = LiveValue(HashStatus(phase: .upToDate))
    func requestAccess() async -> PhotoAccess { .full }
    func pickMore() async {}
    func albums(_: AccountKey?) -> AsyncThrowingStream<[DeviceAlbum], any Error> { AsyncThrowingStream { $0.finish() } }
    func choose(_: AccountKey, _: [String: AlbumSelection]) async throws {}
    func refresh() async {}
    func retryFailed() async throws {}
    func currentVersion(_: DeviceKey) async throws -> DeviceVersion? { nil }
    func storeChecksum(_: DeviceKey, _: DeviceVersion, sha1 _: Data, paired _: Data?) async throws -> Bool { true }
    func rememberUploaded(_: DeviceKey, sha1 _: Data) async throws {}
  }

  final class Sessions: SessionPort {
    let state: LiveValue<SessionState>
    init(_ state: SessionState) { self.state = LiveValue(state) }
    func signIn(_ account: AccountKey, _: SessionSecret) async throws -> Session { Session(account: account, generation: 1) }
    func signOut() async throws {}
    func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
    func run<T: Sendable>(
      _: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
    ) async throws -> Outcome {
      try await commit(try await work())
      return .committed
    }
  }

  final class Device: BackupDevice {
    let facts = LiveValue(SystemFacts())
    func refresh() async {}
    func openSettings() {}
    func askForNotices() async {}
  }

  let calls = Calls()
  let backup: FakeBackup
  let removal: Removal
  let model: BackupModel

  init() {
    self.init(signedIn: true)
  }

  init(signedIn: Bool) {
    backup = FakeBackup(calls)
    removal = Removal(calls)
    model = BackupModel(BackupPorts(
      backup: backup, background: Background(), catalog: Catalog(), links: Links(calls),
      sessions: Sessions(signedIn ? .active(Session(account: Self.account, generation: 1)) : .signedOut), device: Device(),
      deletedOnServer: removal
    ))
  }

  nonisolated static func sum(_ byte: UInt8) -> Data { Data(repeating: byte, count: 20) }

  nonisolated static func photo(_ name: String, sha1: UInt8) -> DeletedOnServer {
    DeletedOnServer(
      device: DeviceKey(name), row: RowKey(low: 1), name: name, createdAt: 0, sha1: sum(sha1),
      version: DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: ""), isInherited: false,
      isInTrash: true
    )
  }

  private var asked: [[DeviceKey]] { removal.asked.withLock { $0 } }
  private let trashed = [RemoteId(high: 7, low: 7)]

  // Cleanup's trash takes the device's copies too (App/Features.swift, `trashedOnServer`).

  /// The bytes are read before the sync can take the asset away, the offer after the sync brought the server's word, and only
  /// then is anything deleted: of what is offered, only the copies of the trashed assets.
  @Test func theChecksumsComeBeforeTheSyncAndTheOfferAfterIt() async {
    backup.answers.withLock { $0.checksums = .success([Self.sum(1)]) }
    let backup = backup, calls = calls
    let outcome = await model.deleteCopies(of: trashed) {
      calls.add("synced")
      // The sync's word: the trashed asset's copy is offered now, beside another photo deleted on the server and one whose
      // bytes differ.
      backup.answers.withLock {
        $0.offered = .success([Self.photo("copy", sha1: 1), Self.photo("other", sha1: 2), Self.photo("copy2", sha1: 1)])
        // Read after the sync, the trashed asset is gone from the synced rows: its checksum could not be had any more.
        $0.checksums = .success([])
      }
    }
    #expect(calls.all == ["checksums", "synced", "offered", "remove"])
    #expect(asked.map(Set.init) == [[DeviceKey("copy"), DeviceKey("copy2")]])
    #expect(outcome == DeviceDeletionOutcome(deleted: 2))
  }

  /// A copy offered before the sync and not after it (the server has the asset again) stays: what decides is the offer after the
  /// sync, never one read before.
  @Test func whatTheSyncTookOutOfTheOfferStays() async {
    backup.answers.withLock {
      $0.checksums = .success([Self.sum(1)])
      $0.offered = .success([Self.photo("copy", sha1: 1)])
    }
    let backup = backup
    let outcome = await model.deleteCopies(of: trashed) { backup.answers.withLock { $0.offered = .success([Self.photo("other", sha1: 2)]) } }
    #expect(outcome == nil)
    #expect(asked.isEmpty)
  }

  /// The sync failed or never came: the server's word is not on this device, nothing is offered for the trashed asset and nothing
  /// is deleted, also when other photos deleted on the server are offered.
  @Test func withoutTheSyncNothingIsDeleted() async {
    backup.answers.withLock {
      $0.checksums = .success([Self.sum(1)])
      $0.offered = .success([Self.photo("other", sha1: 2)])
    }
    let outcome = await model.deleteCopies(of: trashed) {}
    #expect(outcome == nil)
    #expect(asked.isEmpty)
    #expect(calls.all == ["checksums", "offered"])
  }

  /// The offer cannot be read after the sync: nothing is deleted, though the copy was offered before.
  @Test func anOfferThatCannotBeReadDeletesNothing() async {
    backup.answers.withLock {
      $0.checksums = .success([Self.sum(1)])
      $0.offered = .success([Self.photo("copy", sha1: 1)])
    }
    let backup = backup
    let outcome = await model.deleteCopies(of: trashed) { backup.answers.withLock { $0.offered = .failure(.offline) } }
    #expect(outcome == nil)
    #expect(asked.isEmpty)
  }

  /// Without the bytes of the trashed assets nothing could tell their copies: the sync is not waited for and nothing is asked.
  @Test func withoutChecksumsNothingIsWaitedForOrDeleted() async {
    backup.answers.withLock { $0.offered = .success([Self.photo("copy", sha1: 1)]) }
    let synced = Mutex(0)
    for answer in [Result<Set<Data>, AppError>.success([]), .failure(.offline)] {
      backup.answers.withLock { $0.checksums = answer }
      #expect(await model.deleteCopies(of: trashed) { synced.withLock { $0 += 1 } } == nil)
    }
    #expect(synced.withLock { $0 } == 0)
    #expect(asked.isEmpty)
    #expect(!calls.all.contains("offered"))
  }

  /// Cleanup's caller is gone while the sync is awaited: nothing should be deleted on its behalf.
  @Test func aCancelledDeletionDeletesNothing() async {
    backup.answers.withLock {
      $0.checksums = .success([Self.sum(1)])
      $0.offered = .success([Self.photo("copy", sha1: 1)])
    }
    let (started, start) = AsyncStream.makeStream(of: Void.self)
    let (cancelled, cancel) = AsyncStream.makeStream(of: Void.self)
    let model = model
    let task = Task { @MainActor in
      await model.deleteCopies(of: trashed) {
        start.yield()
        for await _ in cancelled { break }
      }
    }
    for await _ in started { break }
    task.cancel()
    cancel.yield()
    let outcome = await task.value
    #expect(outcome == nil)
    #expect(asked.isEmpty)
  }

  // Choices

  /// The screen shows the choice at once and takes it back when the server's settings refused it.
  @Test func aRefusedChoiceIsUndone() async {
    let first = BackupSettings(isOn: true, syncAlbums: true)
    await model.choose(first)
    #expect(model.settings == first && model.situation.settings == first && !model.hasFailed)
    backup.answers.withLock { $0.choose = .offline }
    await model.choose(BackupSettings(isOn: false))
    #expect(model.settings == first)
    #expect(model.situation.settings == first)
    #expect(model.hasFailed)
    #expect(backup.chosen.withLock { $0 } == [first, BackupSettings(isOn: false)])
  }

  @Test func signedOutNothingIsChosen() async {
    let model = BackupModelTests(signedIn: false)
    await model.model.choose(BackupSettings(isOn: true))
    await model.model.turnOn(true)
    #expect(model.backup.chosen.withLock { $0 }.isEmpty)
    #expect(model.model.settings == nil)
  }

  /// Turning backup on or off changes that alone: the network rules and album sync stay as they were.
  @Test func turningOnKeepsTheRest() async {
    var rules = NetworkRules()
    rules.photosOnCellular = true
    let before = BackupSettings(isOn: false, rules: rules, syncAlbums: true)
    await model.choose(before)
    await model.turnOn(true)
    var on = before
    on.isOn = true
    #expect(model.settings == on)
    #expect(backup.chosen.withLock { $0 }.last == on)
    backup.answers.withLock { $0.choose = .offline }
    await model.turnOn(false)
    #expect(model.settings == on && model.hasFailed)
  }

  /// With nothing read yet, turning it on starts from the defaults.
  @Test func turningOnFromNothing() async {
    await model.turnOn(true)
    #expect(backup.chosen.withLock { $0 } == [BackupSettings(isOn: true)])
  }

  // Failed photos

  @Test func retryingFailedSaysWhenItCannot() async {
    await model.retryFailed()
    #expect(calls.all == ["retryFailed"] && !model.hasFailed)
    backup.answers.withLock { $0.retryFailed = .offline }
    await model.retryFailed()
    #expect(model.hasFailed)
  }

  /// "Try now" looks for the server first, then retries what failed.
  @Test func tryNowChecksTheServerFirst() async {
    await model.tryNow()
    #expect(calls.all == ["check", "retryFailed"])
    backup.answers.withLock { $0.retryFailed = .offline }
    await model.tryNow()
    #expect(model.hasFailed)
  }

  // Deleted on the server, kept on this device

  /// Kept: the chosen of what is offered now, and nothing that is not offered.
  @Test func keptOnDeviceAreTheChosenOfTheOffer() async {
    backup.answers.withLock { $0.offered = .success([Self.photo("a", sha1: 1), Self.photo("b", sha1: 2), Self.photo("c", sha1: 3)]) }
    #expect(await model.keepOnDevice([DeviceKey("a"), DeviceKey("c"), DeviceKey("gone")]) == .keptOff(2))
    #expect(await model.keepOnDevice(nil) == .keptOff(3))
    #expect(backup.keptOff.withLock { $0 } == [[DeviceKey("a"), DeviceKey("c")], [DeviceKey("a"), DeviceKey("b"), DeviceKey("c")]])
  }

  @Test func keptOnDeviceFailsWhenNothingCanBeReadOrKept() async {
    backup.answers.withLock { $0.offered = .failure(.offline) }
    #expect(await model.keepOnDevice(nil) == .failed)
    #expect(backup.keptOff.withLock { $0 }.isEmpty)
    backup.answers.withLock {
      $0.offered = .success([Self.photo("a", sha1: 1)])
      $0.keepOff = .offline
    }
    #expect(await model.keepOnDevice(nil) == .failed)
  }

  // Live Photos whose motion cannot be read

  nonisolated static func standing(_ name: String, _ standing: PhotoStanding, onServer: Bool = false) -> StandingPhoto {
    var photo = StandingPhoto(
      device: DeviceKey(name), row: RowKey(low: 1), name: name, createdAt: 0, sha1: nil, standing: standing, reason: nil)
    photo.photoIsOnServer = onServer
    return photo
  }

  /// The card and its page list those, and no other photo that is not backed up.
  @Test func theyAreTheOnesWhoseMotionCannotBeRead() async throws {
    backup.answers.withLock {
      $0.notBackedUp = [
        Self.standing("a", .noMotion), Self.standing("b", .unreadable), Self.standing("c", .noMotion, onServer: true),
        Self.standing("d", .waiting),
      ]
    }
    #expect(await model.noMotion()?.map(\.name) == ["a", "c"])
    for group in BackupGroup.allCases { #expect(try await model.photos(group, after: nil).0.allSatisfy { $0.standing != .noMotion }) }
  }

  @Test func withoutMotionAndTryAgainAreForTheChosen() async {
    let a = Self.standing("a", .noMotion), c = Self.standing("c", .noMotion, onServer: true)
    #expect(await model.withoutMotion([a, c]) == .withoutMotion(2))
    #expect(await model.retry([c]) == .retried(1))
    #expect(backup.withoutMotion.withLock { $0 } == [[DeviceKey("a"), DeviceKey("c")]])
    #expect(backup.retried.withLock { $0 } == [[DeviceKey("c")]])
    backup.answers.withLock { $0.withoutMotion = .offline }
    #expect(await model.withoutMotion([a]) == .failed)
  }

  /// "Don't upload again" is the kept-off choice there is already; a photo the server has is not kept off it.
  @Test func leavingOutKeepsOffOnlyWhatIsNotOnTheServer() async {
    let a = Self.standing("a", .noMotion), c = Self.standing("c", .noMotion, onServer: true)
    #expect(await model.leaveOut([a, c]) == .keptOff(1))
    #expect(backup.keptOff.withLock { $0 } == [[DeviceKey("a")]])
    #expect(await model.leaveOut([c]) == .keptOff(0))
    #expect(backup.keptOff.withLock { $0 }.count == 1, "nothing to ask the core")
  }
}
