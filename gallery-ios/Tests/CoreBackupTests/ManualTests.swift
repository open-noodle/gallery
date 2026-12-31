@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// What the user asks to upload.
@Suite(.timeLimit(.minutes(2)))
struct ManualTests {
  private func ref(_ app: App, _ name: String) async throws -> AssetRef {
    let photo = try #require(app.phone.visible().first { $0.name == name })
    let item = try #require(try await app.engine.parts.facts.find(DeviceKey(photo.id)))
    return try #require(AssetRef(row: item.row, device: item.device))
  }

  private func ask(_ app: App, _ names: String...) async throws {
    var refs: [AssetRef] = []
    for name in names { refs.append(try await ref(app, name)) }
    #expect(try await app.engine.upload(refs).count == names.count)
  }

  @Test func itGoesWithBackupOffWhateverAlbumItIsInAndOverAnyNetwork() async throws {
    try await app(["a.HEIC", "b.HEIC"], isOn: false) { app, cloud async throws in
      try await app.index.choose(app.account, [Phone.recents: .none])
      app.install.network.set(DeviceNetwork(isCellular: true, isExpensive: true, isConstrained: true))
      try await ask(app, "a.HEIC")
      let row = try await ref(app, "a.HEIC").row
      #expect(app.engine.tiles.value[row] == .queued)
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await app.engine.manualUploads().isEmpty)
      #expect(app.engine.tiles.value[row] == nil)
    }
  }

  @Test func oneThatWasNeverHashedIsAndItsRowHasTheChecksumBeforeTheServerCanAnswerWithIt() async throws {
    try await app(isOn: false) { app, cloud async throws in
      app.phone.add("a.HEIC")
      await app.index.refresh()
      let photo = try await ref(app, "a.HEIC")
      _ = try await app.engine.upload([photo])
      let known = Events()
      cloud.before.value = { [app] request in
        if request.path == "/api/assets", let key = photo.device, let item = try? await app.engine.parts.facts.find(key) {
          known.add(item.sha1.map(hex) ?? "none")
        }
        return nil
      }
      try await app.run()
      #expect(known.all == [app.sha1(bytes("a.HEIC"))] && cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func itJumpsTheQueue() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app((0..<5).map { "\($0).HEIC" }, limits: limits) { app, cloud async throws in
      try await ask(app, "0.HEIC", "2.HEIC")
      try await app.run()
      #expect(cloud.uploads.prefix(2) == ["0.HEIC", "2.HEIC"] && cloud.uploads.count == 5)
    }
  }

  @Test func askedForWhileOthersAreOnTheirWayItIsNext() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app((0..<5).map { "\($0).HEIC" }, limits: limits) { app, cloud async throws in
      let first = Shared(true), photo = try await ref(app, "0.HEIC")
      cloud.before.value = { [engine = app.engine] request in
        guard request.path == "/api/assets", first.value else { return nil }
        first.value = false
        _ = try? await engine.upload([photo])
        return nil
      }
      try await app.run()
      #expect(cloud.uploads.prefix(2) == ["4.HEIC", "0.HEIC"])
    }
  }

  @Test func askedForWhileItIsOnItsWayItIsTheSameUploadAndGoesOnWhateverTheNetworkCostsNow() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let reading = Latch(), go = Latch()
      app.phone.onOpen { _, _, _ in
        reading.open()
        await go.wait(20)
      }
      let task = Task { try await app.run() }
      await reading.wait(20)
      try await ask(app, "a.HEIC")
      app.install.network.set(DeviceNetwork(isCellular: true))
      await aMoment()
      go.open()
      #expect(try await task.value.uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await app.engine.manualUploads().isEmpty)
    }
  }

  @Test func askedForWhileAnotherWithItsBytesWaitsInTheQueueTheyAreSentOnce() async throws {
    var limits = UploadLimits()
    limits.inFront = 1
    try await app(limits: limits) { app, cloud async throws in
      app.phone.add("a.HEIC", content: "same")
      app.phone.add("copy.HEIC", content: "same")
      app.phone.add("b.HEIC")
      try await app.scan()
      let first = Shared(true), photo = try await ref(app, "a.HEIC")
      cloud.before.value = { [engine = app.engine] request in
        guard request.path == "/api/assets", first.value else { return nil }
        first.value = false
        _ = try? await engine.upload([photo])
        return nil
      }
      try await app.run()
      #expect(cloud.uploads == ["b.HEIC", "a.HEIC"])
      #expect(try await app.engine.manualUploads().isEmpty)
    }
  }

  @Test func whatTheServerHasIsNotSent() async throws {
    try await app(["a.HEIC", "b.HEIC"], isOn: false) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC"))
      _ = await app.sync.sync()
      cloud.store("anna", bytes("b.HEIC"))
      try await ask(app, "a.HEIC", "b.HEIC")
      try await app.run()
      #expect(cloud.uploads.isEmpty && cloud.checks == [app.sha1(bytes("b.HEIC"))])
      #expect(try await app.engine.manualUploads().isEmpty)
    }
  }

  @Test func onesThatCannotGoSayWhyAndAreNotTriedAgainByThemselves() async throws {
    try await app(["gone.HEIC", "unread.HEIC", "large.HEIC", "no.HEIC"], isOn: false) { app, cloud async throws in
      try await ask(app, "gone.HEIC", "unread.HEIC", "large.HEIC", "no.HEIC")
      let gone = try #require(app.phone.visible().first { $0.name == "gone.HEIC" }).id
      let unread = try #require(app.phone.visible().first { $0.name == "unread.HEIC" }).id
      app.phone.purge(gone)
      app.phone.onOpen { photo, _, _ in if photo == unread { throw PhotoReadError.unreadable("x") } }
      cloud.before.value = { request in
        guard request.path == "/api/assets", let form = Form(request) else { return nil }
        return form.fileName == "large.HEIC" ? .page(413) : .json(#"{"message":"No"}"#, 400)
      }
      try await app.run()
      app.later(Backoff.longest)
      try await app.run()
      let states = Dictionary(uniqueKeysWithValues: try await app.engine.manualUploads().map { ($0.name, $0.state) })
      #expect(states == [
        "gone.HEIC": .failed(.gone, message: nil), "unread.HEIC": .failed(.unreadable, message: nil),
        "large.HEIC": .failed(.tooLarge, message: nil), "no.HEIC": .failed(.rejected, message: "No"),
      ])
      #expect(cloud.server.sent("/api/assets").count == 2)
      cloud.before.value = { _ in nil }
      app.phone.onOpen(nil)
      try await app.engine.retryFailed()
      try await app.run()
      #expect(Set(cloud.uploads) == ["unread.HEIC", "large.HEIC", "no.HEIC"])
    }
  }

  @Test func aConnectionThatFailsDoesNotEndTheRequestNorDoesTheEndOfTheProcess() async throws {
    let cloud = try await Cloud(), install = Install()
    var app = try await App(install, cloud)
    try await app.signIn()
    app.phone.add("a.HEIC")
    try await app.scan()
    try await ask(app, "a.HEIC")
    cloud.before.value = { $0.path == "/api/assets" ? Reply(hangsUp: true) : nil }
    try await app.run()
    #expect(try await app.engine.manualUploads().map(\.state) == [.waiting])
    await app.close()
    app = try await App(install, cloud)
    cloud.before.value = { $0.path == "/api/assets/bulk-upload-check" ? .json("{}", 500) : nil }
    try await app.run()
    let row = try await ref(app, "a.HEIC").row
    #expect(app.engine.tiles.value[row] == .queued, "it shows again")
    cloud.before.value = { _ in nil }
    app.later(Backoff.longest)
    #expect(try await app.run().uploaded == 1)
    #expect(try await app.engine.manualUploads().isEmpty)
    await app.close()
    cloud.stop()
  }

  @Test func cancelledItStopsUnlessBackupWantsItToo() async throws {
    for isOn in [false, true] {
      try await app(["a.HEIC"], isOn: isOn) { app, cloud async throws in
        let request = try #require(try await app.engine.upload([try await ref(app, "a.HEIC")]).first)
        let reading = Latch()
        app.phone.onOpen { [phone = app.phone] _, _, _ in
          reading.open()
          phone.onOpen(nil)
          while true { try await Task.sleep(for: .milliseconds(5)) }
        }
        let task = Task { try await app.run() }
        await reading.wait(20)
        try await app.engine.cancel([request.id])
        _ = try await task.value
        #expect(cloud.uploads == (isOn ? ["a.HEIC"] : []))
        #expect(try await app.engine.manualUploads().isEmpty)
      }
    }
  }

  @Test func oneInICloudIsFetchedOverAnyNetwork() async throws {
    try await app(isOn: false) { app, cloud async throws in
      app.phone.offload(app.phone.add("a.HEIC"))
      try await app.scan()
      app.install.network.set(DeviceNetwork(isCellular: true))
      try await ask(app, "a.HEIC")
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func itGoesBeforeAnySyncBecauseTheServerIsAskedAnyway() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.sync.isBroken.value = true
      try await ask(app, "a.HEIC")
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func whatIsOnlyOnTheServerIsLeftOut() async throws {
    try await app { app, _ async throws in
      let remote = try #require(AssetRef(row: RowKey(low: 99), remote: .number(1)))
      let unknown = try #require(AssetRef(row: RowKey(low: 98), device: DeviceKey("nothing")))
      #expect(try await app.engine.upload([remote, unknown]).isEmpty)
    }
  }

  @Test func theRequestsOfOneAccountAreNotAnothers() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      try await ask(app, "a.HEIC")
      try await app.signIn("ben")
      try await app.run()
      #expect(try await app.engine.manualUploads().isEmpty)
      #expect(cloud.uploads.isEmpty)
      try await app.signIn("anna")
      try await app.run()
      #expect(cloud.of("anna").count == 1 && cloud.of("ben").isEmpty)
    }
  }
}
