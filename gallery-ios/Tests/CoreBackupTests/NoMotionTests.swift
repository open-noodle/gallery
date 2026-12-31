@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// A Live Photo whose photo can be read and whose video cannot: missing or damaged on this device, which is not iCloud, the
/// network or a full disk. It used to be tried for ever and to wait for ever. Now it
/// waits for the user, as needing attention: back it up without its motion, try again, or don't upload it.
@Suite(.timeLimit(.minutes(2)))
struct NoMotionTests {
  private func live(_ fault: PhotoReadError = .gone, _ body: (App, Cloud, DeviceKey) async throws -> Void) async throws {
    try await app { app, cloud async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      // The library says it is a Live Photo until its video is read.
      app.phone.onOpen { _, part, _ in if part == .pairedVideo { throw fault } }
      let key = DeviceKey(try #require(app.phone.visible().first).id)
      try await body(app, cloud, key)
    }
  }

  private func readable(_ app: App) { app.phone.onOpen(nil) }

  private func videoReads(_ app: App) -> Int { app.phone.opened.count { $0.hasSuffix(" video") } }

  @Test(arguments: [PhotoReadError.gone, .unreadable("damaged")])
  func itWaitsForTheUserAndNeedsAttentionInsteadOfWaitingForEver(_ fault: PhotoReadError) async throws {
    try await live(fault) { app, cloud, _ async throws in
      try await app.run()
      #expect(cloud.uploads.isEmpty, "nothing goes before the user chose")
      #expect(try await app.standings() == ["live.HEIC": .noMotion])
      let totals = try await app.totals()
      #expect((totals.noMotion, totals.waiting, totals.backedUp, totals.ready) == (1, 0, 0, 0))
      #expect(totals.failing.isEmpty, "not among those that failed: it has a place of its own")
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.error == .noMotion && attempt.nextAt - attempt.failedAt >= Backoff.rejected)
      #expect(try await app.status().sentence == .attention(1))
    }
  }

  /// iCloud, the network and a full disk are no fault of the video: they are what they always were.
  @Test(arguments: [PhotoReadError.inCloud, .noNetwork, .noSpace])
  func whatIsInTheWayForNowIsNotThis(_ fault: PhotoReadError) async throws {
    try await live(fault) { app, _, _ async throws in
      try await app.run()
      #expect(try await app.standings()["live.HEIC"] != .noMotion)
      #expect(try await app.totals().noMotion == 0)
      #expect(try await app.attempts().allSatisfy { $0.error != .noMotion })
    }
  }

  /// Gallery still looks once a day by itself, and it still needs the user meanwhile; once the video can be read, it goes.
  @Test func itIsLookedAtAgainOnceADayAndGoesWhenTheVideoIsBack() async throws {
    try await live { app, cloud, _ async throws in
      try await app.run()
      let reads = videoReads(app)
      for _ in 0..<3 { try await app.run() }
      #expect(videoReads(app) == reads, "not before its time")
      app.later(Backoff.longest)
      #expect(try await app.totals().noMotion == 1, "due again, and still the user's to settle")
      try await app.run()
      #expect(videoReads(app) == reads + 1)
      #expect(try await app.standings() == ["live.HEIC": .noMotion])
      readable(app)
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
    }
  }

  @Test func tryAgainReadsItNow() async throws {
    try await live { app, cloud, key async throws in
      try await app.run()
      readable(app)
      try await app.engine.retry([key])
      #expect(try await app.standings() == ["live.HEIC": .waiting], "tried now, so on its way again")
      #expect(try await app.totals().noMotion == 0)
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
      #expect(cloud.named("live.HEIC")?.video == cloud.named("live.MOV")?.id)
    }
  }

  @Test func tryAgainThatFailsAgainNeedsTheUserAgain() async throws {
    try await live { app, cloud, key async throws in
      try await app.run()
      try await app.engine.retry([key])
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.standings() == ["live.HEIC": .noMotion])
    }
  }

  /// Only the photo goes, it counts as backed up, and nothing more is tried for its video.
  @Test func withoutMotionThePhotoGoesAloneAndIsBackedUp() async throws {
    try await live { app, cloud, key async throws in
      try await app.run()
      try await app.engine.withoutMotion([key])
      #expect(try await app.totals().noMotion == 0)
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC"])
      #expect(cloud.named("live.HEIC")?.video == nil)
      _ = await app.sync.sync()
      let totals = try await app.totals()
      #expect((totals.backedUp, totals.waiting, totals.lacksVideo, totals.noMotion) == (1, 0, 0, 0))
      #expect(try await app.standings().isEmpty)
      #expect(try await app.status().sentence == .backedUp(1, onlyPicked: false))
      cloud.forget()
      let reads = videoReads(app)
      for _ in 0..<2 {
        app.later(Backoff.longest)
        try await app.run()
      }
      #expect(cloud.events.isEmpty && videoReads(app) == reads, "no repair for ever")
    }
  }

  /// The choice is for the photo as it is: an edit is a new version, which goes whole, its video too when it can be read.
  @Test func theChoiceHoldsForThisVersionOnly() async throws {
    try await live { app, cloud, key async throws in
      try await app.run()
      try await app.engine.withoutMotion([key])
      try await app.run()
      _ = await app.sync.sync()
      readable(app)
      app.phone.edit(key.localIdentifier, "still, edited")
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC", "live.MOV", "live.HEIC"])
      let edited = try #require(cloud.of("anna").first { $0.sha1 == sha1("still, edited") })
      #expect(edited.video != nil)
    }
  }

  /// If the video can be read when the photo goes, it goes with it: the choice only stops waiting for it.
  @Test func withoutMotionStillSendsAVideoThatCanBeReadByThen() async throws {
    try await live { app, cloud, key async throws in
      try await app.run()
      try await app.engine.withoutMotion([key])
      readable(app)
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
    }
  }

  @Test func leftOutItIsNotUploaded() async throws {
    try await live { app, cloud, key async throws in
      try await app.run()
      try await app.engine.keepOff([key])
      #expect(try await app.standings() == ["live.HEIC": .keptOff])
      let totals = try await app.totals()
      #expect((totals.keptOff, totals.noMotion, totals.waiting) == (1, 0, 0))
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.uploads.isEmpty)
    }
  }

  // The photo is on the server already, without its video

  /// It used to be a repair that failed as `rejected` every six hours to a day, for ever.
  @Test(arguments: [PhotoReadError.gone, .unreadable("damaged")])
  func aPhotoOnTheServerWhoseVideoCannotBeReadIsNoEndlessRepair(_ fault: PhotoReadError) async throws {
    try await live(fault) { app, cloud, key async throws in
      cloud.store("anna", "still")
      _ = await app.sync.sync()
      try await app.run()
      #expect(cloud.uploads.isEmpty && !cloud.server.requests.contains { $0.method == "PATCH" })
      #expect(try await app.standings() == ["live.HEIC": .noMotion])
      var totals = try await app.totals()
      #expect((totals.noMotion, totals.waiting, totals.lacksVideo, totals.backedUp) == (1, 0, 0, 0))
      let photo = try #require(try await app.engine.notBackedUp(after: nil, limit: 10).photos.first)
      #expect(photo.photoIsOnServer, "so it cannot be left out any more")

      try await app.engine.withoutMotion([key])
      totals = try await app.totals()
      #expect((totals.noMotion, totals.waiting, totals.backedUp) == (0, 0, 1))
      #expect(try await app.standings().isEmpty)
      let reads = videoReads(app)
      cloud.forget()
      for _ in 0..<2 {
        app.later(Backoff.longest)
        try await app.run()
      }
      #expect(cloud.events.isEmpty && videoReads(app) == reads)
    }
  }

  @Test func aPhotoOnTheServerGetsItsVideoWhenTriedAgainAndItCanBeRead() async throws {
    try await live { app, cloud, key async throws in
      let photo = cloud.store("anna", "still")
      _ = await app.sync.sync()
      try await app.run()
      readable(app)
      try await app.engine.retry([key])
      try await app.run()
      let video = try #require(cloud.named("live.MOV"))
      #expect(cloud.events.contains(.attached(video.id, to: photo.id)))
    }
  }
}
