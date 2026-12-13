@testable import CoreAPI
@testable import CoreBackup
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// Files the system sends while the app may not run.
@Suite(.timeLimit(.minutes(2)))
struct HandOverTests {
  private struct Rig {
    let cloud: Cloud
    let install = Install()
    let system = FakeSystem()

    func app(limits: UploadLimits = UploadLimits()) async throws -> App {
      let app = try await App(install, cloud, limits: limits, system: system)
      await app.engine.start()
      return app
    }
  }

  private func rig(
    _ photos: [String] = ["a.HEIC"], limits: UploadLimits = UploadLimits(), rules: NetworkRules = NetworkRules(),
    _ body: (Rig, App) async throws -> Void
  ) async throws {
    let rig = Rig(cloud: try await Cloud())
    let app = try await rig.app(limits: limits)
    try await app.signIn()
    for name in photos { app.phone.add(name) }
    try await app.scan()
    try await app.choose(rules: rules)
    try await body(rig, app)
    await app.close()
    rig.cloud.stop()
  }

  private func files(_ rig: Rig) -> [String] {
    (try? FileManager.default.contentsOfDirectory(atPath: rig.install.folder.url.appendingPathComponent("handed").path)) ?? []
  }

  /// What the journal has that the server has not answered to, and how many tries.
  private func open(_ app: App) async throws -> [Int] {
    [try await app.journal.handed(app.account).count, try await app.attempts().count]
  }

  private func over(_ app: App) async throws -> RunResult { try await app.run(RunBudget(), .handOver) }

  @Test func itIsSentByTheSystemAndItsAnswerCountsAsIfTheAppHadSentIt() async throws {
    try await rig(["a.HEIC", "b.HEIC"]) { rig, app async throws in
      let result = try await over(app)
      #expect(result.handed == 2 && result.uploaded == 0 && rig.cloud.uploads.isEmpty)
      #expect(rig.system.files.count == 2 && files(rig).count == 2)
      var totals = try await app.totals()
      #expect((totals.waiting, totals.handed, totals.ready) == (2, 2, 0))
      #expect(try await app.status().sentence == .uploading(left: 2))
      await rig.system.send()
      await rig.system.finish()
      #expect(rig.cloud.shown("anna").sorted() == ["a.HEIC", "b.HEIC"])
      #expect(try await app.journal.accepted(app.account).map(\.relation) == [.same, .same])
      #expect(try await open(app) == [0, 0])
      #expect(files(rig).isEmpty)
      try await app.run()
      totals = try await app.totals()
      #expect((totals.backedUp, totals.waiting, totals.handed) == (2, 0, 0))
      #expect(rig.cloud.uploads.count == 2, "once each")
      #expect(app.staging.isEmpty)
    }
  }

  /// The form is whole and the server's, whoever sends it.
  @Test func theRequestIsTheSessionsOwn() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      let file = try #require(rig.system.files.values.first)
      #expect(file.request.value(forHTTPHeaderField: "x-immich-checksum") == app.sha1(bytes("a.HEIC")))
      #expect(file.request.value(forHTTPHeaderField: "Cookie")?.contains(app.token) == true)
      #expect(file.request.httpMethod == "POST" && file.request.url?.path == "/api/assets")
      #expect(!file.onAnyNetwork && !file.request.allowsCellularAccess)
      await rig.system.send()
      await rig.system.finish()
      #expect(rig.cloud.named("a.HEIC")?.fields["deviceAssetId"] == app.phone.visible()[0].id)
    }
  }

  @Test func whatTheSystemHasNobodyElseSends() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      let id = try #require(rig.system.files.keys.first)
      rig.system.moved(id, 10)
      let front = try await app.run()
      #expect(front.uploaded == 0 && rig.cloud.uploads.isEmpty && rig.system.files.count == 1)
      #expect(try await over(app).handed == 0)
      await rig.system.send()
      await rig.system.finish()
      #expect(rig.cloud.uploads == ["a.HEIC"])
    }
  }

  /// Nothing of it has gone out: the app is in front and sends it now.
  @Test func whatHasNotBegunIsTakenBackWhenTheAppIsThere() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      #expect(try await app.run().uploaded == 1)
      #expect(rig.system.cancelled.count == 1 && rig.cloud.uploads == ["a.HEIC"] && files(rig).isEmpty)
      #expect(try await app.journal.handed(app.account).isEmpty)
    }
  }

  @Test func theUserIsNotKeptWaitingForTheSystem() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      rig.system.moved(try #require(rig.system.files.keys.first), 10)
      let row = try #require(try await app.engine.parts.facts.find(DeviceKey(app.phone.visible()[0].id))).row
      _ = try await app.engine.upload([try #require(AssetRef(row: row, device: DeviceKey(app.phone.visible()[0].id)))])
      #expect(try await app.run().uploaded == 1)
      #expect(rig.system.files.isEmpty)
    }
  }

  /// The process ends, the system sends, and another process hears of it.
  @Test func theAnswerIsHeardInAnotherProcess() async throws {
    let rig = Rig(cloud: try await Cloud())
    var app = try await rig.app()
    try await app.signIn()
    app.phone.add("photo.HEIC", content: "original")
    try await app.scan()
    try await app.choose()
    try await app.run()
    app.phone.edit(app.phone.visible()[0].id, "edited")
    try await app.scan()
    #expect(try await over(app).handed == 1)
    await app.close()
    rig.system.begin(app.connection)
    await rig.system.send()
    app = try await rig.app()
    await rig.system.finish()
    #expect(try await app.journal.handed(app.account).isEmpty)
    try await app.run()
    func asset(_ text: String) -> Cloud.Asset? { rig.cloud.of("anna").first { $0.sha1 == sha1(Data(text.utf8)) } }
    #expect(asset("edited")?.stack != nil && asset("edited")?.stack == asset("original")?.stack, "what is to be done after too")
    #expect(rig.cloud.uploads.count == 2)
    await app.close()
    rig.cloud.stop()
  }

  /// A restart of the device, or the app swiped away: the system has nothing any more and says nothing.
  @Test(arguments: [true, false])
  func whatTheSystemForgotIsAskedAboutAndSentOnce(_ hasArrived: Bool) async throws {
    let rig = Rig(cloud: try await Cloud())
    var app = try await rig.app()
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    _ = try await over(app)
    if hasArrived, let file = rig.system.files.values.first {
      _ = try await URLSession.shared.upload(for: file.request, fromFile: file.url)
    }
    rig.system.forget()
    await app.close()
    app = try await rig.app()
    let result = try await app.run()
    #expect(result.stop == .done && rig.cloud.uploads == ["a.HEIC"])
    #expect(try await app.totals().backedUp == 1)
    #expect(files(rig).isEmpty)
    await app.close()
    rig.cloud.stop()
  }

  @Test func anAnswerNobodyGotIsAskedAbout() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      await rig.system.send(heard: false)
      await rig.system.finish()
      #expect(try await app.attempts().map(\.phase) == [.checking])
      try await app.run()
      #expect(rig.cloud.uploads == ["a.HEIC"])
      #expect(try await app.totals().backedUp == 1)
    }
  }

  /// Every step is one where the process may end.
  @Test(arguments: [
    "journal hand: before", "journal hand: after", "hand over: before", "hand over: after", "journal accept: before",
    "journal accept: after",
  ])
  func aDeathAtAnyStepLosesNothingAndSendsNothingTwice(_ step: String) async throws {
    let rig = Rig(cloud: try await Cloud())
    let app = try await rig.app()
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await app.choose()
    let died = Latch()
    app.onStep.value = { now in
      guard now == step, !died.isOpen else { return }
      died.open()
      await forever()
    }
    let engine = app.engine
    Task.detached { _ = try? await engine.run(.handOver, RunBudget()) }
    if step.hasPrefix("journal accept") {
      while rig.system.files.isEmpty { try await Task.sleep(for: .milliseconds(5)) }
      await rig.system.send()
    }
    await died.wait()
    #expect(died.isOpen)
    app.wire.endAll()
    await app.journal.close()
    await app.db.close()
    let next = try await rig.app()
    await rig.system.send()
    await rig.system.finish()
    for _ in 0..<3 {
      try await next.run()
      next.later(Backoff.longest)
    }
    #expect(rig.cloud.uploads == ["a.HEIC"])
    #expect(try await next.totals().backedUp == 1)
    #expect(try await open(next) == [0, 0])
    #expect(files(rig).isEmpty)
    await next.close()
    rig.cloud.stop()
  }

  @Test func theVideoOfALivePhotoGoesFirstAndThePhotoWithTheNextRun() async throws {
    try await rig([]) { rig, app async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      #expect(try await over(app).handed == 1)
      await rig.system.send()
      await rig.system.finish()
      #expect(rig.cloud.shown("anna").isEmpty && rig.cloud.uploads == ["live.MOV"])
      #expect(try await over(app).handed == 1)
      await rig.system.send()
      await rig.system.finish()
      let video = rig.cloud.named("live.MOV"), photo = rig.cloud.named("live.HEIC")
      #expect(photo?.video != nil && photo?.video == video?.id && video?.visibility == "hidden")
      #expect(rig.cloud.uploads == ["live.MOV", "live.HEIC"])
    }
  }

  /// The photo is not left behind for its video: the app sends it without, as ever.
  @Test func aVideoTheServerRefusesIsNotHandedOverAgainAndAgain() async throws {
    try await rig([]) { rig, app async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      rig.cloud.before.value = { request in
        request.path == "/api/assets" && request.text.contains("live.MOV")
          ? .json(#"{"message":"Unsupported file type","statusCode":400}"#, 400) : nil
      }
      _ = try await over(app)
      await rig.system.send()
      await rig.system.finish()
      #expect(try await over(app).handed == 0)
      #expect(try await app.attempts().first?.error == .failed, "nothing is said about the photo")
      app.later(Backoff.longest)
      try await app.run()
      #expect(rig.cloud.shown("anna") == ["live.HEIC"])
    }
  }

  @Test(arguments: [
    (413, "", UploadError.tooLarge), (400, "Unsupported file type", .rejected), (400, "Checksum mismatch", .changed),
    (500, "x", .failed),
  ])
  func whatTheServerSaysIsKept(_ code: Int, _ message: String, _ error: UploadError) async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      rig.cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"\#(message)","statusCode":\#(code)}"#, code) : nil }
      await rig.system.send()
      await rig.system.finish()
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.error == error && attempt.phase == (code == 500 ? .checking : .failed))
      #expect(try await open(app) == [0, 1])
      #expect(files(rig).isEmpty)
      #expect(attempt.isDue(app.install.wall.value) == (code == 500), "only that may go again at once")
    }
  }

  @Test func aFullAccountStopsEverything() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      rig.cloud.change { $0.quotas["anna"] = 1 }
      await rig.system.send()
      await rig.system.finish()
      #expect(app.engine.gates.isQuotaFull.value)
      #expect(try await app.attempts().first?.error == nil, "which is not the photo's fault")
    }
  }

  /// A page of a portal, or another machine.
  @Test func whatIsNotTheServersSaysNothing() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      rig.cloud.before.value = { $0.path == "/api/assets" ? .page() : nil }
      await rig.system.send()
      await rig.system.finish()
      rig.cloud.before.value = { _ in nil }
      #expect(try await app.journal.accepted(app.account).isEmpty)
      try await app.run()
      #expect(rig.cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func endsWithTheSession() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      let account = app.account
      let hook = endHandedOver(app.journal, rig.system)
      try await hook.onEnd(account, .expired)
      #expect(rig.system.files.isEmpty && rig.system.cancelled.count == 1)
      #expect(try await app.journal.handed(account).isEmpty)
    }
  }

  /// What somebody else's session left behind says nothing about this one.
  @Test func anAnswerOfAnotherAccountIsForgotten() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      let anna = app.account
      try await app.signIn("ben")
      await rig.system.send()
      await rig.system.finish()
      #expect(try await app.journal.accepted(anna).isEmpty)
      #expect(try await app.journal.accepted(app.account).isEmpty)
      #expect(try await app.journal.handed(anna).isEmpty)
      #expect(try await app.journal.attempts(anna).map(\.phase) == [.checking], "asked about when she is back")
    }
  }

  // Rules while it is with the system

  @Test func turningBackupOffTakesItBack() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      try await app.choose(false)
      #expect(rig.system.files.isEmpty)
    }
  }

  @Test func aRuleThatChangesTakesBackOnlyWhatItIsAbout() async throws {
    let both = NetworkRules(photosOnCellular: true, videosOnCellular: true)
    try await rig([], rules: both) { rig, app async throws in
      app.phone.add("a.HEIC")
      app.phone.add("b.MOV", isVideo: true)
      try await app.scan()
      #expect(try await over(app).handed == 2)
      #expect(rig.system.files.values.allSatisfy { $0.onAnyNetwork && $0.request.allowsCellularAccess })
      try await app.choose(rules: NetworkRules(photosOnCellular: true, videosOnCellular: false))
      #expect(try await app.journal.handed(app.account).map(\.type) == [.image])
      #expect(rig.system.files.count == 1)
      // It goes again as it may now.
      app.install.network.set(DeviceNetwork())
      #expect(try await over(app).handed == 1)
      #expect(rig.system.files.values.filter { !$0.onAnyNetwork }.count == 1)
      // Nothing that is the same is touched.
      try await app.choose(rules: NetworkRules(photosOnCellular: true, videosOnCellular: false))
      #expect(rig.system.files.count == 2)
    }
  }

  @Test func anEditWhileItIsWithTheSystemIsHandedOverInItsPlace() async throws {
    try await rig { rig, app async throws in
      _ = try await over(app)
      app.phone.edit(app.phone.visible()[0].id, "edited")
      try await app.scan()
      #expect(try await over(app).handed == 1)
      #expect(rig.system.cancelled.count == 1)
      await rig.system.send()
      await rig.system.finish()
      #expect(rig.cloud.of("anna").map(\.sha1) == [sha1(Data("edited".utf8))])
    }
  }

  @Test func withdrawingWhatTheUserAskedForTakesItBack() async throws {
    try await rig { rig, app async throws in
      try await app.choose(false)
      let key = DeviceKey(app.phone.visible()[0].id)
      let row = try #require(try await app.engine.parts.facts.find(key)).row
      let asked = try await app.engine.upload([try #require(AssetRef(row: row, device: key))])
      #expect(try await over(app).handed == 1)
      #expect(rig.system.files.values.first?.onAnyNetwork == true)
      try await app.choose(false, rules: NetworkRules(photosOnCellular: true))
      #expect(rig.system.files.count == 1, "what the user asked for is not the rules'")
      try await app.engine.cancel(asked.map(\.id))
      #expect(rig.system.files.isEmpty)
    }
  }

  // What is not handed over

  @Test func whereTheSystemCannotTheAppSendsItItself() async throws {
    try await rig { rig, app async throws in
      rig.system.allow(false)
      let result = try await over(app)
      #expect(result.uploaded == 1 && result.handed == 0 && rig.cloud.uploads == ["a.HEIC"] && files(rig).isEmpty)
    }
  }

  @Test func whatIsOnlyInICloudAndRepairsWaitForMoreTime() async throws {
    try await rig([]) { rig, app async throws in
      app.phone.offload(app.phone.add("far.HEIC", content: "far"))
      app.phone.add("lame.HEIC", content: "lame", video: "cure")
      rig.cloud.store("anna", "lame")
      try await app.scan()
      #expect(try await over(app).handed == 0)
      #expect(app.phone.opened.isEmpty && rig.system.files.isEmpty)
      #expect(try await app.run().uploaded == 2)
    }
  }

  @Test func theSystemGetsNoMoreThanTheCap() async throws {
    var limits = UploadLimits()
    limits.handedFiles = 2
    try await rig(["a.HEIC", "b.HEIC", "c.HEIC"], limits: limits) { rig, app async throws in
      let result = try await over(app)
      #expect(result.handed == 2 && result.stop == .budget)
      limits.handedBytes = 1
    }
    limits = UploadLimits()
    limits.handedBytes = 1
    try await rig(["a.HEIC", "b.HEIC"], limits: limits) { _, app async throws in
      #expect(try await over(app).handed == 1)
    }
  }

  @Test func nothingIsHandedOverWhenTheDeviceIsFull() async throws {
    try await rig { rig, app async throws in
      // Enough to read it, not to keep a whole form beside what has to stay free.
      app.install.free.value = 1_000
      _ = try await over(app)
      #expect(rig.system.files.isEmpty && files(rig).isEmpty)
    }
  }

  /// It asked the server a moment ago, and the session ends while it is handed over.
  @Test func nothingIsStartedForASessionThatIsOver() async throws {
    try await rig { rig, app async throws in
      rig.system.onStart { throw AppError.unauthorized }
      let result = try await over(app)
      #expect(result.stop == .sessionOver && rig.system.files.isEmpty && files(rig).isEmpty)
      #expect(try await app.journal.handed(app.account).isEmpty)
    }
  }

  @Test func theSameBytesAreHandedOverOnce() async throws {
    try await rig([]) { rig, app async throws in
      app.phone.add("one.HEIC", content: "twin")
      app.phone.add("two.HEIC", content: "twin")
      try await app.scan()
      #expect(try await over(app).handed == 1)
      #expect(try await over(app).handed == 0)
      await rig.system.send()
      await rig.system.finish()
      try await app.run()
      #expect(rig.cloud.uploads.count == 1)
      #expect(try await app.totals().backedUp == 2)
    }
  }

  /// Somebody in front with it: they send, and the one with seconds gets nothing to hand over.
  @Test func whoHasTimeSendsByItself() async throws {
    try await rig(["a.HEIC", "b.HEIC"]) { rig, app async throws in
      let held = Latch(), goOn = Latch()
      rig.cloud.before.value = { request in
        guard request.path == "/api/assets" else { return nil }
        held.open()
        await goOn.wait()
        return nil
      }
      let front = Task { [engine = app.engine] in try await engine.run(.front, RunBudget()) }
      await held.wait()
      let short = Task { [engine = app.engine] in try await engine.run(.handOver, RunBudget()) }
      _ = await app.engine.heldFor.first { $0 == [.front, .handOver] }
      goOn.open()
      #expect(try await front.value.uploaded == 2)
      _ = try await short.value
      #expect(rig.system.files.isEmpty)
    }
  }

  /// The app is left: what it was sending goes on, and the rest is the system's.
  @Test func whatIsOnItsWayWhenTheAppIsLeftGoesOnAndTheRestIsHandedOver() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await rig(["a.HEIC", "b.HEIC"], limits: limits) { rig, app async throws in
      let held = Latch(), goOn = Latch()
      rig.cloud.before.value = { request in
        guard request.path == "/api/assets", !held.isOpen else { return nil }
        held.open()
        await goOn.wait()
        return nil
      }
      let front = Task { [engine = app.engine] in try await engine.run(.front, RunBudget()) }
      await held.wait()
      let short = Task { [engine = app.engine] in try await engine.run(.handOver, RunBudget()) }
      _ = await app.engine.heldFor.first { $0 == [.front, .handOver] }
      front.cancel()
      _ = await app.engine.heldFor.first { $0 == [.handOver] }
      goOn.open()
      let result = try await short.value
      #expect(result.uploaded == 1 && result.handed == 1)
      #expect(rig.cloud.uploads.count == 1 && rig.system.files.count == 1)
    }
  }

  // The session itself

  /// Found in review: after a launch in the background the session is made again only once the app's core is built, and the system
  /// may say that it has told everything before the app says that it waits for that. The system then waited for nothing.
  @Test func whatTheSystemFinishedBeforeTheAppWaitedIsAnsweredOnceItWaits() async throws {
    try await rig([]) { _, app async throws in
      let uploads = SystemBackgroundUploads(
        app.connection, app.sessions, nil, log: FileLog(folder: app.install.folder.url.appendingPathComponent("log2"), redactor: Redactor())
      ) { .ephemeral }
      defer { uploads.invalidate() }
      uploads.finishedEvents()
      let answered = Latch()
      uploads.woken { answered.open() }
      try await within(5) {
        for await event in uploads.events() {
          if case let .finished(done) = event {
            done()
            return
          }
        }
      }
      await answered.wait()
      // Told once: a later wake-up waits for its own end.
      let again = Latch()
      uploads.woken { again.open() }
      uploads.finishedEvents()
      try await within(5) {
        for await event in uploads.events() {
          if case let .finished(done) = event {
            done()
            return
          }
        }
      }
      await again.wait()
    }
  }

  @Test func onlyWhereNobodyElseCanBeToldTheSessionsSecrets() {
    let home = ServerURL("http://192.168.1.5:2283/api")!, https = ServerURL("https://photos.example.org/api")!
    #expect(SystemBackgroundUploads.canSend(https, hasCertificate: false, hasCookies: false))
    #expect(SystemBackgroundUploads.canSend(ServerURL("http://127.0.0.1:1/api")!, hasCertificate: false, hasCookies: false))
    #expect(!SystemBackgroundUploads.canSend(home, hasCertificate: false, hasCookies: false))
    #expect(!SystemBackgroundUploads.canSend(ServerURL("http://example.org/api")!, hasCertificate: false, hasCookies: false))
    #expect(!SystemBackgroundUploads.canSend(https, hasCertificate: true, hasCookies: false))
    #expect(!SystemBackgroundUploads.canSend(https, hasCertificate: false, hasCookies: true))
  }

  /// A redirect is followed by the system, so where the answer came from decides.
  @Test func anAnswerFromElsewhereIsNotTheServers() throws {
    func end(_ url: String, _ code: Int = 201, _ type: String = "application/json") throws -> Bool? {
      let from = try #require(URL(string: url))
      let response = try #require(
        HTTPURLResponse(url: from, statusCode: code, httpVersion: nil, headerFields: ["Content-Type": type]))
      let asked = URL(string: "https://photos.example.org/api/assets")
      if case let .answered(_, _, isServers) = SystemBackgroundUploads.end(response, asked, Data(), nil) { return isServers }
      return nil
    }
    #expect(try end("https://photos.example.org/api/assets") == true)
    #expect(try end("https://login.example.org/") == false)
    #expect(try end("http://photos.example.org/api/assets") == false)
    #expect(try end("https://photos.example.org/api/assets", 200, "text/html; charset=utf-8") == false)
    #expect(try end("https://photos.example.org/api/assets", 413, "text/html") == true)
    for code in [502, 503, 504, 511] { #expect(try end("https://photos.example.org/api/assets", code) == false, "\(code)") }
    guard case .cancelled = SystemBackgroundUploads.end(nil, nil, Data(), URLError(.cancelled)) else {
      Issue.record("a cancelled one")
      return
    }
    guard case .unknown = SystemBackgroundUploads.end(nil, nil, Data(), URLError(.timedOut)) else {
      Issue.record("one that timed out")
      return
    }
  }

  /// The remainder list says where each one is.
  @Test func aPhotoThatWaitsSaysWhichSelectedAlbumsItIsIn() async throws {
    try await rig([]) { rig, app async throws in
      let one = app.phone.add("one.HEIC"), shared = app.phone.add("shared.HEIC", shared: true)
      app.phone.change { state in
        state.albums["trip"] = Phone.Album(id: "trip", name: "Trip", kind: .user, members: [one])
        state.albums["muted"] = Phone.Album(id: "muted", name: "Muted", kind: .user, members: [one])
        state.albums["family"] = Phone.Album(id: "family", name: "Family", kind: .shared, members: [shared])
      }
      try await app.scan()
      try await app.choose(albums: [Phone.recents: .selected, "trip": .selected, "family": .selected])
      _ = await app.sync.sync()
      let page = try await app.engine.notBackedUp(after: nil, limit: 10).photos
      #expect(page.count == 2)
      #expect(page.first { $0.name == "one.HEIC" }?.albums == ["Recents", "Trip"])
      #expect(page.first { $0.name == "shared.HEIC" }?.albums == ["Family"])
    }
  }
}
