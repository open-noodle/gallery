@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
import CoreModel
import Foundation
import Testing

/// Photos that others already share with the user are left out where the user chose so (#1455), through a sync, the plan and the
/// uploader, the system's uploads too. Which photos those are is SharedBackupTests'. Android's SharedPhotosTest, case by case.
@Suite(.timeLimit(.minutes(2)))
struct SharedPhotosTests {
  private static let space = RemoteId.number(0x5555)

  /// Ben's timeline shows in Anna's, or no more.
  private func partner(_ app: App, inTimeline: Bool = true) async throws {
    app.sync.partners.value = ["ben"]
    // The first sync of a session begins with empty tables.
    if app.sync.status.value.completedAt == nil { #expect(await app.sync.sync()) }
    let (ben, anna) = (Cloud.id("ben"), Cloud.id("anna"))
    try await app.db.write { try $0.upsert(.partner, ben, anna, inTimeline) }
  }

  private func member(_ app: App, shown: Bool) async throws {
    let anna = Cloud.id("anna")
    try await app.db.write { try $0.upsert(.sharedSpaceMember, Self.space, anna, "viewer", 0, shown) }
  }

  /// Ben put the photo into a space of theirs.
  private func inSpace(_ app: App, _ asset: Cloud.Asset) async throws {
    // What a sync brings of a space comes with the assets of others.
    app.sync.partners.value = ["ben"]
    let ben = Cloud.id("ben")
    try await app.db.write {
      try $0.upsert(.sharedSpace, Self.space, "space", nil, nil, ben, nil, nil, true, true, nil, 0, 0)
      try $0.upsert(.sharedSpaceAsset, Self.space, asset.id)
    }
    try await member(app, shown: true)
  }

  private func skip(_ app: App, _ on: Bool = true) async throws { try await app.engine.skipShared(app.account, on) }

  private func numbers(_ app: App) async throws -> [Int] {
    let totals = try await app.totals()
    return [totals.total, totals.backedUp, totals.confirming, totals.waiting, totals.shared]
  }

  private func ref(_ app: App, _ name: String) async throws -> AssetRef {
    let key = DeviceKey(try #require(app.phone.visible().first { $0.name == name }).id)
    let item = try #require(try await app.engine.parts.facts.find(key))
    return try #require(AssetRef(row: item.row, device: key))
  }

  @Test func offWhichItIsUntilTheUserSaysSoASharedPhotoIsBackedUp() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.store("ben", bytes("a.HEIC"))
      try await partner(app)
      for try await skips in app.engine.skipsShared(app.account) {
        #expect(!skips)
        break
      }
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
    }
  }

  @Test func whatAPartnerOrASpaceSharesIsNotSentIsListedAndIsNoPartOfWhatIsBackedUp() async throws {
    try await app(["partner's.HEIC", "space's.HEIC", "mine.HEIC"]) { app, cloud async throws in
      cloud.store("ben", bytes("partner's.HEIC"))
      cloud.store("ben", bytes("space's.HEIC"))
      try await partner(app)
      try await skip(app)
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["mine.HEIC"])
      #expect(await app.sync.sync())
      #expect(try await numbers(app) == [1, 1, 0, 0, 2])
      #expect(try await app.standings() == ["partner's.HEIC": .shared, "space's.HEIC": .shared])
      #expect(try await app.engine.notBackedUp(after: nil, limit: 10).photos.allSatisfy { $0.reason == nil })
      #expect(try await app.status().sentence == .backedUp(1, onlyPicked: false))
      #expect(try await app.run().uploaded == 0)
    }
  }

  /// Nobody has to do anything: the next run after the sync that says so has it.
  @Test func thePhoneSendsItsOwnOnceItIsSharedNoMore() async throws {
    try await app(["trashed.HEIC", "partner's.HEIC", "taken out.HEIC", "space's.HEIC"]) { app, cloud async throws in
      let trashed = cloud.store("ben", bytes("trashed.HEIC"))
      cloud.store("ben", bytes("partner's.HEIC"))
      let takenOut = cloud.store("ben", bytes("taken out.HEIC")), space = cloud.store("ben", bytes("space's.HEIC"))
      try await partner(app)
      #expect(await app.sync.sync())
      try await inSpace(app, takenOut)
      try await inSpace(app, space)
      try await skip(app)
      #expect(try await app.run().uploaded == 0)
      #expect(try await app.totals().shared == 4)
      // Ben's timeline first: for as long as Anna sees that, what he takes out of the space still shows.
      let ends: [(String, () async throws -> Void)] = [
        ("trashed.HEIC", { cloud.edit(trashed.id) { $0.isTrashed = true } }),
        ("partner's.HEIC", { try await partner(app, inTimeline: false) }),
        ("taken out.HEIC", {
          try await app.db.write { try $0.execute("DELETE FROM shared_space_asset WHERE asset_id = ?1", takenOut.id) }
        }),
        ("space's.HEIC", { try await member(app, shown: false) }),
      ]
      for (name, end) in ends {
        try await end()
        #expect(await app.sync.sync())
        #expect(try await app.totals().waiting == 1, "\(name) is no longer shared")
        #expect(try await app.run().uploaded == 1)
        #expect(cloud.uploads.last == name)
      }
      #expect(await app.sync.sync())
      #expect(try await numbers(app) == [4, 4, 0, 0, 0])
    }
  }

  @Test func turnedOffAgainEverythingGoes() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.store("ben", bytes("a.HEIC"))
      try await partner(app)
      try await skip(app)
      #expect(try await app.run().uploaded == 0)
      try await skip(app, false)
      #expect(try await app.run().uploaded == 1)
    }
  }

  @Test func turnedOnItStopsWhatIsOnItsWayAndWhatWaitsBehindIt() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      for name in ["a.HEIC", "b.HEIC"] { cloud.store("ben", bytes(name)) }
      try await partner(app)
      let hasBegun = Shared(false), hasEnded = Shared(false), hasWaitedInVain = Shared(false)
      cloud.before.value = { request in
        guard request.path == "/api/assets" else { return nil }
        if !hasBegun.value {
          hasBegun.value = true
          try? await app.engine.skipShared(app.account, true)
        }
        // The answer comes once the app hung up, which ends the run.
        let end = ContinuousClock.now + .seconds(10)
        while !hasEnded.value, ContinuousClock.now < end { try? await Task.sleep(for: .milliseconds(20)) }
        if !hasEnded.value { hasWaitedInVain.value = true }
        return Reply(code: 500)
      }
      #expect(try await app.run().uploaded == 0)
      hasEnded.value = true
      #expect(!hasWaitedInVain.value)
      cloud.before.value = { _ in nil }
      #expect(hasBegun.value && cloud.uploads.isEmpty)
      #expect(try await app.standings() == ["a.HEIC": .shared, "b.HEIC": .shared])
      #expect(try await numbers(app) == [0, 0, 0, 0, 2])
      #expect(try await app.totals().failing.isEmpty)
    }
  }

  /// What was asked for by hand becomes the user's own copy, and is counted once: as theirs, also before a sync brings it.
  @Test func anUploadTheUserAsksForGoesAllTheSame() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      for name in ["a.HEIC", "b.HEIC"] { cloud.store("ben", bytes(name)) }
      try await partner(app)
      try await skip(app)
      #expect(try await app.run().uploaded == 0)
      _ = try await app.engine.upload([try await ref(app, "a.HEIC")])
      app.onStep.value = { [app] step in if step == "upload photo: before" { app.sync.isBroken.value = true } }
      #expect(try await app.run().uploaded == 1)
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await numbers(app) == [1, 0, 1, 0, 1])
      #expect(try await app.standings() == ["a.HEIC": .confirming, "b.HEIC": .shared])
      app.sync.isBroken.value = false
      #expect(await app.sync.sync())
      #expect(try await numbers(app) == [1, 1, 0, 0, 1])
    }
  }

  /// The page says of it that it goes, for as long as it will: also when it was left meanwhile, and not once it was refused.
  @Test func theListSaysWhichWereAskedFor() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      for name in ["a.HEIC", "b.HEIC"] { cloud.store("ben", bytes(name)) }
      try await partner(app)
      try await skip(app)
      try await app.run()
      func reasons() async throws -> [String: PhotoReason?] {
        let photos = try await app.engine.notBackedUp(after: nil, limit: 10).photos
        #expect(photos.allSatisfy { $0.standing == .shared })
        return Dictionary(uniqueKeysWithValues: photos.map { ($0.name, $0.reason) })
      }
      #expect(try await reasons() == ["a.HEIC": nil, "b.HEIC": nil])
      _ = try await app.engine.upload([try await ref(app, "a.HEIC")])
      #expect(try await reasons() == ["a.HEIC": .next, "b.HEIC": nil])
      cloud.before.value = { $0.path == "/api/assets" ? Reply(code: 413) : nil }
      try await app.run()
      #expect(try await reasons() == ["a.HEIC": nil, "b.HEIC": nil])
    }
  }

  @Test func checkingEveryPhotoDoesNotCallItMissing() async throws {
    try await app(["a.HEIC", "mine.HEIC"]) { app, cloud async throws in
      cloud.store("ben", bytes("a.HEIC"))
      try await partner(app)
      try await skip(app)
      try await app.run()
      guard case let .checked(result) = await app.engine.verify(progress: { _ in }) else { throw TookTooLong() }
      #expect(result.counts == [.backedUp: 1, .shared: 1])
      #expect(!result.resynced)
    }
  }

  /// Deleted on the server and shared by somebody else at once: it neither waits nor is held, and no count goes below zero.
  @Test func theUsersOwnCopyWasDeletedForGoodAndAnotherOneIsShared() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      #expect(await app.sync.sync())
      let own = try #require(cloud.of("anna").first)
      cloud.delete(own.id)
      try await app.db.write { try $0.deleteAssets([own.id], gone: true) }
      #expect(await app.sync.sync())
      #expect(try await app.totals().heldForAnswer == 1)
      cloud.store("ben", bytes("a.HEIC"))
      try await partner(app)
      #expect(await app.sync.sync())
      try await skip(app)
      #expect(try await numbers(app) == [0, 0, 0, 0, 1])
      let totals = try await app.totals()
      #expect((totals.heldForAnswer, totals.deletedOnServer) == (0, 1))
      #expect(try await app.standings() == ["a.HEIC": .shared])
      #expect(try await app.run().uploaded == 0)
    }
  }

  @Test func whatIsKeptOffOrFailedIsNotCountedTwice() async throws {
    try await app(["kept.HEIC", "failed.HEIC"]) { app, cloud async throws in
      cloud.before.value = { $0.path == "/api/assets" ? Reply(code: 413) : nil }
      try await app.run()
      try await app.engine.keepOff([try await ref(app, "kept.HEIC").device].compactMap(\.self))
      #expect(try await app.standings() == ["kept.HEIC": .keptOff, "failed.HEIC": .waiting])
      for name in ["kept.HEIC", "failed.HEIC"] { cloud.store("ben", bytes(name)) }
      try await partner(app)
      #expect(await app.sync.sync())
      try await skip(app)
      #expect(try await numbers(app) == [0, 0, 0, 0, 2])
      let totals = try await app.totals()
      #expect(totals.keptOff == 0 && totals.failing.isEmpty)
      #expect(try await app.standings() == ["kept.HEIC": .shared, "failed.HEIC": .shared])
      try await skip(app, false)
      #expect(try await app.standings() == ["kept.HEIC": .keptOff, "failed.HEIC": .waiting])
    }
  }

  // What the system was handed

  private func handing(_ photos: [String], _ body: (App, Cloud, FakeSystem) async throws -> Void) async throws {
    let cloud = try await Cloud(), system = FakeSystem()
    let app = try await App(Install(), cloud, system: system)
    await app.engine.start()
    try await app.signIn()
    for name in photos { app.phone.add(name) }
    try await app.scan()
    try await app.choose()
    try await body(app, cloud, system)
    await app.close()
    cloud.stop()
  }

  @Test func turnedOnItTakesBackWhatTheSystemWasHanded() async throws {
    try await handing(["a.HEIC", "mine.HEIC"]) { app, cloud, system async throws in
      cloud.store("ben", bytes("a.HEIC"))
      try await partner(app)
      #expect(try await app.run(RunBudget(), .handOver).handed == 2)
      try await skip(app)
      #expect(system.files.count == 1)
      await system.send()
      await system.finish()
      #expect(cloud.uploads == ["mine.HEIC"])
    }
  }

  /// The app is woken, syncs, and finds that somebody shares by now what the system has.
  @Test func whatIsSharedSinceItWasHandedOverIsTakenBackAndWhatTheUserAskedForIsNot() async throws {
    try await handing(["a.HEIC", "asked.HEIC", "asked since.HEIC"]) { app, cloud, system async throws in
      try await skip(app)
      _ = try await app.engine.upload([try await ref(app, "asked.HEIC")])
      #expect(try await app.run(RunBudget(), .handOver).handed == 3)
      _ = try await app.engine.upload([try await ref(app, "asked since.HEIC")])
      for name in ["a.HEIC", "asked.HEIC", "asked since.HEIC"] { cloud.store("ben", bytes(name)) }
      try await partner(app)
      #expect(await app.sync.sync())
      #expect(try await app.run(RunBudget(), .handOver).handed == 0)
      #expect(system.files.count == 2)
      await system.send()
      await system.finish()
      #expect(Set(cloud.uploads) == ["asked.HEIC", "asked since.HEIC"])
    }
  }
}
