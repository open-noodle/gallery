@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// Photos only on this device put into an album or a space (17, 18): uploaded as the user's own, whether backup is on or not,
/// then put there once, also after the app was started again.
@Suite(.timeLimit(.minutes(2)))
struct CollectionUploadsTests {
  private func key(_ app: App, _ name: String) throws -> DeviceKey {
    DeviceKey(try #require(app.phone.visible().first { $0.name == name }).id)
  }

  /// The first list the page would show that fits.
  private func pending(
    _ app: App, _ target: CollectionTarget, _ fits: @escaping @Sendable ([PendingUpload]) -> Bool
  ) async throws -> [PendingUpload] {
    try await within(10) { [engine = app.engine] in
      for await now in engine.pending(into: target) where fits(now) { return now }
      throw TookTooLong()
    }
  }

  private func shape(_ list: [PendingUpload]) -> [String] {
    list.map { "\($0.name) \($0.isFailed ? "failed" : "waiting") \($0.fraction) \($0.reason ?? "-")" }
  }

  private func albumAdds(_ cloud: Cloud) -> [[RemoteId]] {
    cloud.events.compactMap { if case let .addedToAlbum(_, added, _) = $0 { added } else { nil } }.filter { !$0.isEmpty }
  }

  private func spaceAdds(_ cloud: Cloud) -> [[RemoteId]] {
    cloud.events.compactMap { if case let .addedToSpace(_, ids) = $0 { ids } else { nil } }
  }

  @Test func whatIsAskedForIsUploadedWithBackupOffAndPutIntoTheAlbumOnce() async throws {
    try await app(["a.HEIC", "b.HEIC"], isOn: false) { app, cloud async throws in
      let trip = cloud.album("anna", "Trip"), target = CollectionTarget.album(trip.id), a = try key(app, "a.HEIC")
      #expect(await app.engine.request([a, DeviceKey("not there")], into: target) == [a])
      #expect(try await app.engine.manualUploads().map(\.name) == ["a.HEIC"])
      #expect(shape(try await pending(app, target) { !$0.isEmpty }) == ["a.HEIC waiting 0.0 -"])
      #expect(try await pending(app, .space(trip.id)) { _ in true }.isEmpty, "another target has none")
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(cloud.albumContents("anna") == ["Trip": ["a.HEIC"]])
      #expect(try await pending(app, target) { $0.isEmpty }.isEmpty)
      try await app.run()
      #expect(albumAdds(cloud).count == 1, "\(cloud.events)")
      #expect(try await app.journal.collection(app.account).isEmpty)
    }
  }

  @Test func whatIsAskedForSurvivesTheEndOfTheProcessAndIsPutThereOnce() async throws {
    let cloud = try await Cloud(), install = Install()
    var app = try await App(install, cloud)
    try await app.signIn()
    app.phone.add("a.HEIC")
    app.phone.add("b.HEIC")
    try await app.scan()
    try await app.choose(false)
    let space = cloud.space(["anna"]), a = try key(app, "a.HEIC"), b = try key(app, "b.HEIC")
    #expect(await app.engine.request([a], into: .space(space)) == [a])
    await app.close()

    // Asked for, then the process ended: it is uploaded by the next one, but the space does not answer.
    app = try await App(install, cloud)
    cloud.before.value = { $0.path.hasPrefix("/api/shared-spaces/") ? .json("{}", 500) : nil }
    #expect(await app.engine.request([b], into: .space(space)) == [b])
    try await app.run()
    #expect(Set(cloud.uploads) == ["a.HEIC", "b.HEIC"] && cloud.spaceContents(space).isEmpty)
    #expect(shape(try await pending(app, .space(space)) { $0.count == 2 }) == ["a.HEIC waiting 1.0 -", "b.HEIC waiting 1.0 -"])
    await app.close()

    // Uploaded, then the process ended: the next one puts both there in one request, and nothing is uploaded again.
    app = try await App(install, cloud)
    cloud.before.value = { _ in nil }
    cloud.forget()
    app.later(Backoff.longest)
    try await app.run()
    #expect(cloud.uploads.isEmpty)
    #expect(spaceAdds(cloud).map(\.count) == [2])
    #expect(Set(cloud.spaceContents(space)) == ["a.HEIC", "b.HEIC"])
    try await app.run()
    #expect(spaceAdds(cloud).count == 1)
    await app.close()
    cloud.stop()
  }

  @Test func whatTheServerHasAlreadyIsPutThereAsTheServerHasIt() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let had = cloud.store("anna", bytes("a.HEIC"), name: "a.HEIC")
      let space = cloud.space(["anna"])
      _ = await app.engine.request([try key(app, "a.HEIC")], into: .space(space))
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(spaceAdds(cloud) == [[had.id]])
    }
  }

  @Test func oneAlbumOneSpaceAndASpaceAlbumOneUpload() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let trip = cloud.album("anna", "Trip"), shared = cloud.album("anna", "Shared"), space = cloud.space(["anna"])
      let a = try key(app, "a.HEIC")
      for target in [CollectionTarget.album(trip.id), .space(space), .spaceAlbum(space: space, album: shared.id)] {
        #expect(await app.engine.request([a], into: target) == [a])
      }
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(cloud.albumContents("anna") == ["Trip": ["a.HEIC"], "Shared": ["a.HEIC"]])
      #expect(cloud.spaceContents(space) == ["a.HEIC"])
    }
  }

  @Test func anUploadThatFailsShowsWhyAndIsForgottenWhenCleared() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let target = CollectionTarget.album(cloud.album("anna", "Trip").id)
      cloud.before.value = { $0.path == "/api/assets" ? .json(#"{"message":"No"}"#, 400) : nil }
      _ = await app.engine.request([try key(app, "a.HEIC")], into: target)
      try await app.run()
      #expect(shape(try await pending(app, target) { $0.first?.isFailed == true }) == ["a.HEIC failed 0.0 No"])
      await app.engine.cancel(into: target)
      #expect(shape(try await pending(app, target) { _ in true }) == ["a.HEIC failed 0.0 No"], "cancel leaves what failed")
      await app.engine.clearFailed(into: target)
      #expect(try await pending(app, target) { $0.isEmpty }.isEmpty)
      #expect(try await app.engine.manualUploads().isEmpty)
      #expect(try await app.journal.collection(app.account).isEmpty)
    }
  }

  @Test func cancelledNothingGoesUnlessBackupWantsItToo() async throws {
    for isOn in [false, true] {
      try await app(["a.HEIC"], isOn: isOn) { app, cloud async throws in
        let trip = cloud.album("anna", "Trip"), target = CollectionTarget.album(trip.id)
        _ = await app.engine.request([try key(app, "a.HEIC")], into: target)
        await app.engine.cancel(into: target)
        #expect(try await pending(app, target) { $0.isEmpty }.isEmpty)
        #expect(try await app.engine.manualUploads().isEmpty)
        try await app.run()
        #expect(cloud.uploads == (isOn ? ["a.HEIC"] : []))
        #expect(cloud.albumContents("anna") == ["Trip": []], "backup alone puts nothing there")
      }
    }
  }

  /// One target's cancel leaves the upload another one waits for.
  @Test func cancellingOneTargetKeepsTheUploadOfAnother() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let trip = cloud.album("anna", "Trip"), space = cloud.space(["anna"]), a = try key(app, "a.HEIC")
      _ = await app.engine.request([a], into: .album(trip.id))
      _ = await app.engine.request([a], into: .space(space))
      await app.engine.cancel(into: .album(trip.id))
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(cloud.albumContents("anna") == ["Trip": []] && cloud.spaceContents(space) == ["a.HEIC"])
    }
  }

  @Test func whereTheServerRefusesThemEachIsTriedAloneAndTheRefusedOneSaysSo() async throws {
    try await app(["a.HEIC", "b.HEIC"], isOn: false) { app, cloud async throws in
      let space = cloud.space(["anna"])
      let a = try key(app, "a.HEIC"), b = try key(app, "b.HEIC")
      cloud.before.value = { $0.path.hasPrefix("/api/shared-spaces/") ? .json("{}", 500) : nil }
      _ = await app.engine.request([a, b], into: .space(space))
      try await app.run()
      let refused = try #require(cloud.named("b.HEIC")).id
      cloud.before.value = { request in
        guard request.path.hasPrefix("/api/shared-spaces/") else { return nil }
        let ids = request.json["assetIds"] as? [String] ?? []
        return ids.contains("\(refused)") ? .json(#"{"message":"Not yours","statusCode":400}"#, 400) : nil
      }
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.spaceContents(space) == ["a.HEIC"])
      #expect(shape(try await pending(app, .space(space)) { $0.count == 1 }) == ["b.HEIC failed 1.0 Not yours"])
      // Not asked again by itself.
      cloud.forget()
      app.later(Backoff.longest)
      try await app.run()
      #expect(spaceAdds(cloud).isEmpty)
      await app.engine.clearFailed(into: .space(space))
      #expect(try await app.journal.collection(app.account).isEmpty)
    }
  }

  @Test func aSpaceThatTheUserMayNotAddToRefusesAndTheUploadStays() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let space = cloud.space(["ben"])
      _ = await app.engine.request([try key(app, "a.HEIC")], into: .space(space))
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"] && cloud.spaceContents(space).isEmpty)
      #expect(try await pending(app, .space(space)) { $0.first?.isFailed == true }.count == 1)
    }
  }

  @Test func signedOutNothingIsTaken() async throws {
    try await app(["a.HEIC"], isOn: false) { app, cloud async throws in
      let key = try key(app, "a.HEIC")
      try await app.sessions.signOut()
      #expect(await app.engine.request([key], into: .album(cloud.album("anna", "Trip").id)).isEmpty)
    }
  }
}
