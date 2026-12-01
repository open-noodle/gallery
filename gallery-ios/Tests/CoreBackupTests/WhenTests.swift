@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// When something is sent and when not: settings, network, sessions, sync, who runs it (4.5, 8.1, 8.7).
@Suite(.timeLimit(.minutes(3)))
struct WhenTests {
  /// Photos that are read until the test says otherwise.
  private final class Held: Sendable {
    let reading = Events()
    private let isOver = Shared(false)
    func release() { isOver.value = true }

    func hold(_ phone: Phone) {
      phone.onOpen { [self] id, _, _ in
        reading.add(id)
        while !isOver.value {
          try Task.checkCancellation()
          try await Task.sleep(for: .milliseconds(5))
        }
      }
    }
  }

  /// Uploads that have arrived and are not answered until the test says otherwise.
  private final class Unanswered: Sendable {
    let arrived = Events()
    private let isOver = Shared(false)
    func release() { isOver.value = true }

    func hold(_ cloud: Cloud) {
      cloud.before.value = { [self] request in
        guard request.path == "/api/assets" else { return nil }
        arrived.add("upload")
        while !isOver.value { try? await Task.sleep(for: .milliseconds(5)) }
        return nil
      }
    }
  }

  private func running(_ app: App, _ held: Held, _ count: Int = 1) async -> Task<RunResult, any Error> {
    let task = Task { try await app.run() }
    await eventually("\(count) are on their way", within: 30) { held.reading.all.count >= count }
    return task
  }

  // Settings

  @Test func backupOffUploadsNothingAndSyncAndHashingGoOn() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let result = try await app.run()
      #expect(result.stop == .blocked(.off) && cloud.server.sent("/api/assets").isEmpty)
      #expect(try await app.status().sentence == .blocked(.off))
      app.phone.add("b.HEIC")
      try await app.scan()
      #expect(await app.sync.sync())
      #expect(try await app.engine.parts.facts.find(DeviceKey(app.phone.visible()[0].id))?.sha1 != nil)
    }
  }

  @Test func turnedOffItStopsWhatIsOnItsWayAtOnce() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let held = Held()
      held.hold(app.phone)
      let task = await running(app, held)
      try await app.engine.choose(app.account, BackupSettings(isOn: false))
      #expect(try await task.value.stop == .blocked(.off))
      #expect(cloud.of("anna").isEmpty)
      #expect(try await app.attempts().allSatisfy { $0.error == nil }, "nobody's fault")
      held.release()
      try await app.engine.choose(app.account, BackupSettings(isOn: true))
      #expect(try await app.run().uploaded == 1)
    }
  }

  /// The server has all of it and has not said so.
  @Test(arguments: ["off", "network", "cancelled", "deselected and off"])
  func stoppedInTheLastMomentItIsAskedAboutAndNotSentAgain(_ how: String) async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let unanswered = Unanswered()
      unanswered.hold(cloud)
      let task = Task { try await app.run() }
      await eventually("it arrived", within: 30) { unanswered.arrived.all.count == 1 }
      #expect(try await app.attempts().first?.phase == .sending)
      switch how {
      case "network": app.install.network.set(DeviceNetwork(isExpensive: true))
      case "cancelled": task.cancel()
      case "deselected and off":
        try await app.index.choose(app.account, [Phone.recents: .none])
        try await app.engine.choose(app.account, BackupSettings(isOn: false))
      default: try await app.engine.choose(app.account, BackupSettings(isOn: false))
      }
      _ = try? await task.value
      #expect(try await app.attempts().first?.phase == .checking)
      #expect(try await app.attempts().first?.error == nil)
      unanswered.release()
      cloud.before.value = { _ in nil }
      await eventually("the server went on alone", within: 30) { cloud.of("anna").count == 1 }
      app.install.network.set(DeviceNetwork())
      try await app.choose()
      for _ in 0..<2 { try await app.run() }
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test(arguments: [DeviceNetwork(isCellular: true), DeviceNetwork(isExpensive: true), DeviceNetwork(isConstrained: true)])
  func aNetworkThatCostsStopsWhatIsOnItsWay(_ network: DeviceNetwork) async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let held = Held()
      held.hold(app.phone)
      let task = await running(app, held)
      app.install.network.set(network)
      #expect(try await task.value.stop == .blocked(.noWiFi))
      #expect(cloud.of("anna").isEmpty)
      held.release()
      #expect(try await app.run().stop == .blocked(.noWiFi))
      #expect(try await app.status().sentence == .waiting(left: 1, reason: .noWiFi))
      app.install.network.set(DeviceNetwork())
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func photosAndVideosHaveTheirOwnSwitches() async throws {
    for (photos, videos) in [(true, false), (false, true)] {
      try await app { app, cloud async throws in
        app.phone.add("a.HEIC")
        app.phone.add("b.MOV", isVideo: true)
        try await app.scan()
        app.install.network.set(DeviceNetwork(isCellular: true, isExpensive: true))
        try await app.choose(rules: NetworkRules(photosOnCellular: photos, videosOnCellular: videos))
        try await app.run()
        #expect(cloud.uploads == [photos ? "a.HEIC" : "b.MOV"])
        let status = try await app.status()
        #expect(status.reason == nil && status.photos == (photos ? nil : .noWiFi) && status.videos == (videos ? nil : .noWiFi))
        app.install.network.set(DeviceNetwork())
        try await app.run()
        #expect(cloud.uploads.count == 2)
      }
    }
  }

  @Test func theSwitchTakesEffectOnWhatWaits() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.install.network.set(DeviceNetwork(isCellular: true))
      #expect(try await app.run().stop == .blocked(.noWiFi))
      try await app.engine.choose(app.account, BackupSettings(isOn: true, rules: NetworkRules(photosOnCellular: true)))
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func anAlbumThatIsDeselectedLetsWhatIsOnItsWayArriveAndNothingMore() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app(["a.HEIC", "b.HEIC"], limits: limits) { app, cloud async throws in
      let held = Held()
      held.hold(app.phone)
      let task = await running(app, held)
      try await app.index.choose(app.account, [Phone.recents: .none])
      held.release()
      #expect(try await task.value.uploaded == 1)
      #expect(cloud.uploads == ["b.HEIC"])
      #expect(try await app.run().uploaded == 0)
      #expect(try await app.status().sentence == .noAlbumSelected)
    }
  }

  // Sync

  @Test func nothingIsPlannedBeforeACompleteSyncOfTheSession() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.sync.isBroken.value = true
      #expect(try await app.run().stop == .blocked(.checking))
      #expect(try await app.status().sentence == .blocked(.checking))
      #expect(cloud.server.paths.allSatisfy { !$0.hasPrefix("/api/assets") })
      app.sync.isBroken.value = false
      #expect(try await app.run().uploaded == 1)
      // Another sign-in of the same user.
      app.phone.add("b.HEIC")
      try await app.scan()
      try await app.signIn()
      app.sync.isBroken.value = true
      #expect(try await app.run().stop == .blocked(.checking))
      #expect(cloud.uploads.count == 1)
    }
  }

  @Test func duringAResetNothingIsPlanned() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      try await app.db.write { try $0.beginReset() }
      app.sync.isBroken.value = true
      #expect(try await app.run().stop == .blocked(.checking))
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func nothingIsPlannedWhilePartOfWhatTheServerSaysCannotBeRead() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.sync.holds.value = true
      #expect(try await app.run().stop == .blocked(.cannotReadServer))
      #expect(try await app.status().sentence == .blocked(.cannotReadServer))
      #expect(cloud.uploads.isEmpty)
      app.sync.holds.value = false
      _ = await app.sync.sync()
      #expect(try await app.run().uploaded == 1)
    }
  }

  // Sessions

  @Test func afterAnotherUserSignsInNothingOfTheFirstOnesQueueIsSent() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      let held = Held()
      held.hold(app.phone)
      let task = await running(app, held)
      let annas = app.token
      let manual = try await app.engine.upload([
        try #require(AssetRef(row: RowKey(low: 1), device: DeviceKey(app.phone.visible()[0].id)))
      ])
      #expect(manual.count == 1)
      try await app.signIn("ben")
      held.release()
      _ = try? await task.value
      cloud.server.forget()
      let result = try await app.run()
      #expect(result.stop == .blocked(.off), "another user's backup is another choice")
      #expect(cloud.of("ben").isEmpty && cloud.of("anna").isEmpty)
      #expect(cloud.server.requests.allSatisfy { !$0.cookie.contains(annas) })
      #expect(try await app.engine.manualUploads().isEmpty)
      try await app.choose()
      try await app.run()
      #expect(cloud.of("ben").count == 2 && cloud.of("anna").isEmpty)
    }
  }

  @Test func aSessionThatEndsWhileAPhotoIsOnItsWayCommitsNothingAndTheNextOneAsks() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let arrived = Latch(), go = Latch()
      cloud.after.value = { request, reply in
        guard request.path == "/api/assets" else { return reply }
        arrived.open()
        await go.wait(20)
        return reply
      }
      let account = app.account
      let task = Task { try await app.run() }
      await arrived.wait(20)
      try await app.sessions.signOut()
      go.open()
      _ = try? await task.value
      #expect(try await app.journal.accepted(account).isEmpty)
      cloud.after.value = { $1 }
      try await app.signIn()
      try await app.choose()
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"], "asked and not sent again")
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func a401WhileItIsSentEndsTheSessionAndHoldsNothingAgainstThePhoto() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let account = app.account
      cloud.before.value = { [cloud, token = app.token] request in
        if request.path == "/api/assets" { cloud.change { $0.ended.insert(token) } }
        return nil
      }
      let result = try await app.run()
      #expect(result.stop == .sessionOver || result.stop == .blocked(.signedOutByServer), "\(result.stop)")
      await eventually("expired", within: 20) { app.sessions.state.value == .expired(account) }
      #expect(try await app.journal.attempts(account).allSatisfy { $0.error == nil })
      #expect(try await app.status().sentence == .blocked(.signedOutByServer))
      #expect(try await app.journal.settings(account).isOn, "backup stays on for the same user")
      cloud.before.value = { _ in nil }
      try await app.signIn()
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func signingOutTurnsBackupOffAndNobodySignedInRunsNothing() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let account = app.account
      try await app.sessions.signOut()
      #expect(try await app.journal.settings(account).isOn == false)
      #expect(try await app.run().stop == .sessionOver)
      #expect(try await app.status().sentence == .blocked(.signedOut))
      #expect(cloud.server.sent("/api/assets").isEmpty)
      #expect(try await app.engine.upload([]).isEmpty)
    }
  }

  @Test func everyUploadIsOfTheSessionThatPlannedIt() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let first = app.token
      try await app.run()
      app.phone.add("b.HEIC")
      try await app.scan()
      try await app.signIn()
      cloud.server.forget()
      try await app.run()
      #expect(app.token != first)
      #expect(cloud.server.requests.allSatisfy { !$0.cookie.contains(first + ";") })
    }
  }

  // Who runs it

  @Test func threeAtOnceInFrontAndOneInTheBackground() async throws {
    for (reason, most) in [(RunReason.front, 3), (.background, 1)] {
      try await app((0..<8).map { "\($0).HEIC" }) { app, cloud async throws in
        cloud.before.value = { request in
          if request.path == "/api/assets" { try? await Task.sleep(for: .milliseconds(30)) }
          return nil
        }
        let held = Held()
        held.hold(app.phone)
        let task = Task { try await within(60) { [engine = app.engine] in try await engine.run(reason, RunBudget()) } }
        await eventually("\(most)", within: 30) { held.reading.all.count >= most }
        await aMoment()
        #expect(held.reading.all.count == most)
        held.release()
        #expect(try await task.value.uploaded == 8)
        #expect(cloud.state.withLock { $0.most } <= most)
      }
    }
  }

  @Test func whoeverRunsItRunsTheSameUploader() async throws {
    try await app((0..<6).map { "\($0).HEIC" }) { app, cloud async throws in
      async let one = app.run()
      async let two = app.run(RunBudget(), .background)
      let results = try await [one, two]
      #expect(results.allSatisfy { $0.stop == .done })
      #expect(cloud.uploads.count == 6)
    }
  }

  @Test func aBudgetEndsARunAndWhatIsOnItsWayArrives() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app((0..<5).map { "\($0).HEIC" }, limits: limits) { app, cloud async throws in
      let result = try await app.run(RunBudget(uploads: 2))
      #expect(result.stop == .budget && result.uploaded == 2 && cloud.uploads.count == 2)
      #expect(try await app.run(RunBudget(time: .zero)).stop == .budget)
      #expect(cloud.uploads.count == 2)
      #expect(try await app.run().uploaded == 3)
    }
  }

  @Test func oneThatHasHadEnoughLeavesTheOthersToIt() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app((0..<6).map { "\($0).HEIC" }, limits: limits) { app, cloud async throws in
      let held = Held()
      held.hold(app.phone)
      let all = await running(app, held)
      let some = Task { try await app.run(RunBudget(uploads: 2)) }
      await aMoment()
      held.release()
      #expect(try await some.value.stop == .budget)
      #expect(try await all.value.stop == .done)
      #expect(cloud.uploads.count == 6)
    }
  }

  @Test func cancellingTheLastOneStopsWhatIsOnItsWayAndTheNextRunAsksFirst() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let held = Held()
      held.hold(app.phone)
      let one = await running(app, held), two = Task { try await app.run() }
      await aMoment()
      one.cancel()
      _ = try? await one.value
      await aMoment()
      #expect(app.engine.running.value.count == 1, "somebody still runs it")
      two.cancel()
      _ = try? await two.value
      #expect(app.engine.running.value.isEmpty && cloud.of("anna").isEmpty)
      #expect(try await app.attempts().isEmpty, "nothing had gone out")
      held.release()
      cloud.forget()
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.checks.count == 1)
    }
  }

  @Test func aPhotoTakenWhileItRunsGoesBeforeTheRest() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    limits.check = 2
    try await app((0..<6).map { "\($0).HEIC" }, limits: limits) { app, cloud async throws in
      await app.engine.start()
      let first = Shared(true)
      cloud.before.value = { [app] request in
        guard request.path == "/api/assets", first.value else { return nil }
        first.value = false
        app.phone.add("new.HEIC")
        try? await app.scan()
        return nil
      }
      try await app.run()
      let at = try #require(cloud.uploads.firstIndex(of: "new.HEIC"))
      #expect(at <= 2, "\(cloud.uploads)")
      #expect(cloud.uploads.count == 7)
    }
  }

  // What shows

  @Test func whatShowsOfIt() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let row = try #require(try await app.engine.parts.facts.find(DeviceKey(app.phone.visible()[0].id))).row
      let held = Held(), unanswered = Unanswered()
      held.hold(app.phone)
      unanswered.hold(cloud)
      let task = await running(app, held)
      var shown = try #require(app.engine.running.value.first)
      #expect(
        shown.name == "a.HEIC" && shown.kind == .automatic && shown.step == .preparing && shown.row == row && shown.total == nil)
      #expect(app.engine.tiles.value[row] == .sending(0))
      #expect(try await app.status().sentence == .uploading(left: 1))
      held.release()
      let size = Int64(bytes("a.HEIC").utf8.count)
      await eventually("all of it is sent", within: 30) { app.engine.running.value.first?.sent == size }
      shown = try #require(app.engine.running.value.first)
      #expect(shown.step == .sending && shown.total == size && app.engine.tiles.value[row] == .sending(1))
      unanswered.release()
      _ = try await task.value
      #expect(app.engine.running.value.isEmpty && app.engine.tiles.value[row] == nil, "sync says it now")
      #expect(app.engine.lastRun.value == .done)
    }
  }

  @Test func aFailedOneShowsOnItsTile() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let row = try #require(try await app.engine.parts.facts.find(DeviceKey(app.phone.visible()[0].id))).row
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"no"}"#, 400) : nil }
      try await app.run()
      #expect(app.engine.tiles.value[row] == .failed)
      try await app.engine.retryFailed()
      #expect(app.engine.tiles.value[row] == nil)
      cloud.before.value = { _ in nil }
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func bytesAndSpeed() {
    let now = Shared<Int64>(0)
    let board = UploadBoard { now.value }
    let item = BackupItem(
      row: RowKey(low: 1), device: DeviceKey("d"), task: .upload, name: "n", sha1: nil, pairedSha1: nil, previousSha1: nil,
      version: DeviceVersion(adjustedAt: nil, createdAt: 0, width: nil, height: nil, resourceName: ""), isLivePhoto: false,
      inCloud: false,
      type: .image, isInherited: false
    )
    board.show(item, .manual, .sending, sent: 0, total: 10_000_000)
    for step in 1...4 {
      now.value += 500
      board.show(item, .manual, .sending, sent: Int64(step) * 1_000_000, total: 10_000_000)
    }
    let shown = board.running.value.first
    #expect(shown?.sent == 4_000_000 && shown?.speed == 2_000_000 && shown?.kind == .manual)
    #expect(board.tiles.value[RowKey(low: 1)] == .sending(0.4))
    board.show(item, .manual, .sending, sent: 4_000_001, total: 10_000_000)
    #expect(board.running.value.first?.sent == 4_000_000, "not worth telling")
    // It went on for long at another speed: only the last seconds count.
    now.value += 60_000
    board.show(item, .manual, .sending, sent: 5_000_000, total: 10_000_000)
    now.value += 1_000
    board.show(item, .manual, .sending, sent: 5_500_000, total: 10_000_000)
    #expect(board.running.value.first?.speed == 500_000)
    board.over(DeviceKey("d"))
    #expect(board.running.value.isEmpty)
  }

  @Test func onlyThePickedPhotosIsNeverAll() async throws {
    try await app(["a.HEIC"]) { app, _ async throws in
      app.phone.access(.limited)
      try await app.scan()
      try await app.run()
      #expect(try await app.status().sentence == .backedUp(1, onlyPicked: true))
    }
  }

  @Test func theStatusFollowsByItself() async throws {
    try await app(["a.HEIC"]) { app, _ async throws in
      await app.engine.start()
      try await app.run()
      await eventually("backed up", within: 30) {
        app.clock.advance(.seconds(1))
        return app.engine.status.value?.sentence == .backedUp(1, onlyPicked: false)
      }
      app.phone.add("b.HEIC")
      try await app.scan()
      await eventually("one more", within: 30) {
        app.clock.advance(.seconds(1))
        return app.engine.status.value?.totals?.waiting == 1
      }
    }
  }
}
