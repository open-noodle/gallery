@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// Others upload too (4.5, "two uploaders, one photo"), and the uploader runs by itself in front.
@Suite(.timeLimit(.minutes(2)))
struct OthersTests {
  @Test func twoAppsWithTheSamePhotosAtTheSameTimeMakeEachOnce() async throws {
    let cloud = try await Cloud()
    var apps: [App] = []
    for _ in 0..<2 {
      let app = try await App(Install(), cloud)
      try await app.signIn()
      for n in 0..<6 { app.phone.add("\(n).HEIC") }
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      try await app.choose()
      apps.append(app)
    }
    let both = apps
    for _ in 0..<2 {
      async let one = both[0].run()
      async let two = both[1].run()
      _ = try await (one, two)
    }
    #expect(cloud.of("anna").count == 8)
    for app in both {
      for _ in 0..<2 {
        _ = await app.sync.sync()
        try await app.run()
      }
      let totals = try await app.totals()
      #expect(totals.backedUp == 7, "\(totals)")
      await app.close()
    }
    cloud.stop()
  }

  @Test func sentTwiceIsHarmless() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      // Another uploader is just ahead, after the check.
      app.onStep.value = { [cloud] step in if step == "upload photo: before" { cloud.store("anna", bytes("a.HEIC")) } }
      try await app.run()
      #expect(cloud.of("anna").count == 1)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  // What the extension will do (9c)

  private func outcome(_ app: App, _ name: String, _ remote: RemoteId, isRead: Bool = true, content: String? = nil) throws
    -> UploadOutcome
  {
    let photo = try #require(app.phone.visible().first { $0.name == name })
    return UploadOutcome(
      account: app.account, device: DeviceKey(photo.id), version: Phone.version(photo), sha1: sha1(content ?? photo.content),
      isRead: isRead,
      remote: remote, finishedAt: app.install.wall.value
    )
  }

  /// The row must have the checksum before the server's row comes: one photo stays one row.
  @Test func anOutcomeIsInTheRowBeforeAnySyncAndThePhotoStaysOneRow() async throws {
    try await app { app, cloud async throws in
      app.phone.add("a.HEIC")
      await app.index.refresh()
      let remote = cloud.store("anna", bytes("a.HEIC"), name: "a.HEIC").id
      try await app.engine.absorb([try outcome(app, "a.HEIC", remote)])
      _ = await app.sync.sync()
      let rows = try await app.db.read { sql in
        (try sql.long("SELECT row_key FROM device_asset"), try sql.long("SELECT row_key FROM remote_asset"))
      }
      #expect(rows.0 == rows.1)
      cloud.forget()
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func anOutcomeIsConfirmingUntilSyncSaysSoAndMayBeAbsorbedAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      let remote = cloud.store("anna", bytes("a.HEIC")).id
      for _ in 0..<2 { try await app.engine.absorb([try outcome(app, "a.HEIC", remote)]) }
      #expect(try await app.standings() == ["a.HEIC": .confirming])
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      app.sync.isBroken.value = false
      try await app.run()
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func anOutcomeWhoseBytesNobodyReadHereIsNotBelievedAsRead() async throws {
    try await app { app, cloud async throws in
      app.phone.add("a.HEIC")
      await app.index.refresh()
      let remote = cloud.store("anna", bytes("a.HEIC")).id
      try await app.engine.absorb([try outcome(app, "a.HEIC", remote, isRead: false)])
      let key = DeviceKey(app.phone.visible()[0].id)
      #expect(try await app.engine.parts.facts.find(key)?.sha1 == nil, "only the hasher says what the bytes are")
      try await app.scan()
      _ = await app.sync.sync()
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func anOutcomeOfBytesThatThePhotoDoesNotHaveDoesNotBackItUp() async throws {
    try await app { app, cloud async throws in
      app.phone.add("a.HEIC")
      await app.index.refresh()
      let remote = cloud.store("anna", "torn").id
      try await app.engine.absorb([try outcome(app, "a.HEIC", remote, isRead: false, content: "torn")])
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"], "when hashed it does not match")
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func anOutcomeOfAVersionThatIsNoMoreSaysNothingAboutTheNewOne() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let old = try outcome(app, "a.HEIC", cloud.store("anna", bytes("a.HEIC")).id)
      app.phone.edit(app.phone.visible()[0].id, "edited")
      try await app.scan()
      try await app.engine.absorb([old])
      try await app.run()
      #expect(cloud.of("anna").count == 2)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  // In front

  private func front(_ names: [String] = [], _ body: (App, Cloud) async throws -> Void) async throws {
    try await app(names) { app, cloud async throws in
      await app.engine.start()
      let foreground = ForegroundBackup(app.engine, app.sessions, foreground: app.foreground)
      foreground.start()
      app.foreground.set(true)
      try await body(app, cloud)
      await foreground.stop()
    }
  }

  /// Time goes by until `condition` holds.
  private func passes(_ app: App, _ what: Comment, step: Duration = .milliseconds(300), _ condition: () async throws -> Bool)
    async throws
  {
    for _ in 0..<1500 {
      if try await condition() { return }
      app.clock.advance(step)
      app.later(Int64(step / .milliseconds(1)))
      try await Task.sleep(for: .milliseconds(5))
    }
    Issue.record(what)
  }

  @Test func inFrontItUploadsWhatThereIsAndWhatComesByItself() async throws {
    try await front(["a.HEIC"]) { app, cloud async throws in
      try await passes(app, "the first") { cloud.uploads == ["a.HEIC"] }
      app.phone.add("b.HEIC")
      try await app.scan()
      try await passes(app, "the next") { cloud.uploads.count == 2 }
    }
  }

  /// Before anything had settled: that must not become how it always was.
  @Test func whatComesWhileTheFirstRunIsUnderWayIsNews() async throws {
    try await front { app, cloud async throws in
      await eventually("the first run", within: 20) { app.engine.lastRun.value == .done }
      app.phone.add("a.HEIC")
      try await app.scan()
      // Only now does time go by.
      try await passes(app, "it goes") { cloud.uploads == ["a.HEIC"] }
    }
  }

  @Test func whatWasInTheWayGoesAndItGoesOn() async throws {
    try await front { app, cloud async throws in
      app.install.network.set(DeviceNetwork(isCellular: true))
      app.phone.add("a.HEIC")
      try await app.scan()
      try await passes(app, "it waits") { app.engine.lastRun.value == .blocked(.noWiFi) }
      app.install.network.set(DeviceNetwork())
      try await passes(app, "it goes") { cloud.uploads == ["a.HEIC"] }
      try await app.engine.choose(app.account, BackupSettings(isOn: false))
      app.phone.add("b.HEIC")
      try await app.scan()
      try await passes(app, "off") { app.engine.lastRun.value == .blocked(.off) }
      #expect(cloud.uploads == ["a.HEIC"])
      try await app.engine.choose(app.account, BackupSettings(isOn: true))
      try await passes(app, "on") { cloud.uploads.count == 2 }
    }
  }

  @Test func aRequestOfTheUsersIsHeardAtOnce() async throws {
    try await front(["a.HEIC"]) { app, cloud async throws in
      try await app.engine.choose(app.account, BackupSettings(isOn: false))
      try await passes(app, "off") { app.engine.lastRun.value == .blocked(.off) }
      cloud.forget()
      let item = try #require(try await app.engine.parts.facts.find(DeviceKey(app.phone.visible()[0].id)))
      let isThere = !cloud.of("anna").isEmpty
      _ = try await app.engine.upload([try #require(AssetRef(row: item.row, device: item.device))])
      try await passes(app, "asked for") { try await app.engine.manualUploads().isEmpty }
      #expect(isThere || cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func behindOtherAppsItStopsAndItIsBackWithTheApp() async throws {
    try await front { app, cloud async throws in
      app.foreground.set(false)
      app.phone.add("a.HEIC")
      try await app.scan()
      for _ in 0..<20 {
        app.clock.advance(.seconds(1))
        try await Task.sleep(for: .milliseconds(5))
      }
      #expect(cloud.uploads.isEmpty)
      app.foreground.set(true)
      try await passes(app, "back") { cloud.uploads == ["a.HEIC"] }
    }
  }

  /// immich-30909.
  @Test func aFailureIsTriedAgainWhenItsTimeHasComeAndWhenTheServerIsBack() async throws {
    try await front { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      app.phone.add("a.HEIC")
      try await app.scan()
      try await passes(app, "it fails") { try await app.attempts().contains { $0.tries >= 2 } }
      cloud.before.value = { _ in nil }
      try await passes(app, "it goes", step: .seconds(5)) { cloud.uploads == ["a.HEIC"] }
    }
  }

  @Test func aServerInTroubleIsLeftAloneForLongerAndLonger() async throws {
    try await front { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      for n in 0..<40 { app.phone.add("\(n).HEIC") }
      try await app.scan()
      try await passes(app, "trouble", step: .milliseconds(10)) { app.engine.lastRun.value == .blocked(.serverTrouble) }
      await eventually("it sleeps", within: 20) {
        app.engine.running.value.isEmpty && app.clock.sleeping.contains { $0 > .seconds(10) }
      }
      // Counted where the app sends, not where the server reads: a sibling cancelled by the first 500 may still be read late.
      func tries() -> Int { app.steps.all.count { $0.hasPrefix("upload ") && $0.hasSuffix(": before") } }
      let sent = tries()
      #expect(sent > 0)
      app.clock.advance(.seconds(10))
      await aMoment()
      #expect(tries() == sent)
    }
  }

  @Test func withNothingToDoItAsksNobodyWhateverElseIsWritten() async throws {
    try await front { app, cloud async throws in
      try await passes(app, "done") { app.engine.lastRun.value == .done }
      for _ in 0..<5 {
        app.clock.advance(.seconds(1))
        try await Task.sleep(for: .milliseconds(20))
      }
      cloud.server.forget()
      for n in 0..<5 {
        try await app.journal.choose(app.account, BackupSettings(isOn: true))
        cloud.store("ben", "\(n)")
        app.clock.advance(.seconds(1))
        try await Task.sleep(for: .milliseconds(20))
      }
      #expect(cloud.server.paths.allSatisfy { !$0.hasPrefix("/api/assets") }, "\(cloud.server.paths)")
    }
  }
}
