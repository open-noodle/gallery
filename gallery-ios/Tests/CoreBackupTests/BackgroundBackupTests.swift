@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreDevice
import CoreModel
import Foundation
import Synchronization
import Testing

/// What iOS offers, as the app sees it.
final class FakeBackground: BackgroundSystem {
  struct State: Sendable {
    var wanted: [RunKind: Int64] = [:]
    var remindAt: Int64?
    var reminders = 0
    var refuses = false
    var continued = 0
    var cancelled = 0
    /// Each time the notice that the server ended the session is shown (true) or taken away (false).
    var sessionEnded: [Bool] = []
    /// What each run that sent photos without a screen up said it sent.
    var completed: [Int] = []
  }

  let state = Mutex(State())
  var now: State { state.withLock { $0 } }

  func submit(_ kind: RunKind, at: Int64) -> Bool {
    state.withLock { state in
      if state.refuses { return false }
      state.wanted[kind] = at
      return true
    }
  }

  func cancelAll() {
    state.withLock { state in
      state.wanted = [:]
      state.cancelled += 1
    }
  }

  func beginContinued() -> Bool {
    state.withLock { state in
      state.continued += 1
      return !state.refuses
    }
  }

  func remind(at: Int64?) {
    state.withLock { state in
      state.remindAt = at
      state.reminders += 1
    }
  }

  func sessionEnded(_ isShown: Bool) { state.withLock { $0.sessionEnded.append(isShown) } }

  func conditions() -> String { "fake" }

  func completed(_ uploaded: Int) { state.withLock { $0.completed.append(uploaded) } }
}

final class FakeExecution: Execution {
  private let over = Later<Bool>()
  private let shown = Mutex<[(Int64, Int64)]>([])
  var progress: [(Int64, Int64)] { shown.withLock { $0 } }
  var isOver: Bool { over.isFinished }
  func finish(_ isDone: Bool) { over.finish(.success(isDone)) }
  func progress(_ done: Int64, of all: Int64) { shown.withLock { $0.append((done, all)) } }

  /// Whether the run was done. Fails instead of hanging.
  func end() async throws -> Bool { try await within(20) { [over] in try await over.value() } }
}

/// Runs while no screen is up, and what they leave behind.
@Suite(.timeLimit(.minutes(2)))
struct BackgroundBackupTests {
  private final class Rig: Sendable {
    let cloud: Cloud
    let install = Install()
    let system = FakeSystem()
    let jobs = FakeBackground()
    init() async throws { cloud = try await Cloud() }

    func app() async throws -> (App, BackgroundBackup) {
      let app = try await App(install, cloud, system: system)
      let background = BackgroundBackup(app.engine, app.sessions, app.index, app.sync, jobs, foreground: app.foreground)
      await app.engine.start()
      background.start()
      return (app, background)
    }
  }

  private func rig(
    _ photos: [String] = ["a.HEIC"], isOn: Bool = true, _ body: (Rig, App, BackgroundBackup) async throws -> Void
  ) async throws {
    let rig = try await Rig()
    let (app, background) = try await rig.app()
    try await app.signIn()
    for name in photos { app.phone.add(name) }
    try await app.scan()
    try await app.choose(isOn)
    try await body(rig, app, background)
    await background.stop()
    await app.close()
    rig.cloud.stop()
  }

  private func run(_ background: BackgroundBackup, _ kind: RunKind) async throws -> Bool {
    let execution = FakeExecution()
    background.began(kind, execution)
    return try await execution.end()
  }

  private func runs(_ app: App) async throws -> [BackgroundRun] { try await app.journal.runs(app.account, limit: 20) }

  // What each does

  @Test func aRefreshLooksAtTheLibraryAsksAndHandsOver() async throws {
    try await rig { rig, app, background async throws in
      #expect(try await run(background, .refresh))
      #expect(rig.system.files.count == 1 && rig.cloud.uploads.isEmpty)
      let run = try #require(try await runs(app).first)
      #expect(run.kind == .refresh && run.end == RunEnd(.done) && run.handed == 1 && run.conditions == "fake")
      #expect(run.endedAt != nil)
    }
  }

  /// The widgets' photos are prepared in the same runs; a run ends once they are, and the others do not wait for them.
  @Test func refreshAndProcessingAlsoRunTheAppsOtherWorkAndEndAfterIt() async throws {
    try await rig { _, _, background async throws in
      let seen = Mutex<[RunKind]>([]), gate = Later<Void>()
      background.alsoRun { kind in
        seen.withLock { $0.append(kind) }
        _ = try? await gate.value()
      }
      let execution = FakeExecution()
      background.began(.refresh, execution)
      while seen.withLock({ $0.isEmpty }) { await Task.yield() }
      try await Task.sleep(for: .milliseconds(200))
      #expect(!execution.isOver)
      gate.finish(.success(()))
      #expect(try await execution.end())
      #expect(try await run(background, .processing))
      _ = try await run(background, .woken)
      _ = try await run(background, .left)
      #expect(seen.withLock { $0 } == [.refresh, .processing])
    }
  }

  @Test func aProcessingRunSendsByItselfOneAtATime() async throws {
    try await rig(["a.HEIC", "b.HEIC", "c.HEIC"]) { rig, app, background async throws in
      #expect(try await run(background, .processing))
      #expect(rig.cloud.uploads.count == 3 && rig.system.files.isEmpty)
      #expect(rig.cloud.state.withLock { $0.most } == 1)
      #expect(try await runs(app).first?.uploaded == 3)
    }
  }

  /// Backup completed (slice 7): a run without a screen up that sent photos says how many; one that sent none, or one while the
  /// app is in front, says nothing. Whether the user wants to hear it is the system's half to decide.
  @Test func aRunThatSentPhotosWithoutAScreenSaysHowMany() async throws {
    try await rig(["a.HEIC", "b.HEIC"]) { rig, app, background async throws in
      #expect(try await run(background, .processing))
      #expect(rig.jobs.now.completed == [2])
      #expect(try await run(background, .processing))
      #expect(rig.jobs.now.completed == [2], "nothing more was sent")
      app.phone.add("c.HEIC")
      try await app.scan()
      app.foreground.set(true)
      #expect(try await run(background, .processing))
      #expect(rig.jobs.now.completed == [2], "the app was in front")
    }
  }

  @Test func backUpNowSendsThreeAtATimeAndShowsHowFarItIs() async throws {
    try await rig(["a.HEIC", "b.HEIC", "c.HEIC", "d.HEIC"]) { rig, app, background async throws in
      app.foreground.set(true)
      #expect(await background.backUpNow() == .continued)
      _ = await app.sync.sync()
      await app.engine.refreshStatus()
      let three = Latch(), coming = Shared(0)
      rig.cloud.before.value = { request in
        guard request.path == "/api/assets" else { return nil }
        coming.change { $0 += 1 }
        if coming.value == 3 { three.open() }
        await three.wait()
        return nil
      }
      let execution = FakeExecution()
      background.began(.continued, execution)
      #expect(try await execution.end())
      #expect(rig.cloud.uploads.count == 4 && three.isOpen)
      #expect(!execution.progress.isEmpty)
      #expect(execution.progress.allSatisfy { $0.0 >= 0 && $0.0 <= $0.1 })
    }
  }

  @Test func backUpNowIsOnlyBegunInFrontAndSaysWhenItIsRefused() async throws {
    try await rig { rig, app, background async throws in
      #expect(await background.backUpNow() == .nothing)
      #expect(rig.jobs.now.continued == 0)
      app.foreground.set(true)
      rig.jobs.state.withLock { $0.refuses = true }
      #expect(await background.backUpNow() == .inFront)
      try await app.sessions.signOut()
      #expect(await background.backUpNow() == .nothing)
    }
  }

  /// Also in front, where nothing new would wake the uploader.
  @Test func backUpNowTriesWhatFailedAgain() async throws {
    try await rig { rig, app, background async throws in
      rig.cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"no","statusCode":400}"#, 400) : nil }
      try await app.run()
      #expect(try await app.attempts().first?.isDue(app.install.wall.value) == false)
      rig.cloud.before.value = { _ in nil }
      let front = ForegroundBackup(app.engine, app.sessions, foreground: app.foreground)
      app.foreground.set(true)
      front.start()
      _ = await app.engine.lastRun.first { $0 != nil }
      _ = await background.backUpNow()
      try await within(10) { [cloud = rig.cloud] in
        while cloud.uploads.isEmpty { try await Task.sleep(for: .milliseconds(10)) }
      }
      await front.stop()
    }
  }

  /// Flutter: "lists a new batch only after the remote sync finished", "does not list a new batch when the remote sync fails".
  @Test(arguments: [RunKind.refresh, .processing, .woken, .left])
  func nothingIsPlannedBeforeASync(_ kind: RunKind) async throws {
    try await rig { rig, app, background async throws in
      app.sync.isBroken.value = true
      let execution = FakeExecution()
      background.began(kind, execution)
      while !execution.isOver {
        // The one with minutes waits for the server for a while.
        if kind == .processing, !app.clock.sleeping.isEmpty { app.clock.advance(.seconds(120)) }
        try await Task.sleep(for: .milliseconds(5))
      }
      #expect(rig.system.files.isEmpty && rig.cloud.uploads.isEmpty && rig.cloud.checks.isEmpty)
      #expect(try await runs(app).first?.end == RunEnd(.blocked, "checking"))
      app.sync.isBroken.value = false
      _ = try await run(background, kind)
      #expect(rig.system.files.count + rig.cloud.uploads.count == 1)
    }
  }

  /// Flutter: "does not list a new batch when the run times out before the remote sync finished".
  @Test func aRunThatEndsBeforeTheSyncDoesPlansNothing() async throws {
    let rig = try await Rig()
    let gate = Latch(), asked = Latch()
    let app = try await App(rig.install, rig.cloud, system: rig.system)
    let slow = SlowSync(app.sync, gate, asked)
    let background = BackgroundBackup(app.engine, app.sessions, app.index, slow, rig.jobs, foreground: app.foreground)
    background.start()
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    let execution = FakeExecution()
    background.began(.refresh, execution)
    await asked.wait()
    background.expired(.refresh)
    gate.open()
    #expect(try await !execution.end())
    #expect(rig.system.files.isEmpty && rig.cloud.checks.isEmpty)
    #expect(try await runs(app).first?.end?.why == .expired)
    await background.stop()
    await app.close()
    rig.cloud.stop()
  }

  /// Found in review: the seconds of a short run were counted from after the scan and the sync, so a run whose sync took most of
  /// them still began handing over when the system was about to take it back.
  @Test func aShortRunCountsItsSecondsFromWhenTheSystemGaveThem() async throws {
    let rig = try await Rig()
    let gate = Latch(), asked = Latch()
    let app = try await App(rig.install, rig.cloud, system: rig.system)
    let slow = SlowSync(app.sync, gate, asked)
    let background = BackgroundBackup(app.engine, app.sessions, app.index, slow, rig.jobs, foreground: app.foreground)
    background.start()
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    let execution = FakeExecution()
    background.began(.refresh, execution)
    await asked.wait()
    app.clock.advance(BackgroundBackup.short)
    gate.open()
    _ = try await execution.end()
    #expect(rig.system.files.isEmpty && rig.cloud.checks.isEmpty)
    await background.stop()
    await app.close()
    rig.cloud.stop()
  }

  /// Found in review: after a wake-up by the system's uploads nothing ended the run, and the system waits only so long for it.
  /// Every short run ends by itself before the system's seconds are over.
  @Test(arguments: [RunKind.woken, .refresh, .left])
  func aShortRunThatDoesNotEndIsEndedBeforeTheSystemDoes(_ kind: RunKind) async throws {
    try await rig { rig, app, background async throws in
      let stuck = Latch()
      rig.system.onStart {
        stuck.open()
        try await Task.sleep(for: .seconds(600))
      }
      let execution = FakeExecution()
      background.began(kind, execution)
      // Once the run is stuck, with its watch begun.
      await stuck.wait()
      try await within(10) { [clock = app.clock] in
        while !clock.sleeping.contains(BackgroundBackup.deadline) { try await Task.sleep(for: .milliseconds(5)) }
      }
      app.clock.advance(BackgroundBackup.deadline - .seconds(1))
      await aMoment()
      #expect(!execution.isOver && rig.system.files.isEmpty)
      app.clock.advance(.seconds(1))
      #expect(try await !execution.end())
      #expect(try await runs(app).first?.end?.why == .expired)
    }
  }

  /// Flutter: "resumes pending uploads without waiting for the remote sync": they are the system's, and go without the app.
  @Test func whatWasHandedOverIsHeardWithoutASync() async throws {
    try await rig { rig, app, background async throws in
      _ = try await run(background, .refresh)
      app.sync.isBroken.value = true
      await rig.system.send()
      await rig.system.finish()
      #expect(try await app.journal.accepted(app.account).count == 1)
    }
  }

  @Test func whenTheSystemHasSentWhatItHadTheNextIsHandedOver() async throws {
    try await rig([]) { rig, app, background async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      _ = try await run(background, .refresh)
      await rig.system.send()
      await rig.system.finish()
      #expect(rig.system.files.count == 1, "the photo after its video")
      #expect(try await runs(app).map(\.kind) == [.woken, .refresh])
      app.foreground.set(true)
      await rig.system.send()
      await rig.system.finish()
      #expect(try await runs(app).count == 2, "in front the app does it")
    }
  }

  @Test func checksumsThatAreMadeMeanwhileAreWaitedFor() async throws {
    try await rig([]) { rig, app, background async throws in
      app.phone.add("a.HEIC")
      await app.index.refresh()
      app.index.hashing.set(HashStatus(phase: .running, counts: counts(hashed: 0, waiting: 1)))
      let execution = FakeExecution()
      background.began(.refresh, execution)
      _ = await app.engine.lastRun.first { $0 == .done }
      try await app.scan()
      app.index.hashing.set(HashStatus(phase: .upToDate, counts: counts(hashed: 1, waiting: 0)))
      #expect(try await execution.end())
      #expect(rig.system.files.count == 1)
    }
  }

  private func counts(hashed: Int, waiting: Int) -> HashCounts {
    var counts = HashCounts()
    counts.hashed = hashed
    counts.waiting = waiting
    return counts
  }

  @Test func withBackupOffOnlyWhatIsKnownIsKeptUpToDate() async throws {
    try await rig(isOn: false) { rig, app, background async throws in
      #expect(try await run(background, .refresh))
      #expect(app.sync.runs.value == 1 && rig.system.files.isEmpty && rig.cloud.checks.isEmpty)
      #expect(rig.jobs.now.remindAt == nil)
    }
  }

  @Test func whatTheUserAskedForGoesWithBackupOff() async throws {
    try await rig(isOn: false) { rig, app, background async throws in
      let key = DeviceKey(app.phone.visible()[0].id)
      let row = try #require(try await app.engine.parts.facts.find(key)).row
      _ = try await app.engine.upload([try #require(AssetRef(row: row, device: key))])
      #expect(try await run(background, .refresh))
      #expect(rig.system.files.count == 1)
    }
  }

  // Being left

  @Test func whatIsOnItsWayWhenTheAppIsLeftIsNotStopped() async throws {
    try await rig { rig, app, background async throws in
      let held = Latch(), goOn = Latch()
      rig.cloud.before.value = { request in
        guard request.path == "/api/assets" else { return nil }
        held.open()
        await goOn.wait()
        return nil
      }
      let front = ForegroundBackup(app.engine, app.sessions, foreground: app.foreground) { await background.tookOver() }
      app.foreground.set(true)
      front.start()
      await held.wait()
      let execution = FakeExecution()
      background.left(execution)
      app.foreground.set(false)
      _ = await app.engine.heldFor.first { $0 == [.handOver] }
      goOn.open()
      #expect(try await execution.end())
      #expect(rig.cloud.uploads == ["a.HEIC"])
      #expect(try await runs(app).first?.uploaded == 1)
      await front.stop()
    }
  }

  @Test func leavingTheAppWithNothingToDoIsNoRun() async throws {
    try await rig([]) { _, app, background async throws in
      try await app.run()
      await app.engine.refreshStatus()
      #expect(try await run(background, .left))
      #expect(try await runs(app).isEmpty)
    }
  }

  // Ends

  @Test func whatTheSystemEndsIsWrittenDownAndNothingIsLostOrSentTwice() async throws {
    try await rig { rig, app, background async throws in
      let held = Latch(), goOn = Latch()
      rig.cloud.after.value = { request, reply in
        guard request.path == "/api/assets" else { return reply }
        held.open()
        await goOn.wait()
        return reply
      }
      let execution = FakeExecution()
      background.began(.processing, execution)
      await held.wait()
      background.expired(.processing)
      #expect(try await !execution.end())
      goOn.open()
      rig.cloud.after.value = { $1 }
      #expect(try await runs(app).first?.end?.why == .expired)
      #expect(try await app.attempts().map(\.phase) == [.checking])
      #expect(try await run(background, .processing))
      #expect(rig.cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func aRunTheProcessDidNotSurviveIsWrittenDownAtTheNextStart() async throws {
    let rig = try await Rig()
    var (app, background) = try await rig.app()
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    let held = Latch()
    rig.cloud.before.value = { request in
      guard request.path == "/api/assets" else { return nil }
      held.open()
      await forever()
      return nil
    }
    background.began(.processing, FakeExecution())
    await held.wait()
    app.wire.endAll()
    await app.journal.close()
    await app.db.close()
    rig.cloud.before.value = { _ in nil }
    (app, background) = try await rig.app()
    #expect(try await run(background, .refresh))
    #expect(try await runs(app).map { $0.end?.why } == [.done, .died])
    await background.stop()
    await app.close()
    rig.cloud.stop()
  }

  @Test(arguments: [
    (BackupReason.noWiFi, "noWiFi"), (.offline, "offline"), (.noPhotoAccess, "noPhotoAccess"), (.quotaFull, "quotaFull"),
  ])
  func whyNothingWasDoneIsKept(_ reason: BackupReason, _ text: String) async throws {
    try await rig { rig, app, background async throws in
      switch reason {
      case .noWiFi: app.install.network.set(DeviceNetwork(isCellular: true, isExpensive: true))
      case .offline: app.install.network.set(DeviceNetwork(isConnected: false))
      case .noPhotoAccess: app.phone.change { $0.access = .denied }
      default: rig.cloud.change { $0.quotas["anna"] = 0 }
      }
      await app.index.refresh()
      _ = try await run(background, .processing)
      #expect(try await runs(app).first?.end == RunEnd(.blocked, text))
    }
  }

  @Test func aServerThatIsAwayIsWaitedForAWhileAndThenLeftForLater() async throws {
    try await rig { rig, app, background async throws in
      rig.cloud.before.value = { _ in Reply(hangsUp: true) }
      let execution = FakeExecution()
      background.began(.processing, execution)
      var waited: [Duration] = []
      while !execution.isOver {
        if let sleeping = app.clock.sleeping.first(where: { BackgroundBackup.patience.contains($0) }) {
          waited.append(sleeping)
          app.clock.advance(sleeping)
        }
        try await Task.sleep(for: .milliseconds(5))
      }
      #expect(waited == BackgroundBackup.patience)
      #expect(try await runs(app).first?.end?.why == .blocked)
      // A short one does not wait.
      _ = try await run(background, .refresh)
    }
  }

  // What is asked of the system

  @Test func thereIsAlwaysAnotherRunAndItComesLaterTheLessThereIsToDo() async throws {
    try await rig { rig, app, background async throws in
      app.install.network.set(DeviceNetwork(isCellular: true, isExpensive: true))
      var afters: [Int64] = []
      for _ in 0..<5 {
        _ = try await run(background, .refresh)
        afters.append(try #require(rig.jobs.now.wanted[.refresh]) - app.install.wall.value)
      }
      #expect(afters == [30, 60, 240, 240, 240].map { $0 * 60_000 })
      #expect(rig.jobs.now.wanted[.processing] == app.install.wall.value + 3_600_000)
      app.install.network.set(DeviceNetwork())
      _ = try await run(background, .refresh)
      #expect(rig.jobs.now.wanted[.refresh] == app.install.wall.value + 15 * 60_000)
    }
  }

  @Test func aRefusalIsNoEnd() async throws {
    try await rig { rig, _, background async throws in
      rig.jobs.state.withLock { $0.refuses = true }
      #expect(try await run(background, .refresh))
      #expect(rig.system.files.count == 1)
    }
  }

  /// A start after a restart of the device or an update.
  @Test func everyStartAsksForRunsAgain() async throws {
    let rig = try await Rig()
    var (app, background) = try await rig.app()
    try await app.signIn()
    await background.reconcile()
    #expect(rig.jobs.now.wanted.count == 2)
    await background.stop()
    await app.close()
    rig.jobs.state.withLock { $0.wanted = [:] }
    (app, background) = try await rig.app()
    await background.reconcile()
    #expect(rig.jobs.now.wanted.count == 2)
    try await app.sessions.signOut()
    await background.reconcile()
    #expect(rig.jobs.now.wanted.isEmpty && rig.jobs.now.remindAt == nil, "signed out there is nothing")
    _ = try await run(background, .refresh)
    #expect(rig.jobs.now.wanted.isEmpty)
    await background.stop()
    await app.close()
    rig.cloud.stop()
  }

  // Being told that backup has not finished for long

  @Test func theNoticeMovesWithEveryCompleteBackup() async throws {
    try await rig { rig, app, background async throws in
      await background.reconcile()
      let since = app.install.wall.value
      #expect(rig.jobs.now.remindAt == since + BackgroundBackup.stale, "counted from when it was turned on")
      app.later(3_600_000)
      _ = try await run(background, .processing)
      await app.engine.refreshStatus()
      try await within(10) { [jobs = rig.jobs] in
        while jobs.now.remindAt != since + 3_600_000 + BackgroundBackup.stale { try await Task.sleep(for: .milliseconds(5)) }
      }
      #expect(try await app.journal.health(app.account).goodAt == since + 3_600_000)
    }
  }

  @Test func whatWaitsIsNoCompleteBackup() async throws {
    try await rig(["a.HEIC", "b.HEIC"]) { rig, app, background async throws in
      rig.cloud.before.value = { request in
        request.path == "/api/assets" && request.text.contains("b.HEIC") ? .json(#"{"message":"no"}"#, 400) : nil
      }
      _ = try await run(background, .processing)
      await app.engine.refreshStatus()
      try await Task.sleep(for: .milliseconds(100))
      #expect(try await app.journal.health(app.account).goodAt == nil)
    }
  }

  /// Found in review: a photo the hasher gave up on left "waiting", so the rest made a complete backup and the notice never came.
  /// It is still tried again, later and later up to once a day; until it is read, backup is not complete.
  @Test func aPhotoThatCannotBeReadIsNoCompleteBackup() async throws {
    try await rig(["a.HEIC", "b.HEIC"]) { rig, app, background async throws in
      let unread = try #require(app.phone.visible().first { $0.name == "b.HEIC" })
      app.phone.onOpen { photo, _, _ in if photo == unread.id { throw PhotoReadError.unreadable("x") } }
      try await app.db.write {
        try $0.execute("UPDATE device_asset SET state = 'unreadable', checksum = NULL WHERE id = ?1", unread.id)
      }
      _ = try await run(background, .processing)
      #expect(rig.cloud.uploads == ["a.HEIC"])
      await app.engine.refreshStatus()
      #expect(app.engine.status.value?.totals?.unreadable == 1)
      try await Task.sleep(for: .milliseconds(100))
      #expect(try await app.journal.health(app.account).goodAt == nil)
    }
  }

  /// A Live Photo whose video cannot be read waits for the user, out of what waits for uploads: it is no complete backup either,
  /// so the notice still comes until the user chose.
  @Test func aLivePhotoWhoseMotionCannotBeReadIsNoCompleteBackup() async throws {
    try await rig(["a.HEIC"]) { rig, app, background async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      app.phone.onOpen { _, part, _ in if part == .pairedVideo { throw PhotoReadError.gone } }
      _ = try await run(background, .processing)
      #expect(rig.cloud.uploads == ["a.HEIC"])
      await app.engine.refreshStatus()
      let totals = try #require(app.engine.status.value?.totals)
      #expect((totals.noMotion, totals.waiting) == (1, 0))
      try await Task.sleep(for: .milliseconds(100))
      #expect(try await app.journal.health(app.account).goodAt == nil)
    }
  }

  @Test func itIsToldOnceAndNotAgainAtEveryStart() async throws {
    try await rig { rig, app, background async throws in
      await background.reconcile()
      let due = try #require(rig.jobs.now.remindAt)
      app.later(BackgroundBackup.stale + 1)
      let before = rig.jobs.now.reminders
      await background.reconcile()
      #expect(rig.jobs.now.reminders == before && rig.jobs.now.remindAt == due)
    }
  }

  @Test func turningBackupOffTakesTheNoticeAway() async throws {
    try await rig { rig, app, background async throws in
      await background.reconcile()
      #expect(rig.jobs.now.remindAt != nil)
      try await app.choose(false)
      try await within(10) { [jobs = rig.jobs, clock = app.clock] in
        while jobs.now.remindAt != nil {
          // What follows the journal looks at most once a second.
          clock.advance(.seconds(1))
          try await Task.sleep(for: .milliseconds(5))
        }
      }
    }
  }

  /// Found in review: a session the server ended took every run and the notice away, and said nothing, so nothing was backed up
  /// until the user happened to open the app.
  @Test func aSessionTheServerEndsIsToldOfAtOnceAndOnlyOnce() async throws {
    try await rig { rig, app, background async throws in
      await background.reconcile()
      #expect(!rig.jobs.now.sessionEnded.contains(true))
      rig.cloud.change { [token = app.token] in $0.ended.insert(token) }
      let account = app.account
      _ = try await run(background, .processing)
      await eventually("expired", within: 20) { app.sessions.state.value == .expired(account) }
      try await within(10) { [jobs = rig.jobs] in
        while !jobs.now.sessionEnded.contains(true) { try await Task.sleep(for: .milliseconds(5)) }
      }
      await background.reconcile()
      #expect(rig.jobs.now.sessionEnded.filter { $0 } == [true], "once")
      rig.cloud.change { $0.ended = [] }
      try await app.signIn()
      await background.reconcile()
      #expect(rig.jobs.now.sessionEnded.last == false, "a sign-in takes it away")
    }
  }

  /// One the user ended is no news to them, and one that was over before this process began was told by the one that saw it end.
  @Test func signingOutOrStartingAfterTheEndTellsNothing() async throws {
    let rig = try await Rig()
    var (app, background) = try await rig.app()
    try await app.signIn()
    try await app.choose()
    await background.reconcile()
    try await app.sessions.signOut()
    await background.reconcile()
    #expect(!rig.jobs.now.sessionEnded.contains(true))
    await background.stop()
    await app.close()
    (app, background) = try await rig.app()
    try await app.signIn()
    try await app.choose()
    let account = app.account
    rig.cloud.change { [token = app.token] in $0.ended.insert(token) }
    _ = try? await app.run()
    await eventually("expired", within: 20) { app.sessions.state.value == .expired(account) }
    await background.stop()
    await app.close()
    rig.jobs.state.withLock { $0.sessionEnded = [] }
    (app, background) = try await rig.app()
    await background.reconcile()
    #expect(app.sessions.state.value == .expired(account))
    #expect(!rig.jobs.now.sessionEnded.contains(true))
    await background.stop()
    await app.close()
    rig.cloud.stop()
  }

  @Test func theReportSaysWhatRanAndWhenAllWasBackedUp() async throws {
    try await rig { _, app, background async throws in
      _ = try await run(background, .processing)
      #expect(background.report.value.runs.first?.kind == .processing)
      #expect(background.report.value.onSince == app.install.wall.value)
      try await app.sessions.signOut()
      await background.reconcile()
      #expect(background.report.value == BackgroundReport())
    }
  }

  @Test func progressNeverGoesPastWhatThereWas() {
    var counter = ProgressCounter()
    #expect(counter.of(left: 4, sending: 0) == (0, 4000))
    #expect(counter.of(left: 3, sending: 0.5) == (1500, 4000))
    #expect(counter.of(left: 10, sending: 0) == (0, 10_000), "there is more than it seemed")
    #expect(counter.of(left: 1, sending: 3) == (10_000, 10_000))
    #expect(counter.of(left: 0, sending: 1) == (10_000, 10_000))
    var none = ProgressCounter()
    #expect(none.of(left: 0, sending: 0) == (0, 1000))
  }
}

/// A sync that waits.
private final class SlowSync: SyncStatusPort {
  private let sync: FakeSync
  private let gate: Latch
  private let asked: Latch

  init(_ sync: FakeSync, _ gate: Latch, _ asked: Latch) {
    self.sync = sync
    self.gate = gate
    self.asked = asked
  }

  var status: LiveValue<SyncStatus> { sync.status }
  var preferences: LiveValue<UserPreferences?> { sync.preferences }
  var release: LiveValue<ServerRelease?> { sync.release }
  func edited() -> AsyncStream<RemoteId> { sync.edited() }
  func request() {}
  func sync() async -> Bool {
    asked.open()
    await gate.wait()
    return await sync.sync()
  }
  func resync() async -> Bool { await sync() }
}
