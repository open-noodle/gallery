@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
import CoreModel
import Foundation
import Testing

/// Issue 1626: every frame of a burst is backed up, and the server shows them as Photos does, as one stack under the frame
/// Photos shows.
@Suite(.timeLimit(.minutes(2)))
struct BurstTests {
  private func stackings(_ cloud: Cloud) -> [[RemoteId]] {
    cloud.events.compactMap { if case let .stacked(ids) = $0 { ids } else { nil } }
  }

  @Test func everyFrameIsBackedUpAndTheyAreOneStackUnderTheCover() async throws {
    try await app(["single.HEIC"]) { app, cloud async throws in
      _ = app.phone.burst("cover.HEIC", "b.HEIC", "c.HEIC", "d.HEIC")
      try await app.scan()
      #expect(try await app.run().uploaded == 5)
      #expect(try await app.totals().backedUp == 5)
      #expect(cloud.stacks == [["cover.HEIC", "b.HEIC", "c.HEIC", "d.HEIC"]])
      #expect(stackings(cloud).count == 1, "one request for the burst")
      try await app.run()
      #expect(stackings(cloud).count == 1)
    }
  }

  @Test func twoBurstsAreTwoStacks() async throws {
    try await app { app, cloud async throws in
      _ = app.phone.burst("a1.HEIC", "a2.HEIC")
      _ = app.phone.burst("b1.HEIC", "b2.HEIC")
      try await app.scan()
      try await app.run()
      #expect(cloud.stacks == [["a1.HEIC", "a2.HEIC"], ["b1.HEIC", "b2.HEIC"]])
    }
  }

  /// The newest go first, so the cover may come long after the first frames were grouped.
  @Test func aLongBurstIsOneStackUnderItsCoverWhateverCameFirst() async throws {
    try await app(limits: { var limits = UploadLimits(); limits.inFront = 1; return limits }()) { app, cloud async throws in
      let ids = app.phone.burst("cover.HEIC", "b01.HEIC")
      _ = app.phone.frames(of: ids[0], "b02.HEIC", "b03.HEIC", "b04.HEIC", "b05.HEIC", "b06.HEIC", "b07.HEIC", "b08.HEIC", "b09.HEIC",
        "b10.HEIC", "b11.HEIC", "b12.HEIC")
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads.last == "cover.HEIC")
      #expect(cloud.stacks == [["cover.HEIC"] + (1...12).map { String(format: "b%02d.HEIC", $0) }])
      #expect(stackings(cloud).count > 1, "some were grouped before the cover came")
    }
  }

  /// What an app from before left: the cover is on the server, the other frames were never uploaded.
  @Test func framesJoinACoverThatWasUploadedLongAgo() async throws {
    try await app(["cover.HEIC"]) { app, cloud async throws in
      try await app.run()
      let cover = try #require(app.phone.visible().first?.id)
      _ = app.phone.frames(of: cover, "b.HEIC", "c.HEIC")
      try await app.scan()
      #expect(try await app.run().uploaded == 2)
      #expect(cloud.stacks == [["cover.HEIC", "b.HEIC", "c.HEIC"]])
    }
  }

  @Test func theCoverTheUserChoseOnTheServerStays() async throws {
    try await app { app, cloud async throws in
      let ids = app.phone.burst("cover.HEIC", "b.HEIC")
      try await app.scan()
      try await app.run()
      let chosen = try #require(cloud.named("b.HEIC"))
      cloud.change { state in for stack in state.covers.keys { state.covers[stack] = chosen.id } }
      _ = app.phone.frames(of: ids[0], "c.HEIC")
      try await app.scan()
      try await app.run()
      #expect(cloud.stacks == [["b.HEIC", "c.HEIC", "cover.HEIC"]])
    }
  }

  @Test func aStackTheUserTookApartStaysApart() async throws {
    try await app { app, cloud async throws in
      _ = app.phone.burst("cover.HEIC", "b.HEIC")
      try await app.scan()
      try await app.run()
      cloud.change { state in
        state.covers = [:]
        for id in state.assets.keys { state.assets[id]?.stack = nil }
      }
      try await app.scan()
      for _ in 0..<2 { try await app.run() }
      #expect(cloud.stacks.isEmpty && stackings(cloud).count == 1)
    }
  }

  @Test func aFrameInTheTrashOrInAnotherStackIsLeftWhereItIs() async throws {
    try await app { app, cloud async throws in
      let ids = app.phone.burst("cover.HEIC", "trashed.HEIC", "elsewhere.HEIC")
      try await app.scan()
      cloud.store("anna", bytes("trashed.HEIC"), name: "trashed.HEIC") { $0.isTrashed = true }
      let other = cloud.store("anna", "other", name: "other.HEIC")
      let elsewhere = cloud.store("anna", bytes("elsewhere.HEIC"), name: "elsewhere.HEIC")
      cloud.change { state in
        state.next += 1
        let stack = RemoteId.number(state.next)
        state.covers[stack] = other.id
        for id in [other.id, elsewhere.id] { state.assets[id]?.stack = stack }
      }
      try await app.run()
      #expect(cloud.uploads == ["cover.HEIC"])
      #expect(cloud.stacks == [["other.HEIC", "elsewhere.HEIC"]], "a cover alone is no stack")
      _ = app.phone.frames(of: ids[0], "new.HEIC")
      try await app.scan()
      try await app.run()
      #expect(cloud.stacks == [["cover.HEIC", "new.HEIC"], ["other.HEIC", "elsewhere.HEIC"]])
    }
  }

  @Test func aCoverThatWasEditedStaysOnTopOfItsOriginalAndTheFrames() async throws {
    try await app { app, cloud async throws in
      let ids = app.phone.burst("cover.HEIC", "b.HEIC")
      try await app.scan()
      try await app.run()
      app.phone.edit(ids[0], "edited")
      try await app.scan()
      try await app.run()
      #expect(cloud.stacks.count == 1 && cloud.stacks[0].count == 3)
      let top = try #require(cloud.state.withLock { $0.covers.values.first })
      #expect(cloud.of("anna").first { $0.id == top }?.sha1 == Data(hex: app.sha1("edited")))
    }
  }

  @Test func whatNobodyAnsweredIsGroupedLater() async throws {
    try await app { app, cloud async throws in
      _ = app.phone.burst("cover.HEIC", "b.HEIC")
      try await app.scan()
      cloud.before.value = { $0.path == "/api/stacks" ? .json("{}", 503) : nil }
      #expect(try await app.run().uploaded == 2, "the uploads are done all the same")
      #expect(cloud.stacks.isEmpty)
      cloud.before.value = { _ in nil }
      app.install.wall.change { $0 += 86_400_000 }
      try await app.run()
      #expect(cloud.stacks == [["cover.HEIC", "b.HEIC"]])
    }
  }

  /// A frame that went from the server, or into its locked folder, since the last sync makes it refuse the whole request.
  @Test func aStackTheServerRefusedIsAskedForAgain() async throws {
    try await app { app, cloud async throws in
      _ = app.phone.burst("cover.HEIC", "b.HEIC", "c.HEIC")
      try await app.scan()
      cloud.before.value = {
        $0.path == "/api/stacks" ? .json(#"{"message":"Not found or no asset.update access"}"#, 400) : nil
      }
      #expect(try await app.run().uploaded == 3)
      #expect(cloud.stacks.isEmpty)
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.stacks == [["cover.HEIC", "b.HEIC", "c.HEIC"]])
      #expect(try await app.journal.followups(app.account).isEmpty)
    }
  }

  @Test func aStackTheServerAlwaysRefusesIsGivenUp() async throws {
    try await app { app, cloud async throws in
      _ = app.phone.burst("cover.HEIC", "b.HEIC")
      try await app.scan()
      cloud.before.value = {
        $0.path == "/api/stacks" ? .json(#"{"message":"Not found or no asset.update access"}"#, 400) : nil
      }
      for _ in 0..<12 {
        try await app.run()
        app.later(Backoff.longest)
      }
      #expect(try await app.journal.followups(app.account).isEmpty)
      #expect(try await app.totals().backedUp == 2)
    }
  }

  /// The upload extension sends frames while the app does not run, also of a burst no scan has seen yet.
  @Test func whatTheExtensionSentIsGroupedToo() async throws {
    try await app { app, cloud async throws in
      let ids = app.phone.burst("cover.HEIC", "b.HEIC")
      for id in ids {
        let photo = try #require(app.phone.visible().first { $0.id == id })
        let sent = cloud.store("anna", photo.content, name: photo.name)
        try await app.engine.absorb([
          UploadOutcome(
            account: app.account, device: DeviceKey(id), version: Phone.version(photo), sha1: try #require(Data(hex: app.sha1(photo.content))),
            isRead: true, remote: sent.id, finishedAt: app.install.wall.value
          ),
        ])
      }
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(cloud.stacks == [["cover.HEIC", "b.HEIC"]])
    }
  }
}
