@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// A Live Photo is two files and one entry: the video first and hidden, then the photo with its id.
@Suite(.timeLimit(.minutes(2)))
struct LivePhotoTests {
  private func live(
    _ body: (App, Cloud) async throws -> Void, limits: UploadLimits = UploadLimits()
  ) async throws {
    try await app(limits: limits) { app, cloud async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      try await body(app, cloud)
    }
  }

  private func attached(_ cloud: Cloud) -> Int { cloud.events.filter { if case .attached = $0 { true } else { false } }.count }

  @Test func theVideoGoesFirstAndHiddenAndThePhotoNamesIt() async throws {
    try await live { app, cloud async throws in
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
      let video = try #require(cloud.named("live.MOV")), photo = try #require(cloud.named("live.HEIC"))
      #expect(video.fields["visibility"] == "hidden" && video.fields["livePhotoVideoId"] == nil)
      #expect(photo.fields["visibility"] == nil && photo.fields["livePhotoVideoId"] == "\(video.id)")
      #expect(video.sha1 == sha1("moves") && photo.sha1 == sha1("still"))
      #expect(cloud.shown("anna") == ["live.HEIC"])
      #expect(try await app.totals().backedUp == 1)
      #expect(try await app.attempts().isEmpty)
    }
  }

  @Test func oneEntryWithTwoPhases() async throws {
    try await live { app, _ async throws in
      let phases = Events()
      app.onStep.value = { [app] step in
        if step.hasPrefix("upload "), step.hasSuffix("before") {
          for attempt in (try? await app.journal.attempts(app.account)) ?? [] {
            phases.add("\(attempt.device.localIdentifier) \(attempt.phase)")
          }
        }
      }
      try await app.run()
      let id = try #require(app.phone.visible().first).id
      #expect(phases.all == ["\(id) video", "\(id) sending"])
    }
  }

  @Test func aVideoTheServerHasIsNotSentAgain() async throws {
    try await live { app, cloud async throws in
      let there = cloud.store("anna", "moves", name: "x.MOV") { $0.visibility = "hidden" }
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC"])
      #expect(cloud.named("live.HEIC")?.video == there.id)
    }
  }

  @Test func whatTheServerKeepsInsteadOfTheVideoIsNoVideoOfThisPhoto() async throws {
    try await live { app, cloud async throws in
      let other = cloud.store("anna", "a photo")
      let sha1 = app.sha1("moves")
      cloud.change { $0.tombstones["anna" + sha1] = other.id }
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC"], "the photo is not left behind")
      #expect(cloud.named("live.HEIC")?.video == nil)
      try await app.run()
      #expect(try await app.standings() == ["live.HEIC": .waiting])
      guard case .rejected? = try await app.reason("live.HEIC") else {
        Issue.record("it is tried again later, and it says why it is not done")
        return
      }
      #expect(try await app.totals().failing == [.rejected: 1], "and it counts as failing")
      #expect(attached(cloud) == 0)
    }
  }

  @Test(arguments: [(413, "x"), (400, "Unsupported file type")])
  func aVideoThatIsRefusedDoesNotLeaveThePhotoBehind(_ code: Int, _ message: String) async throws {
    try await live { app, cloud async throws in
      cloud.before.value = {
        $0.path == "/api/assets" && Form($0)?.fileName == "live.MOV" ? .json(#"{"message":"\#(message)"}"#, code) : nil
      }
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC"])
      #expect(try await app.standings() == ["live.HEIC": .waiting])
      #expect(try await app.reason("live.HEIC") == .video, "and it is said that its video is missing")
      #expect(try await app.totals().backedUp == 0)
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      try await app.run()
      #expect(attached(cloud) == 1)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func aVideoThatFailsKeepsThePhotoBack() async throws {
    try await live { app, cloud async throws in
      cloud.before.value = {
        $0.path == "/api/assets" && Form($0)?.fileName == "live.MOV" ? .json(#"{"message":"x"}"#, 500) : nil
      }
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.standings() == ["live.HEIC": .waiting])
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
    }
  }

  // Repair

  @Test func aPhotoWithoutItsVideoWaitsForItAndIsRepaired() async throws {
    try await live { app, cloud async throws in
      let photo = cloud.store("anna", "still")
      _ = await app.sync.sync()
      #expect(try await app.standings() == ["live.HEIC": .waiting], "on its way, as nothing has to be decided")
      #expect(try await app.reason("live.HEIC") == .video)
      let totals = try await app.totals()
      #expect((totals.backedUp, totals.waiting, totals.lacksVideo, totals.ready) == (0, 1, 1, 1))
      try await app.run()
      #expect(cloud.uploads == ["live.MOV"], "only the video")
      let video = try #require(cloud.named("live.MOV"))
      #expect(video.visibility == "hidden" && cloud.named("x.jpg")?.video == video.id)
      #expect(cloud.events.contains(.attached(video.id, to: photo.id)))
      #expect(cloud.of("anna").count == 2)
      _ = await app.sync.sync()
      #expect(try await app.totals().backedUp == 1)
      cloud.forget()
      try await app.run()
      #expect(cloud.events.isEmpty)
    }
  }

  @Test func aVideoThatIsThereIsOnlyAttached() async throws {
    try await live { app, cloud async throws in
      let photo = cloud.store("anna", "still")
      let video = cloud.store("anna", "moves", name: "v.MOV") { $0.visibility = "hidden" }
      _ = await app.sync.sync()
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(cloud.events.contains(.attached(video.id, to: photo.id)))
    }
  }

  @Test func untilSyncSaysSoItIsNotAttachedAgainAndThenLookedAtLater() async throws {
    try await live { app, cloud async throws in
      cloud.store("anna", "still")
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      try await app.run()
      #expect(try await app.attempts().first?.phase == .attached)
      try await app.run()
      #expect(attached(cloud) == 1 && cloud.uploads == ["live.MOV"])
      app.later(Backoff.longest)
      try await app.run()
      #expect(attached(cloud) == 2 && cloud.uploads == ["live.MOV"], "doing it twice is harmless")
    }
  }

  @Test func attachingThatFailsIsTriedAgainAndOneThatIsRefusedWaits() async throws {
    try await live { app, cloud async throws in
      let photo = cloud.store("anna", "still")
      _ = await app.sync.sync()
      cloud.before.value = { $0.method == "PATCH" ? .json(#"{"message":"x"}"#, 500) : nil }
      try await app.run()
      #expect(attached(cloud) == 0 && cloud.uploads == ["live.MOV"])
      #expect(try await app.attempts().first?.error == .failed)
      app.later(Backoff.longest)
      cloud.before.value = { $0.method == "PATCH" ? .json(#"{"message":"no"}"#, 400) : nil }
      try await app.run()
      let attempt = try #require(try await app.attempts().first)
      #expect(attempt.error == .rejected && attempt.nextAt - attempt.failedAt >= Backoff.rejected)
      for _ in 0..<3 { try await app.run() }
      #expect(cloud.server.requests.filter { $0.method == "PATCH" }.count == 2, "not before its time")
      #expect(try await app.reason("live.HEIC") == .rejected(message: "no", retryAt: attempt.nextAt))
      cloud.before.value = { _ in nil }
      app.later(Backoff.longest)
      try await app.run()
      #expect(cloud.named("x.jpg")?.video != nil && cloud.uploads == ["live.MOV"])
      _ = photo
    }
  }

  @Test func aPartnersVideoIsNoVideoOfThisPhoto() async throws {
    try await live { app, cloud async throws in
      let theirs = cloud.store("ben", "moves", name: "v.MOV"), sha1 = app.sha1("moves")
      cloud.change { $0.tombstones["anna" + sha1] = theirs.id }
      try await app.run()
      #expect(cloud.named("live.HEIC")?.video == nil && cloud.uploads == ["live.HEIC"])
    }
  }

  @Test func aPartnersPhotoIsNotRepaired() async throws {
    try await live { app, cloud async throws in
      app.sync.partners.value = ["ben"]
      cloud.store("ben", "still")
      try await app.run()
      #expect(attached(cloud) == 0 && cloud.uploads == ["live.MOV", "live.HEIC"])
    }
  }

  @Test func onePhotoThatWasThereBeforeTheCheckGetsItsVideoToo() async throws {
    try await live { app, cloud async throws in
      _ = await app.sync.sync()
      cloud.store("anna", "still")
      for _ in 0..<2 { try await app.run() }
      #expect(cloud.uploads == ["live.MOV"] && attached(cloud) == 1)
      _ = await app.sync.sync()
      #expect(try await app.totals().backedUp == 1)
    }
  }

  // Edges

  /// It used to go as it is and then wait for its video for ever. Now the user is asked first (`NoMotionTests`), and it goes as
  /// it is once they said so.
  @Test func aPhotoThatCallsItselfALivePhotoAndHasNoVideoGoesAsItIsOnceTheUserSaidSo() async throws {
    try await app { app, cloud async throws in
      app.phone.add("live.HEIC", content: "still", video: "moves")
      try await app.scan()
      // The library says so until it is asked for the file.
      app.phone.onOpen { _, part, _ in if part == .pairedVideo { throw PhotoReadError.gone } }
      let id = try #require(app.phone.visible().first).id
      try await app.db.write { try $0.execute("UPDATE device_asset SET paired_checksum = NULL WHERE id = ?1", id) }
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.standings() == ["live.HEIC": .noMotion])
      try await app.engine.withoutMotion([DeviceKey(id)])
      try await app.run()
      #expect(cloud.uploads == ["live.HEIC"])
      #expect(cloud.named("live.HEIC")?.video == nil)
    }
  }

  @Test func anEditedLivePhotoSendsTheEditedPairAndGoesOnTop() async throws {
    try await live { app, cloud async throws in
      try await app.run()
      let id = try #require(app.phone.visible().first).id
      app.phone.change { $0.photos[id]?.video = "moves, edited" }
      app.phone.edit(id, "still, edited")
      try await app.scan()
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC", "live.MOV", "live.HEIC"])
      let edited = try #require(cloud.of("anna").first { $0.sha1 == sha1("still, edited") })
      let video = try #require(cloud.of("anna").first { $0.sha1 == sha1("moves, edited") })
      #expect(edited.video == video.id)
      let original = try #require(cloud.of("anna").first { $0.sha1 == sha1("still") })
      #expect(cloud.events.contains(.stacked([edited.id, original.id])), "the photos, not the videos")
    }
  }

  @Test func theVideosBytesAreCheckedToo() async throws {
    try await live { app, cloud async throws in
      let id = try #require(app.phone.visible().first).id
      // The bytes are others than were hashed, and nothing says so. They are asked about as what they are.
      app.phone.change { $0.photos[id]?.video = "MOVES" }
      try await app.run()
      #expect(cloud.checks.contains(hex(sha1("MOVES"))))
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
      #expect(cloud.named("live.MOV")?.sha1 == sha1("MOVES"))
      #expect(try await app.journal.accepted(app.account).isEmpty)
      let row = try #require(try await app.engine.parts.facts.find(DeviceKey(id)))
      #expect(row.sha1 == sha1("still") && row.pairedSha1 == sha1("MOVES"), "each under its own name")
    }
  }

  @Test func anInheritedPairIsKnownOnceItWasSent() async throws {
    try await live { app, cloud async throws in
      let id = try #require(app.phone.visible().first).id
      try await app.db.write { try $0.execute("UPDATE device_asset SET inherited = 1, paired_checksum = NULL WHERE id = ?1", id) }
      try await app.run()
      #expect(cloud.uploads == ["live.MOV", "live.HEIC"])
      let item = try #require(try await app.engine.parts.facts.find(DeviceKey(id)))
      #expect(!item.isInherited && item.pairedSha1 == sha1("moves"), "every byte of both was read")
    }
  }

  @Test func aPhotoWithTheVideoOfItsLivePhotoBesideItIsTwoPhotos() async throws {
    try await live { app, cloud async throws in
      app.phone.add("saved.MOV", content: "moves", isVideo: true)
      try await app.scan()
      for _ in 0..<2 { try await app.run() }
      #expect(Set(cloud.of("anna").map(\.sha1)) == [sha1("still"), sha1("moves")])
      #expect(try await app.totals().backedUp == 2)
    }
  }
}
