@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import Foundation
import Testing

/// The table of Android 4.5 and our 4.5 from outside: what the server has in what form, and what becomes of the photo (8.8).
@Suite(.timeLimit(.minutes(2)))
struct AnswersTests {
  private func stacks(_ cloud: Cloud) -> [[RemoteId]] {
    cloud.events.compactMap { if case let .stacked(ids) = $0 { ids } else { nil } }
  }

  /// By checksum, the one on top first.
  private func stacked(_ cloud: Cloud) -> [[String]] {
    let assets = cloud.state.withLock { $0.assets }
    return stacks(cloud).map { $0.map { assets[$0].map { hex($0.sha1) } ?? "?" } }
  }

  private func edit(_ app: App, _ content: String) async throws {
    guard let photo = app.phone.visible().first else { return }
    app.phone.edit(photo.id, content)
    try await app.scan()
  }

  private func id(_ cloud: Cloud, _ app: App, _ content: String) throws -> RemoteId {
    try #require(cloud.of("anna").first { hex($0.sha1) == app.sha1(content) }).id
  }

  // Rows

  @Test func oneThatSyncBroughtIsNotEvenAskedAbout() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC"))
      _ = await app.sync.sync()
      try await app.run()
      #expect(cloud.events.isEmpty)
      #expect(try await app.totals().backedUp == 1)
      #expect(try await app.standings().isEmpty)
    }
  }

  @Test func uploadedByAnotherDeviceSinceTheLastSyncItIsNotSent() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      cloud.store("anna", bytes("a.HEIC"))
      try await app.run()
      #expect(cloud.uploads.isEmpty && app.steps.all.contains("journal accept: after"))
      #expect(try await app.totals().backedUp == 1, "the run looked for it in a sync")
      #expect(try await app.journal.accepted(app.account).isEmpty)
    }
  }

  @Test func whileSyncCannotSaySoItIsConfirmingAndNotSentAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      try await app.run()
      var totals = try await app.totals()
      #expect((totals.confirming, totals.waiting, totals.backedUp) == (1, 0, 0))
      #expect(try await app.status().sentence == .confirming(1))
      #expect(try await app.standings() == ["a.HEIC": .confirming])
      try await app.run()
      #expect(cloud.uploads.count == 1)
      app.sync.isBroken.value = false
      try await app.run()
      totals = try await app.totals()
      #expect((totals.confirming, totals.backedUp) == (0, 1))
    }
  }

  @Test func inTheServersTrashItStaysThere() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      cloud.store("anna", bytes("a.HEIC")) { $0.isTrashed = true }
      try await app.run()
      try await app.run()
      #expect(cloud.uploads.isEmpty)
      #expect(try await app.standings() == ["a.HEIC": .inServerTrash])
      #expect(try await app.status().sentence == .attention(1))
    }
  }

  @Test func deletedForGoodItIsUploadedAgainOnce() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      cloud.delete(try id(cloud, app, bytes("a.HEIC")))
      _ = await app.sync.sync()
      #expect(try await app.run().uploaded == 1)
      #expect(try await app.run().uploaded == 0)
      #expect(cloud.uploads.count == 2)
    }
  }

  @Test func anAcceptedIdThatIsGoneIsNothingAgainAndIsUploadedAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      try await app.run()
      cloud.delete(try id(cloud, app, bytes("a.HEIC")))
      app.sync.isBroken.value = false
      try await app.run()
      #expect(try await app.totals().confirming == 1, "one complete sync without it may have begun before the upload")
      try await app.run()
      try await app.run()
      #expect(try await app.totals().backedUp == 1)
      #expect(cloud.uploads.count == 2)
    }
  }

  @Test func whatTheServerHasAndSyncDoesNotBringIsSyncedAgainOnceAndNeverSentAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      try await app.run()
      let asset = try id(cloud, app, bytes("a.HEIC"))
      cloud.edit(asset) { $0.isSeen = false }
      app.sync.isBroken.value = false
      for _ in 0..<5 { try await app.run() }
      #expect(app.sync.resyncs.value == 0, "a server that is busy with it leaves it out of a sync or two")
      app.later(3_600_000)
      for _ in 0..<5 { try await app.run() }
      #expect(app.sync.resyncs.value == 1)
      #expect(try await app.totals().confirming == 1)
      #expect(cloud.uploads.count == 1)
      cloud.edit(asset) { $0.isSeen = true }
      try await app.run()
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func aResolvedDuplicateIsKeptAsOneAndInTheTrashOnceTheOtherIsInTheTrash() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let kept = cloud.store("anna", "kept")
      cloud.resolve(kept: kept.id, gone: cloud.store("anna", bytes("a.HEIC")))
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate])
      let totals = try await app.totals()
      #expect((totals.keptAsDuplicate, totals.waiting) == (1, 0))
      #expect(cloud.uploads.isEmpty)
      cloud.forget()
      try await app.run()
      #expect(cloud.events.isEmpty, "known from now on")
      cloud.edit(kept.id) { $0.isTrashed = true }
      _ = await app.sync.sync()
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .inServerTrash])
      #expect(try await app.totals().inServerTrash == 1)
      cloud.edit(kept.id) { $0.isTrashed = false }
      _ = await app.sync.sync()
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate])
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func whatIsKeptInsteadInTheTrashIsRestoredFromThere() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let kept = cloud.store("anna", "kept")
      cloud.resolve(kept: kept.id, gone: cloud.store("anna", bytes("a.HEIC")))
      try await app.run()
      cloud.edit(kept.id) { $0.isTrashed = true }
      _ = await app.sync.sync()
      try await app.run()
      let page = try await app.engine.notBackedUp(after: nil, limit: 10)
      #expect(page.photos.map(\.trashed) == [.keptInstead(kept.id)], "what restoring brings back")
      cloud.before.value = { $0.path == "/api/trash/restore/assets" ? .json(#"{"message":"x"}"#, 500) : nil }
      await #expect(throws: AppError.self) { try await app.engine.restore([kept.id]) }
      #expect(try await app.standings() == ["a.HEIC": .inServerTrash], "nothing changes where the server did not restore it")
      cloud.before.value = { _ in nil }
      try await app.engine.restore([kept.id])
      #expect(cloud.state.withLock { $0.assets[kept.id]?.isTrashed } == false)
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate], "at once, before any run")
      let totals = try await app.totals()
      #expect((totals.inServerTrash, totals.keptAsDuplicate, totals.waiting) == (0, 1, 0))
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate])
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func aPhotoWhoseOwnCopyIsInTheTrashIsRestoredFromThere() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let own = cloud.store("anna", bytes("a.HEIC")) { $0.isTrashed = true }
      _ = await app.sync.sync()
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .inServerTrash])
      let page = try await app.engine.notBackedUp(after: nil, limit: 10)
      #expect(page.photos.map(\.trashed) == [.own(own.id)])
      try await app.engine.restore([own.id])
      #expect(try await app.standings().isEmpty, "the sync that follows brings it back")
      #expect(try await app.totals().backedUp == 1)
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func whenTheKeptOneIsDeletedForGoodItsDuplicateUploadsAsAnyPhoto() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let kept = cloud.store("anna", "kept")
      cloud.resolve(kept: kept.id, gone: cloud.store("anna", bytes("a.HEIC")))
      try await app.run()
      cloud.delete(kept.id)
      for _ in 0..<3 {
        _ = await app.sync.sync()
        try await app.run()
      }
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func theKeptOneIsNotSyncedYetSoItIsAskedAbout() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      let kept = cloud.store("anna", "kept"), trashed = cloud.store("anna", "trashed")
      cloud.resolve(kept: kept.id, gone: cloud.store("anna", bytes("a.HEIC")))
      cloud.resolve(kept: trashed.id, gone: cloud.store("anna", bytes("b.HEIC")))
      cloud.edit(trashed.id) { $0.isTrashed = true }
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate, "b.HEIC": .inServerTrash])
      #expect(cloud.server.paths.contains("/api/assets/\(kept.id)"))
    }
  }

  @Test func aDuplicateResolvedBetweenTheCheckAndTheUploadIsNoticedInTheAnswer() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      let kept = cloud.store("anna", "kept")
      _ = await app.sync.sync()
      let gone = cloud.store("anna", "x")
      let sha1 = app.sha1(bytes("a.HEIC"))
      app.onStep.value = { step in
        if step == "upload photo: before" { cloud.change { $0.tombstones["anna" + sha1] = kept.id } }
      }
      cloud.delete(gone.id)
      try await app.run()
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate], "the 200 is not the photo")
    }
  }

  @Test func anIdThatCannotBeReadIsNoPhotoToUploadAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      cloud.store("anna", bytes("a.HEIC")) { $0.visibility = "locked" }
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .confirming])
      app.sync.isBroken.value = false
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .backedUpNotCheckable])
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func anotherUsersCopyBacksNothingUp() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.sync.partners.value = ["ben"]
      cloud.store("ben", bytes("a.HEIC"))
      let result = try await app.run()
      #expect(result.uploaded == 1)
      #expect(cloud.of("anna").count == 1 && cloud.of("ben").count == 1)
    }
  }

  /// immich-29973.
  @Test func anIdThatTurnsOutToBeSomebodyElsesSaysNothingAboutThePhoto() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      app.sync.partners.value = ["ben"]
      let theirs = cloud.store("ben", bytes("a.HEIC"))
      let sha1 = app.sha1(bytes("a.HEIC"))
      cloud.change { $0.tombstones["anna" + sha1] = theirs.id }
      _ = await app.sync.sync()
      try await app.run()
      #expect(try await app.standings() == ["a.HEIC": .confirming], "not backed up, and not a duplicate either")
      #expect(try await app.totals().backedUp == 0)
    }
  }

  @Test func unsupportedTypesAreOutsideTheTotalsUntilTheListChanges() async throws {
    try await app(["a.HEIC", "b.XYZ"]) { app, cloud async throws in
      try await app.run()
      #expect(try await app.standings() == ["b.XYZ": .notSupported])
      var totals = try await app.totals()
      #expect((totals.total, totals.notSupported, totals.backedUp) == (1, 1, 1))
      #expect(cloud.uploads == ["a.HEIC"])
      cloud.change { $0.types = [".heic", ".xyz"] }
      // A new sign-in asks again.
      try await app.signIn()
      try await app.run()
      totals = try await app.totals()
      #expect((totals.total, totals.notSupported, totals.backedUp) == (2, 0, 2))
    }
  }

  @Test func aServerWithoutAListTakesEverythingAndOneThatCannotBeReadKeepsTheKnown() async throws {
    try await app(["a.XYZ"]) { app, cloud async throws in
      try await app.run()
      #expect(try await app.standings() == ["a.XYZ": .notSupported])
      cloud.before.value = { $0.path == "/api/server/media-types" ? .json(#"{"message":"x"}"#, 500) : nil }
      try await app.signIn()
      try await app.run()
      #expect(try await app.standings() == ["a.XYZ": .notSupported])
      cloud.before.value = { _ in nil }
      cloud.change { $0.types = nil }
      try await app.signIn()
      try await app.run()
      #expect(cloud.uploads == ["a.XYZ"])
    }
  }

  @Test func whatCannotBeReadIsSaidToBeAndIsInNobodysWay() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      let id = try #require(app.phone.visible().first { $0.name == "a.HEIC" }?.id)
      app.phone.onOpen { photo, _, _ in if photo == id { throw PhotoReadError.unreadable("x") } }
      try await app.run()
      #expect(cloud.uploads == ["b.HEIC"])
      #expect(try await app.reason("a.HEIC") == .unreadable)
      #expect(try await app.totals().failing == [.unreadable: 1])
      #expect(try await app.status().sentence == .failed(1))
    }
  }

  // Edits

  @Test func anEditIsUploadedAndGoesOnTopOfWhatItReplaces() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      try await edit(app, "edited")
      #expect(try await app.run().uploaded == 1)
      #expect(stacked(cloud) == [[app.sha1("edited"), app.sha1(bytes("a.HEIC"))]])
      try await edit(app, "edited again")
      try await app.run()
      #expect(stacked(cloud).last == [app.sha1("edited again"), app.sha1("edited")])
      try await app.run()
      #expect(stacks(cloud).count == 2)
      #expect(cloud.of("anna").count == 3, "nothing is replaced")
    }
  }

  /// immich-31577, immich-31082.
  @Test func anEditOfAnEditThatWasNeverUploadedGoesOnTopOfWhatTheServerHas() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      try await edit(app, "one")
      try await edit(app, "two")
      try await app.run()
      #expect(stacked(cloud) == [[app.sha1("two"), app.sha1(bytes("a.HEIC"))]])
      #expect(cloud.of("anna").count == 2)
    }
  }

  @Test func anEditBeforeAnySyncSawTheOriginalGoesOnTopOfItAllTheSame() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      app.sync.isBroken.value = true
      try await app.run()
      try await edit(app, "edited")
      try await app.run()
      #expect(stacked(cloud) == [[app.sha1("edited"), app.sha1(bytes("a.HEIC"))]])
    }
  }

  /// immich-31851.
  @Test func anUploadIsNeverStackedWithItself() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      for content in ["edited", bytes("a.HEIC"), "edited"] {
        try await edit(app, content)
        try await app.run()
      }
      for ids in stacks(cloud) { #expect(Set(ids).count == ids.count) }
      #expect(stacks(cloud).count == 1)
      #expect(cloud.of("anna").count == 2)
    }
  }

  /// The answer to the upload is another asset's id, and nobody has looked at it yet.
  @Test func whatTheServerKeepsInsteadOfAnEditIsOnTopOfNothing() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      let other = cloud.store("anna", "other"), edited = app.sha1("edited")
      app.sync.isBroken.value = true
      app.onStep.value = { step in
        if step == "upload photo: before" { cloud.change { $0.tombstones["anna" + edited] = other.id } }
      }
      try await edit(app, "edited")
      try await app.run()
      #expect(stacks(cloud).isEmpty)
      app.sync.isBroken.value = false
      for _ in 0..<3 { try await app.run() }
      #expect(stacks(cloud).isEmpty)
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate])
    }
  }

  /// immich-31851, whatever the two sides believe.
  @Test func oneAssetIsNeverBothHalvesOfAStack() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      let asset = RemoteId.number(9)
      func accepted(_ bytes: String) -> Accepted {
        Accepted(sha1: sha1(bytes), id: asset, relation: .same, isTrashed: false, acceptedAt: 0, syncedAt: nil, absentAt: nil)
      }
      try await app.journal.accept(app.account, accepted("before"), [], [])
      try await app.journal.accept(app.account, accepted("edited"), [], [.stack(previous: sha1("before"))])
      try await app.run()
      #expect(cloud.server.sent("/api/stacks").isEmpty)
      #expect(try await app.journal.followups(app.account).isEmpty)
    }
  }

  @Test func anEditThatTheServerKeepsAsADuplicateIsOnTopOfNothing() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      let original = try id(cloud, app, bytes("a.HEIC")), edited = app.sha1("edited")
      cloud.change { $0.tombstones["anna" + edited] = original }
      try await edit(app, "edited")
      try await app.run()
      #expect(stacks(cloud).isEmpty)
      #expect(try await app.standings() == ["a.HEIC": .keptAsDuplicate])
    }
  }

  @Test(arguments: ["trash", "gone", "theirs", "locked"])
  func nothingIsStackedOnWhatIsInTheTrashGoneSomebodyElsesOrLocked(_ what: String) async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      let asset = try id(cloud, app, bytes("a.HEIC"))
      switch what {
      case "trash": cloud.edit(asset) { $0.isTrashed = true }
      case "locked": cloud.edit(asset) { $0.visibility = "locked" }
      case "theirs":
        cloud.delete(asset)
        app.sync.partners.value = ["ben"]
        cloud.store("ben", bytes("a.HEIC"))
      default: cloud.delete(asset)
      }
      _ = await app.sync.sync()
      try await edit(app, "edited")
      try await app.run()
      #expect(stacks(cloud).isEmpty)
      #expect(try await app.totals().backedUp == 1)
      #expect(try await app.journal.followups(app.account).isEmpty)
    }
  }

  @Test func stackingThatFailsFailsNothingAndIsTriedAgain() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      try await edit(app, "edited")
      cloud.before.value = { $0.path == "/api/stacks" ? .json(#"{"message":"x"}"#, 500) : nil }
      #expect(try await app.run().uploaded == 1)
      #expect(try await app.totals().backedUp == 1)
      let left = try #require(try await app.journal.followups(app.account).first)
      #expect(left.what == .stack(previous: sha1(Data(bytes("a.HEIC").utf8))) && left.nextAt > app.install.wall.value)
      try await app.run()
      #expect(try await app.journal.followups(app.account).first?.tries == 1, "not before its time")
      app.later(left.nextAt - app.install.wall.value)
      cloud.before.value = { _ in nil }
      try await app.run()
      #expect(stacks(cloud).count == 1)
      #expect(try await app.journal.followups(app.account).isEmpty)
    }
  }

  @Test func stackingThatTheServerRefusesIsGivenUp() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      try await edit(app, "edited")
      cloud.before.value = {
        $0.path == "/api/stacks" ? .json(#"{"message":"Stacks can only be created from assets you own"}"#, 403) : nil
      }
      try await app.run()
      #expect(try await app.journal.followups(app.account).isEmpty)
      #expect(try await app.totals().backedUp == 1)
    }
  }

  @Test func anEditThatAnotherDeviceUploadedMeanwhileIsStacked() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      try await app.run()
      try await edit(app, "edited")
      cloud.store("anna", "edited")
      try await app.run()
      #expect(cloud.uploads == ["a.HEIC"])
      #expect(stacked(cloud) == [[app.sha1("edited"), app.sha1(bytes("a.HEIC"))]])
    }
  }

  // Verify

  private func verify(_ app: App) async throws -> VerifyResult {
    let outcome = try await within(30) { [engine = app.engine] in await engine.verify { _ in } }
    guard case let .checked(result) = outcome else {
      Issue.record("\(outcome)")
      throw TookTooLong()
    }
    return result
  }

  @Test func everyPhotoIsCheckedAndPutWhereItBelongs() async throws {
    try await app { app, cloud async throws in
      cloud.change { $0.types = [".heic", ".jpg", ".mov"] }
      for name in ["here", "locked", "trash", "kept", "attention", "missing", "unreadable"] { app.phone.add("\(name).HEIC") }
      app.phone.add("no.XYZ")
      let kept = cloud.store("anna", "kept"), trashed = cloud.store("anna", "trashed") { $0.isTrashed = true }
      cloud.store("anna", bytes("here.HEIC"))
      cloud.store("anna", bytes("locked.HEIC")) { $0.visibility = "locked" }
      cloud.store("anna", bytes("trash.HEIC")) { $0.isTrashed = true }
      cloud.resolve(kept: kept.id, gone: cloud.store("anna", bytes("kept.HEIC")))
      cloud.resolve(kept: trashed.id, gone: cloud.store("anna", bytes("attention.HEIC")))
      app.phone.add("live.HEIC", video: "moves")
      cloud.store("anna", bytes("live.HEIC"))
      app.phone.add("other.HEIC", video: "moves too")
      let other = cloud.store("anna", "another video", name: "v.MOV") { $0.visibility = "hidden" }
      cloud.store("anna", bytes("other.HEIC")) { $0.video = other.id }
      app.phone.add("whole.HEIC", video: "moves well")
      let video = cloud.store("anna", "moves well", name: "w.MOV") { $0.visibility = "hidden" }
      cloud.store("anna", bytes("whole.HEIC")) { $0.video = video.id }
      let cloudOnly = app.phone.add("icloud.HEIC")
      app.phone.offload(cloudOnly)
      try await app.scan()
      let unreadable = try #require(app.phone.visible().first { $0.name == "unreadable.HEIC" })
      try await app.db.write {
        try $0.execute("UPDATE device_asset SET state = 'unreadable', checksum = NULL WHERE id = ?1", unreadable.id)
      }
      try await app.choose(false)
      try await app.run()
      try await app.store.choose(app.account, [Phone.recents: .selected])
      try await app.db.write { try $0.setServerMediaTypes([".heic"], of: app.account) }
      let result = try await verify(app)
      #expect(result.counts == [
          .backedUp: 2, .backedUpNotCheckable: 1, .inServerTrash: 1, .keptAsDuplicate: 1, .needsAttention: 2, .missing: 1,
          .unreadable: 1,
        .notSupported: 1, .notHashed: 1, .backedUpOtherVideo: 1,
      ])
      #expect(result.photos[.backedUp] == nil && result.photos[.missing]?.count == 1)
      #expect(!result.resynced)
      #expect(cloud.uploads.isEmpty)
    }
  }

  @Test func aServerRestoredFromAnOldBackupIsNoticedAndWhatIsMissingUploads() async throws {
    try await app(["a.HEIC", "b.HEIC"]) { app, cloud async throws in
      try await app.run()
      #expect(try await app.totals().backedUp == 2)
      // The stream goes on saying what the server forgot, until everything is asked for anew.
      app.sync.forgets.value = false
      cloud.delete(try id(cloud, app, bytes("a.HEIC")))
      try await app.run()
      #expect(try await app.totals().backedUp == 2, "nothing tells")
      let result = try await verify(app)
      #expect(result.resynced && app.sync.resyncs.value == 1)
      #expect(result.counts[.missing] == 1)
      try await app.run()
      #expect(cloud.of("anna").count == 2)
    }
  }

  @Test func whatWasOnlyUploadedOrDeletedElsewhereMeanwhileIsNoDisagreement() async throws {
    try await app(["a.HEIC"]) { app, cloud async throws in
      _ = await app.sync.sync()
      cloud.store("anna", bytes("a.HEIC"))
      let result = try await verify(app)
      #expect(result.counts == [.backedUp: 1] && !result.resynced)
    }
  }

  @Test func withoutTheServerItIsNotPossibleAndSaysSo() async throws {
    try await app(["a.HEIC"]) { app, _ async throws in
      app.install.network.set(DeviceNetwork(isConnected: false))
      guard case .notPossible(.offline) = await app.engine.verify(progress: { _ in }) else { return #expect(Bool(false)) }
      app.install.network.set(DeviceNetwork())
      app.sync.isBroken.value = true
      guard case .notPossible(.checking) = await app.engine.verify(progress: { _ in }) else { return #expect(Bool(false)) }
    }
  }
}
