@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// Photos that are only in iCloud, and what is staged (4.5, 8.2).
@Suite(.timeLimit(.minutes(2)))
struct CloudPhotoTests {
  private func offloaded(
    _ contents: [String: String] = ["a.HEIC": "in iCloud"], limits: UploadLimits = UploadLimits(), cap: Int64 = Staging.cap,
    _ body: (App, Cloud) async throws -> Void
  ) async throws {
    try await app(limits: limits, stagingCap: cap) { app, cloud async throws in
      for (name, content) in contents.sorted(by: { $0.key < $1.key }) { app.phone.offload(app.phone.add(name, content: content)) }
      try await app.scan()
      try await body(app, cloud)
    }
  }

  private func id(_ app: App, _ name: String = "a.HEIC") throws -> String {
    try #require(app.phone.visible().first { $0.name == name }).id
  }
  private func files(_ app: App) -> [String] {
    (try? FileManager.default.contentsOfDirectory(atPath: app.install.folder.url.appendingPathComponent("staging").path)) ?? []
  }

  @Test func itWaitsAsInICloudIsFetchedOnceKeptForSendingAndDeletedAfter() async throws {
    try await offloaded { app, cloud async throws in
      _ = await app.sync.sync()
      var totals = try await app.totals()
      #expect((totals.waiting, totals.inCloud, totals.hashing) == (1, 1, 0))
      #expect(try await app.reason("a.HEIC") == .inCloud)
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.of("anna").map(\.sha1) == [sha1("in iCloud")])
      #expect(app.phone.opened == ["\(try id(app)) network"], "read once, for hashing and sending")
      #expect(files(app).isEmpty && app.staging.isEmpty)
      totals = try await app.totals()
      #expect((totals.backedUp, totals.waiting, totals.inCloud) == (1, 0, 0))
    }
  }

  @Test func progressWhileItIsFetched() async throws {
    try await offloaded { app, _ async throws in
      let seen = Shared<[RunningUpload.Step]>([])
      app.engine.running.observe { [engine = app.engine] in
        seen.change { $0 += engine.running.value.map(\.step) }
      }
      try await app.run()
      #expect(
        seen.value.contains(.fetching(0)) && seen.value.contains(.fetching(0.5)) && seen.value.last == .sending
          && !seen.value.contains(.sendingVideo), "\(seen.value)")
    }
  }

  @Test func theServerIsAskedBeforeItIsSent() async throws {
    try await offloaded { app, cloud async throws in
      cloud.store("anna", "in iCloud")
      try await app.run()
      #expect(cloud.uploads.isEmpty && files(app).isEmpty)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func oneWithAKnownChecksumIsNotFetchedWhenTheServerHasIt() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      let photo = try id(app)
      app.phone.offload(photo)
      try await app.db.write { try $0.execute("UPDATE device_asset SET in_cloud = 1 WHERE id = ?1", photo) }
      cloud.store("anna", bytes("a.HEIC"))
      try await app.run()
      #expect(app.phone.opened.isEmpty && cloud.uploads.isEmpty)
    }
  }

  @Test func oneWithAKnownChecksumIsFetchedOnceTheServerWantsIt() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app)
      app.phone.offload(photo)
      try await app.db.write { try $0.execute("UPDATE device_asset SET in_cloud = 1, inherited = 1 WHERE id = ?1", photo) }
      try await app.run()
      #expect(app.phone.opened == ["\(photo) network"] && cloud.uploads == ["a.HEIC"])
      #expect(try await app.totals().inherited == 0)
    }
  }

  @Test func oneThatWasOffloadedSinceItWasHashedIsFetched() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let photo = try id(app)
      app.phone.offload(photo)
      try await app.run()
      #expect(app.phone.opened == [photo, "\(photo) network"])
      #expect(cloud.of("anna").map(\.sha1) == [sha1(bytes("a.HEIC"))])
    }
  }

  @Test func nothingIsFetchedWhereTheRulesForbidIt() async throws {
    try await offloaded { app, _ async throws in
      app.install.network.set(DeviceNetwork(isCellular: true))
      #expect(try await app.run().stop == .blocked(.noWiFi))
      app.install.network.set(DeviceNetwork())
      try await app.choose(false)
      #expect(try await app.run().stop == .blocked(.off))
      #expect(app.phone.opened.isEmpty)
    }
  }

  @Test func aNetworkThatCostsStopsTheFetch() async throws {
    try await offloaded { app, cloud async throws in
      let began = Latch()
      app.phone.onOpen { _, _, _ in
        began.open()
        while true { try await Task.sleep(for: .milliseconds(5)) }
      }
      let task = Task { try await app.run() }
      await began.wait(20)
      app.install.network.set(DeviceNetwork(isConstrained: true))
      #expect(try await task.value.stop == .blocked(.noWiFi))
      #expect(files(app).isEmpty && app.staging.isEmpty)
      app.phone.onOpen(nil)
      app.install.network.set(DeviceNetwork())
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func withoutTheNetworkOfICloudItIsTriedAgainAndNothingIsHeldAgainstThePhoto() async throws {
    try await offloaded { app, cloud async throws in
      app.phone.onOpen { _, _, network in if network { throw PhotoReadError.noNetwork } }
      let result = try await app.run()
      #expect(result.retryAt == app.install.wall.value + 60_000)
      #expect(try await app.attempts().isEmpty)
      #expect(try await app.run().uploaded == 0)
      app.phone.onOpen(nil)
      app.later(60_000)
      #expect(try await app.run().uploaded == 1)
      _ = cloud
    }
  }

  @Test func oneThatICloudDoesNotGiveWaitsAndIsNotInTheWay() async throws {
    try await offloaded(["a.HEIC": "a", "b.HEIC": "b"]) { app, cloud async throws in
      let bad = try id(app, "b.HEIC")
      app.phone.onOpen { photo, _, _ in if photo == bad { throw PhotoReadError.unreadable("x") } }
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      guard case .cloud = try await app.reason("b.HEIC") else { return #expect(Bool(false)) }
      #expect(try await app.totals().failing == [.cloud: 1])
    }
  }

  @Test func twoGigabytesStayFree() async throws {
    try await offloaded { app, cloud async throws in
      app.install.free.value = 999
      try await app.run()
      #expect(app.phone.opened.isEmpty && cloud.uploads.isEmpty)
      #expect(try await app.reason("a.HEIC") == .noSpace)
      #expect(try await app.attempts().isEmpty)
      app.install.free.value = 1_000_000
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func withLittleSpaceWhatIsOnTheDeviceGoesAllTheSame() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      // Less than a fetch must leave, more than a copy needs.
      app.install.free.value = 999
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func withNoSpaceAtAllItWaitsWithThatReasonAndTheRunEnds() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.install.free.value = 10
      let result = try await app.run()
      #expect(result.stop == .done && result.retryAt == app.install.wall.value + 60_000 && cloud.uploads.isEmpty)
      #expect(try await app.reason("a.HEIC") == .noSpace)
      #expect(try await app.attempts().allSatisfy { $0.error == nil })
      app.install.free.value = .max
      #expect(try await app.run().uploaded == 1)
    }
  }

  /// Photos are small; they need no disk at all.
  @Test func whatFitsIntoMemoryNeedsNoSpace() async throws {
    let folder = Folder()
    let staging = Staging(folder.url.appendingPathComponent("s")) { 0 }
    staging.sweep()
    let writer = try staging.create(fromCloud: false)
    for _ in 0..<8 { try writer.write(Data(count: 1 << 20)) }
    let file = try writer.finish()
    #expect(file.size == 8 << 20 && !FileManager.default.fileExists(atPath: file.url.path))
    var read = 0
    try file.read { read += $0.count }
    #expect(read == 8 << 20)
    file.delete()
    #expect(staging.isEmpty)
    let large = try staging.create(fromCloud: false)
    try large.write(Data(count: 8 << 20))
    #expect(throws: Staging.Refused.noSpace) { try large.write(Data([1])) }
    #expect(throws: Staging.Refused.noSpace) { _ = try staging.create(fromCloud: true) }
    large.cancel()
    #expect(throws: Staging.Refused.full) { try large.write(Data([1])) }
  }

  @Test func allTogetherStayUnderTheCapAndOneAloneOrWithItsMateMayBeLarger() throws {
    let folder = Folder()
    let staging = Staging(
      folder.url.appendingPathComponent("s"), cap: 100, reserve: 0, localReserve: 0, inMemory: 4, freeSpace: { .max })
    staging.sweep()
    let first = try staging.create(fromCloud: false)
    try first.write(Data(count: 150))
    let photo = try first.finish()
    let video = try staging.create(fromCloud: false, mates: [photo])
    try video.write(Data(count: 150))
    let other = try staging.create(fromCloud: false)
    #expect(throws: Staging.Refused.full) { try other.write(Data([1])) }
    other.cancel()
    video.cancel()
    photo.delete()
    let next = try staging.create(fromCloud: false), another = try staging.create(fromCloud: false)
    try next.write(Data(count: 60))
    try another.write(Data(count: 40))
    #expect(throws: Staging.Refused.full) { try another.write(Data([1])) }
    next.cancel()
    another.cancel()
    #expect(staging.isEmpty)
  }

  @Test func whatIsKeptIsOfOneVersion() throws {
    let folder = Folder()
    let staging = Staging(folder.url.appendingPathComponent("s")) { .max }
    staging.sweep()
    func version(_ n: Int64) -> DeviceVersion {
      DeviceVersion(adjustedAt: n, createdAt: 1, width: 1, height: 1, resourceName: "a")
    }
    let writer = try staging.create(fromCloud: true)
    try writer.write(Data([1]))
    let kept = Kept(), key = DeviceKey("a")
    kept.put(key, StagedPhoto(version: version(1), files: [.photo: try writer.finish()]))
    #expect(kept.get(key, version(1)) != nil)
    #expect(kept.get(key, version(2)) == nil && kept.get(key, version(1)) == nil && staging.isEmpty)
  }

  @Test func theReserveIsTwoGigabytesAndTheCapOne() {
    #expect(Staging.reserve == 2 << 30 && Staging.cap == 1 << 30 && DeviceHasher.reserve == Staging.reserve)
  }

  @Test func oneLargerThanTheCapIsStagedAlone() async throws {
    let large = String(repeating: "x", count: 300)
    try await offloaded(["a.HEIC": "a", "b.HEIC": large, "c.HEIC": "c"], cap: 100) { app, cloud async throws in
      let most = Shared<Int64>(0)
      app.onStep.value = { [staging = app.staging] _ in most.change { $0 = max($0, staging.total) } }
      let result = try await app.run()
      #expect(result.uploaded == 3, "\(result) \(cloud.uploads)")
      #expect(Set(cloud.of("anna").map(\.sha1)) == [sha1("a"), sha1(large), sha1("c")])
      #expect(files(app).isEmpty)
    }
  }

  /// A random run found that nothing went on any more.
  @Test func whatIsKeptOfAVersionThatIsNoMoreIsInNobodysWay() async throws {
    let large = String(repeating: "x", count: 65)
    try await offloaded(["a.HEIC": large, "b.HEIC": large + "b"], cap: 40) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      try await app.run()
      #expect(!app.staging.isEmpty)
      app.phone.edit(try id(app), large + "edited")
      try await app.scan()
      cloud.before.value = { _ in nil }
      for _ in 0..<3 {
        app.later(Backoff.longest)
        try await app.run()
      }
      #expect(Set(cloud.of("anna").map(\.sha1)) == [sha1(large + "edited"), sha1(large + "b")])
      #expect(files(app).isEmpty)
    }
  }

  @Test func theFilesOfAnotherProcessAreSwept() async throws {
    let install = Install()
    let folder = install.folder.url.appendingPathComponent("staging")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try Data([1]).write(to: folder.appendingPathComponent("left"))
    let cloud = try await Cloud()
    let app = try await App(install, cloud)
    #expect(files(app).isEmpty)
    await app.close()
    cloud.stop()
  }

  @Test func whatWasFetchedIsNotFetchedAgainByTheNextRun() async throws {
    try await offloaded { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      try await app.run()
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      #expect(try await app.run().uploaded == 1)
      #expect(app.phone.opened.count == 1)
      #expect(files(app).isEmpty)
    }
  }

  @Test func whatWasFetchedAndIsNotWantedAnyMoreGoes() async throws {
    try await offloaded { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      try await app.run()
      #expect(files(app).count == 1)
      try await app.index.choose(app.account, [Phone.recents: .none])
      try await app.run()
      #expect(files(app).isEmpty && app.staging.isEmpty)
    }
  }

  @Test func anEditWhileItIsFetchedThrowsTheFetchedBytesAway() async throws {
    try await offloaded { app, cloud async throws in
      let photo = try id(app)
      app.phone.onLastByte { [phone = app.phone] _ in
        phone.onLastByte(nil)
        phone.edit(photo, "edited")
      }
      try await app.run()
      #expect(cloud.uploads.isEmpty && files(app).isEmpty)
      #expect(try await app.attempts().first?.error == .changed)
      try await app.scan()
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.of("anna").map(\.sha1) == [sha1("edited")])
    }
  }

  @Test func bytesThatRotOnTheDiskAreNoticedWhileTheyAreSent() async throws {
    try await offloaded { app, cloud async throws in
      let folder = app.install.folder.url.appendingPathComponent("staging")
      app.onStep.value = { [onStep = app.onStep] step in
        guard step == "upload photo: before" else { return }
        onStep.value = { _ in }
        for file in (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [] {
          try? Data("IN iCloud".utf8).write(to: file)
        }
      }
      try await app.run()
      #expect(cloud.of("anna").allSatisfy { $0.sha1 == sha1("in iCloud") })
      #expect(cloud.server.sent("/api/assets").isEmpty)
    }
  }

  @Test func aLivePhotoInICloudIsFetchedAsAPair() async throws {
    try await app { app, cloud async throws in
      app.phone.offload(app.phone.add("live.HEIC", content: "still", video: "moves"))
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
      #expect(Set(cloud.of("anna").map(\.sha1)) == [sha1("still"), sha1("moves")])
      #expect(app.phone.opened.count == 2 && files(app).isEmpty)
    }
  }

  @Test func aLivePhotoInICloudIsRepairedWithWhatIsFetched() async throws {
    try await app { app, cloud async throws in
      let photo = app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      app.phone.offload(photo)
      try await app.db.write {
        try $0.execute("UPDATE device_asset SET in_cloud = 1, paired_checksum = NULL, inherited = 1 WHERE id = ?1", photo)
      }
      cloud.store("anna", "still")
      try await app.run()
      #expect(cloud.uploads == ["live.MOV"], "\(cloud.events) \(app.logged.all)")
      #expect(cloud.named("x.jpg")?.video != nil)
    }
  }
}
