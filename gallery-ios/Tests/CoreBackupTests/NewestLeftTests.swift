@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
import CoreModel
import Foundation
import Testing

/// What the backup page says of how far back the backup is: when the newest photo was taken that is left and has nothing of its
/// own in its way (`BackupStatus.newestLeft`). Photos are added oldest first.
@Suite(.timeLimit(.minutes(2)))
struct NewestLeftTests {
  /// The name of that photo.
  private func newest(_ app: App) async throws -> String? {
    guard let at = try await app.status().newestLeft else { return nil }
    return app.phone.visible().first { $0.createdAt == at }?.name
  }

  private func key(_ app: App, _ name: String) throws -> DeviceKey {
    DeviceKey(try #require(app.phone.visible().first { $0.name == name }).id)
  }

  @Test func itGoesBackAsPhotosArriveAndIsGoneWithTheLast() async throws {
    try await app(["1.HEIC", "2.HEIC", "3.HEIC"]) { app, cloud async throws in
      #expect(try await newest(app) == nil, "nothing is known before a complete sync")
      _ = await app.sync.sync()
      #expect(try await newest(app) == "3.HEIC")
      try await app.run(RunBudget(uploads: 1), .background)
      #expect(cloud.uploads == ["3.HEIC"])
      #expect(try await newest(app) == "2.HEIC", "the server took it, whether a sync has said so or not")
      try await app.run()
      #expect(try await newest(app) == nil)
      _ = await app.sync.sync()
      #expect(try await newest(app) == nil)
    }
  }

  /// The frames go before the photo Photos shows for them, and the burst is not done until that one is there too.
  @Test func aBurstIsLeftUntilItsLastFrameIsThere() async throws {
    try await app(["1.HEIC"]) { app, _ async throws in
      _ = app.phone.burst("cover.HEIC", "b.HEIC", "c.HEIC")
      try await app.scan()
      try await app.run(RunBudget(uploads: 2), .background)
      #expect(try await newest(app) == "cover.HEIC")
      try await app.run(RunBudget(uploads: 1), .background)
      #expect(try await newest(app) == "1.HEIC")
    }
  }

  @Test func aNewPhotoIsTheNewestUntilItIsThere() async throws {
    try await app(["1.HEIC", "2.HEIC"]) { app, _ async throws in
      try await app.run(RunBudget(uploads: 1), .background)
      app.phone.add("new.HEIC")
      try await app.scan()
      #expect(try await newest(app) == "new.HEIC")
      try await app.run(RunBudget(uploads: 1), .background)
      #expect(try await newest(app) == "1.HEIC")
    }
  }

  /// A run sends what it has asked the server about before it looks at what is new. While it does, the page does not say that it is
  /// at a photo it has not come to.
  @Test func aNewPhotoIsNotWhereTheBackupIsBeforeTheRunComesToIt() async throws {
    try await app(["1.HEIC", "2.HEIC", "3.HEIC"]) { app, cloud async throws in
      let seen = Box<[String?]>([])
      cloud.before.value = { request in
        guard request.method == "POST", request.path == "/api/assets" else { return nil }
        if seen.value.isEmpty {
          app.phone.add("new.HEIC")
          try? await app.scan()
        }
        let name = try? await newest(app)
        seen.value.append(name)
        return nil
      }
      try await app.run(RunBudget(), .background)
      #expect(cloud.uploads == ["3.HEIC", "2.HEIC", "1.HEIC", "new.HEIC"])
      #expect(seen.value == ["3.HEIC", "2.HEIC", "1.HEIC", "new.HEIC"])
      #expect(try await newest(app) == nil)
    }
  }

  /// They go beside those on the device, one at a time: older ones may be there long before.
  @Test func photosOnlyInICloudCountAsMuchAsThoseOnTheDevice() async throws {
    try await app(["1.HEIC", "2.HEIC"], isOn: false) { app, cloud async throws in
      app.phone.offload(try key(app, "2.HEIC").localIdentifier)
      app.phone.add("cloud.HEIC")
      app.phone.offload(try key(app, "cloud.HEIC").localIdentifier)
      try await app.scan()
      try await app.choose()
      // iCloud does not answer.
      app.phone.onOpen { id, _, _ in
        if app.phone.visible().first(where: { $0.id == id })?.isInCloud == true { throw PhotoReadError.noNetwork }
      }
      try await app.run()
      #expect(!cloud.uploads.contains("cloud.HEIC") && !cloud.uploads.isEmpty)
      #expect(try await newest(app) == "cloud.HEIC", "older ones are there, and this is not")
    }
  }

  @Test func onesNotReadYetCount() async throws {
    try await app(["1.HEIC"]) { app, _ async throws in
      app.phone.add("unread.HEIC")
      await app.index.refresh()
      _ = await app.sync.sync()
      #expect(try await app.totals().hashing == 1)
      #expect(try await newest(app) == "unread.HEIC")
    }
  }

  /// It has its own place on the page, and is no part of where the backup is; once it is tried again it is.
  @Test func oneThatFailedIsLeftOutUntilItsNextTry() async throws {
    try await app(["1.HEIC", "2.HEIC", "bad.HEIC"]) { app, _ async throws in
      app.phone.onOpen { id, _, _ in if id == "3/L0/001" { throw PhotoReadError.unreadable("damaged") } }
      try await app.run()
      #expect(try await app.standings()["bad.HEIC"] == .waiting)
      #expect(try await newest(app) == nil, "only the failed one is left")
      app.phone.add("4.HEIC")
      app.phone.add("5.HEIC")
      try await app.scan()
      try await app.run(RunBudget(uploads: 1), .background)
      #expect(try await newest(app) == "4.HEIC")
      app.later(Backoff.longest)
      try await app.engine.retryFailed()
      try await app.run(RunBudget(uploads: 1), .background)
      app.phone.onOpen(nil)
      try await app.engine.retryFailed()
      #expect(try await newest(app) == "bad.HEIC", "to be tried now")
    }
  }

  @Test func whatWaitsForTheUserIsLeftOut() async throws {
    try await app(["1.HEIC", "off.HEIC", "gone.HEIC", "trash.HEIC"]) { app, cloud async throws in
      let gone = cloud.store("anna", bytes("gone.HEIC")), off = cloud.store("anna", bytes("off.HEIC")) { $0.isTrashed = true }
      _ = cloud.store("anna", bytes("trash.HEIC")) { $0.isTrashed = true }
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      app.phone.onOpen { _, part, _ in if part == .pairedVideo { throw PhotoReadError.gone } }
      _ = await app.sync.sync()
      try await app.engine.keepOff([try key(app, "off.HEIC")])
      for asset in [gone, off] {
        cloud.delete(asset.id)
        try await app.db.write { try $0.deleteAssets([asset.id], gone: true) }
      }
      _ = await app.sync.sync()
      try await app.run(RunBudget(uploads: 0, time: .zero))
      #expect(try await newest(app) == "live.HEIC", "nobody knows yet that its video cannot be read")
      try await app.run()
      #expect(try await app.standings()["live.HEIC"] == .noMotion)
      let totals = try await app.totals()
      #expect(totals.keptOff == 1 && totals.heldForAnswer == 1 && totals.inServerTrash == 1 && totals.waiting == 0, "\(totals)")
      #expect(try await newest(app) == nil)
    }
  }

  /// Each has a photo behind it that goes by itself: that one is said, not the newer one that does not go.
  @Test func whatIsInTheWayOfOnePhotoDoesNotHideTheNextOne() async throws {
    try await app(["1.HEIC", "2.HEIC"]) { app, _ async throws in
      _ = await app.sync.sync()
      let two = try key(app, "2.HEIC")
      #expect(try await newest(app) == "2.HEIC")
      await app.engine.setNoRoom([two: 10])
      #expect(try await newest(app) == "1.HEIC", "no room on the server")
      await app.engine.setNoRoom([:])
      await app.engine.setNoSpace([two])
      #expect(try await newest(app) == "1.HEIC", "no space on the device")
      await app.engine.setNoSpace([])
      try await app.engine.keepOff([two])
      #expect(try await newest(app) == "1.HEIC", "kept off the server")
    }
    try await app(["1.HEIC", "gone.HEIC"]) { app, cloud async throws in
      let gone = cloud.store("anna", bytes("gone.HEIC"))
      _ = await app.sync.sync()
      cloud.delete(gone.id)
      try await app.db.write { try $0.deleteAssets([gone.id], gone: true) }
      _ = await app.sync.sync()
      #expect(try await app.totals().heldForAnswer == 1)
      #expect(try await newest(app) == "1.HEIC", "deleted on the server, and the user has not answered")
    }
    try await app(["1.HEIC", "2.HEIC", "bad.HEIC"]) { app, cloud async throws in
      app.phone.onOpen { id, _, _ in if id == "3/L0/001" { throw PhotoReadError.unreadable("damaged") } }
      try await app.run(RunBudget(uploads: 1), .background)
      #expect(cloud.uploads == ["2.HEIC"])
      #expect(try await newest(app) == "1.HEIC", "failed, and not due yet")
    }
  }

  /// The server has no room for any of them: that is said of all, and the newest is still the next.
  @Test func onAFullServerTheNewestIsStillNext() async throws {
    try await app(["1.HEIC", "2.HEIC", "3.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      cloud.change { $0.quotas["anna"] = 20 }
      try await app.run()
      // Which of them got the room is not always the same.
      #expect(cloud.uploads.count == 1)
      try await app.run()
      #expect(try await app.status().reason == .quotaFull)
      #expect(try await newest(app) == (cloud.uploads == ["3.HEIC"] ? "2.HEIC" : "3.HEIC"))
    }
  }

  /// Videos wait for Wi-Fi while photos go: where the photos are is said. Where nothing goes, the newest of all is next.
  @Test func aKindThatMayNotGoNowIsLeftOutWhileTheOtherGoes() async throws {
    try await app(["1.HEIC"], isOn: false) { app, _ async throws in
      app.phone.add("film.MOV", isVideo: true)
      try await app.scan()
      try await app.choose(rules: NetworkRules(photosOnCellular: true))
      app.install.network.set(DeviceNetwork(isCellular: true, isExpensive: true))
      _ = await app.sync.sync()
      #expect(try await newest(app) == "1.HEIC")
      #expect(try await !app.status().newestLeftWaits)
      try await app.choose()
      #expect(try await app.status().reason == .noWiFi)
      #expect(try await newest(app) == "film.MOV")
      try await app.choose(rules: NetworkRules(photosOnCellular: true))
      try await app.run()
      #expect(try await app.standings()["film.MOV"] == .waiting)
      #expect(try await newest(app) == "film.MOV", "only videos are left, and the next is said")
      #expect(try await app.status().newestLeftWaits)
      app.phone.add("2.HEIC")
      try await app.scan()
      #expect(try await newest(app) == "2.HEIC", "a photo goes again")
      #expect(try await !app.status().newestLeftWaits)
    }
  }

  @Test func onlyPhotosOfTheChosenAlbumsCount() async throws {
    try await app(["1.HEIC", "2.HEIC", "3.HEIC"], isOn: false) { app, _ async throws in
      let one = app.phone.album("One", [try key(app, "1.HEIC").localIdentifier])
      let two = app.phone.album("Two", [try key(app, "2.HEIC").localIdentifier])
      try await app.scan()
      _ = await app.sync.sync()
      try await app.choose(albums: [Phone.recents: .none, one: .selected])
      #expect(try await newest(app) == "1.HEIC")
      try await app.choose(albums: [Phone.recents: .none, one: .selected, two: .selected])
      #expect(try await newest(app) == "2.HEIC")
    }
  }

  /// More than a page of them: it looks on behind them.
  @Test func manyThatAreTakenHideNothing() async throws {
    let names = (0..<60).map { "\($0).HEIC" }
    try await app(names) { app, cloud async throws in
      try await app.run(RunBudget(uploads: 50), .background)
      #expect(cloud.uploads.count == 50)
      #expect(try await newest(app) == "9.HEIC")
    }
  }

  /// What the page shows of an upload says when its photo was taken.
  @Test func anUploadSaysWhenItsPhotoWasTaken() async throws {
    try await app(["1.HEIC"]) { app, _ async throws in
      let seen = Box<[RunningUpload]>([])
      app.engine.running.observe { [running = app.engine.running] in seen.value += running.value }
      try await app.run()
      let at = try #require(app.phone.visible().first).createdAt
      #expect(!seen.value.isEmpty && seen.value.allSatisfy { $0.createdAt == at && $0.row != nil })
    }
  }
}
