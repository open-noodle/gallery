import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// mobile/test/medium/repositories/backup_repository_test.dart, case by case, then the table of Android 4.5 and our 4.5.
struct BackupTests {
  private struct Page {
    var items: [BackupItem]
    var next: BackupCursor?
  }

  private func page(_ w: World, after: BackupCursor? = nil, limit: Int = 100, hashedOnly: Bool = true) async throws -> Page {
    guard case .page(let items, let next) = try await w.db.read({
      try $0.backupWork(w.session, after: after, limit: limit, hashedOnly: hashedOnly)
    }) else { throw Silence() }
    return Page(items: items, next: next)
  }

  private func candidates(_ w: World, hashedOnly: Bool = true) async throws -> [String] {
    try await page(w, hashedOnly: hashedOnly).items.map(\.device.localIdentifier)
  }

  private func counts(_ w: World) async throws -> BackupCounts {
    guard case .known(let counts) = try await w.db.read({ try $0.backupSummary(w.session) }) else { throw Silence() }
    #expect(counts.total == counts.backedUp + counts.inServerTrash + counts.needsVideo + counts.waiting + counts.unreadable)
    #expect(counts.ready >= 0)
    return counts
  }

  private func expected(_ change: (inout BackupCounts) -> Void) -> BackupCounts {
    var counts = BackupCounts()
    change(&counts)
    return counts
  }

  private func synced(_ body: (World) async throws -> Void) async throws {
    try await world { w in
      try await w.completeSync()
      try await body(w)
    }
  }

  // getAllCounts

  @Test func zerosWhenNoAlbumIsSelected() async throws {
    try await synced { w in
      #expect(try await counts(w) == BackupCounts())
      try await w.album("Recents", kind: .library)
      try await w.album("none", AlbumSelection.none)
      try await w.album("unchosen")
      for album in ["none", "unchosen"] { try await w.photo("in \(album)", in: album) }
      try await w.photo("in none of them")
      #expect(try await counts(w) == BackupCounts())
      #expect(try await candidates(w) == [])
    }
  }

  @Test func aPhotoOfASelectedAlbumIsInTheTotalAndTheRemainder() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.photo("photo", in: "selected")
      #expect(try await counts(w) == expected { $0.total = 1; $0.waiting = 1 })
      #expect(try await counts(w).ready == 1)
    }
  }

  @Test func aBackedUpPhotoIsNotInTheRemainder() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("remote", checksum: "same")
      try await w.photo("photo", in: "selected", checksum: "same")
      #expect(try await counts(w) == expected { $0.total = 1; $0.backedUp = 1 })
    }
  }

  @Test func aPhotoWithoutAChecksumIsBeingProcessed() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.photo("photo", in: "selected", checksum: .some(nil))
      #expect(try await counts(w) == expected { $0.total = 1; $0.waiting = 1; $0.hashing = 1 })
    }
  }

  @Test func aPhotoInAnExcludedAlbumDoesNotCountWhateverElseItIsIn() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.album("excluded", .excluded)
      try await w.photo("in both", in: "selected", "excluded")
      try await w.photo("in excluded", in: "excluded")
      #expect(try await counts(w).total == 0)
      #expect(try await candidates(w) == [])
      try await w.photo("in selected", in: "selected")
      #expect(try await counts(w).total == 1)
      #expect(try await candidates(w) == ["in selected"])
    }
  }

  @Test func aPhotoInSeveralSelectedAlbumsCountsOnce() async throws {
    try await synced { w in
      for name in ["one", "two", "three"] { try await w.album(name, .selected) }
      try await w.photo("photo", in: "one", "two", "three")
      #expect(try await counts(w).total == 1)
      #expect(try await candidates(w) == ["photo"])
    }
  }

  @Test func recentsSelectsEverythingButWhatIsExcludedOrShared() async throws {
    try await synced { w in
      try await w.album("Recents", .selected, kind: .library)
      try await w.album("excluded", .excluded)
      try await w.album("Family", kind: .shared)
      try await w.photo("in no album")
      try await w.photo("in excluded", in: "excluded")
      try await w.photo("family", in: "Family", shared: true)
      #expect(try await candidates(w) == ["in no album"])
      #expect(try await counts(w).total == 1)
      try await w.album("Family", .selected, kind: .shared)
      #expect(try await candidates(w).sorted() == ["family", "in no album"])
      #expect(try await counts(w).total == 2)
      try await w.album("Recents", AlbumSelection.none, kind: .library)
      #expect(try await candidates(w) == ["family"])
    }
  }

  @Test func anotherUsersCopyDoesNotBackAPhotoUp() async throws {
    try await synced { w in
      try await w.partner("partner")
      try await w.album("selected", .selected)
      try await w.asset("partner's", owner: "partner", checksum: "same")
      try await w.photo("photo", in: "selected", checksum: "same")
      #expect(try await counts(w) == expected { $0.total = 1; $0.waiting = 1 })
      #expect(try await candidates(w) == ["photo"])
    }
  }

  @Test func aMixCountsEach() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("remote", checksum: "same")
      try await w.photo("backed up", in: "selected", checksum: "same")
      try await w.photo("hashed", in: "selected")
      try await w.photo("unhashed", in: "selected", checksum: .some(nil))
      #expect(try await counts(w) == expected { $0.total = 3; $0.backedUp = 1; $0.waiting = 2; $0.hashing = 1 })
    }
  }

  /// The owner's Flutter bug: one checksum as upload and as library asset counts twice (finding 15b).
  @Test func aPhotoTheServerHasTwiceCountsOnce() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("uploaded", checksum: "same")
      try await w.asset("in a library", checksum: "same", library: "library")
      try await w.photo("photo", in: "selected", checksum: "same")
      #expect(try await counts(w) == expected { $0.total = 1; $0.backedUp = 1 })
    }
  }

  // getCandidates

  @Test func aPhotoThatIsNotBackedUpIsWork() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      let row = try await w.photo("photo", in: "selected", style: .livePhoto, paired: "video")
      let item = try #require(try await page(w).items.first)
      #expect(item.row == RowKey(low: row))
      #expect(item.device == DeviceKey("photo"))
      #expect(item.task == .upload)
      #expect(item.name == "photo.jpg")
      #expect(item.sha1 == sha1("bytes of photo") && item.pairedSha1 == sha1("video") && item.previousSha1 == nil)
      #expect(item.version == w.photoRow("photo").version)
      #expect(item.isLivePhoto && !item.inCloud)
    }
  }

  @Test func aPhotoThatIsBackedUpIsNot() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("remote", checksum: "same")
      try await w.photo("photo", in: "selected", checksum: "same")
      try await w.photo("control", in: "selected")
      #expect(try await candidates(w) == ["control"])
    }
  }

  @Test func oneWithoutAChecksumIsOnlyWhenAskedFor() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.photo("unhashed", in: "selected", checksum: .some(nil))
      #expect(try await candidates(w) == [])
      #expect(try await candidates(w, hashedOnly: false) == ["unhashed"])
      #expect(try await page(w, hashedOnly: false).items.first?.sha1 == nil)
    }
  }

  @Test func theNewestComesFirst() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      for (name, month) in [("january", "01"), ("march", "03"), ("february", "02")] {
        try await w.photo(name, in: "selected", at: "2024-\(month)-01T00:00:00Z")
      }
      #expect(try await candidates(w) == ["march", "february", "january"])
    }
  }

  @Test func choicesOfAnotherAccountDoNotCount() async throws {
    try await synced { w in
      for name in ["one", "two", "three"] {
        try await w.album(name)
        try await w.photo("in \(name)", in: name)
      }
      try await w.album("one", .selected)
      try await w.album("two", .selected)
      let other = AccountKey(userId: w.session.account.userId, local: "another sign-in")
      try await w.db.write {
        try $0.chooseAlbum(other, "one", .excluded)
        try $0.chooseAlbum(other, "three", .selected)
      }
      #expect(try await candidates(w).sorted() == ["in one", "in two"])
      #expect(try await counts(w).total == 2)
    }
  }

  // immich-33320: types the server does not take

  @Test func anUnsupportedPhotoIsOutsideTheTotalsUntilTheListChangesOrItIsOnTheServer() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.photo("photo", in: "selected")
      try await w.photo("scan", in: "selected", extension: ".djvu")
      try await w.photo("no extension", in: "selected", extension: "")
      try await w.asset("remote", checksum: "same")
      try await w.photo("uploaded", in: "selected", checksum: "same", extension: ".mpv")
      func accept(_ extensions: Set<String>?) async throws {
        try await w.db.write { try $0.setServerMediaTypes(extensions, of: w.session.account) }
      }
      // No list means everything is accepted.
      #expect(try await counts(w) == expected { $0.total = 4; $0.backedUp = 1; $0.waiting = 3 })
      try await accept([".jpg", ".mp4"])
      #expect(try await counts(w) == expected { $0.total = 2; $0.backedUp = 1; $0.waiting = 1; $0.unsupported = 2 })
      #expect(try await candidates(w) == ["photo"])
      try await accept([".jpg", ".djvu"])
      #expect(try await candidates(w).sorted() == ["photo", "scan"])
      try await accept(nil)
      #expect(try await counts(w) == expected { $0.total = 4; $0.backedUp = 1; $0.waiting = 3 })
    }
  }

  // The table of 4.5

  @Test func whateverFormTheServerHasItInItIsNotUploaded() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      for visibility in ["timeline", "archive", "hidden", "locked"] {
        try await w.asset(visibility, visibility: visibility)
        try await w.photo("\(visibility) on device", in: "selected", checksum: "bytes of \(visibility)")
      }
      try await w.asset("trashed", deleted: true)
      try await w.photo("trashed on device", in: "selected", checksum: "bytes of trashed")
      try await w.asset("in a library", checksum: "l", library: "library")
      try await w.photo("library on device", in: "selected", checksum: "l")
      #expect(try await candidates(w, hashedOnly: false) == [])
      #expect(try await counts(w) == expected { $0.total = 6; $0.backedUp = 5; $0.inServerTrash = 1 })
    }
  }

  @Test func anUntrashedCopyWinsOverATrashedOne() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("trashed", checksum: "same", deleted: true)
      try await w.asset("in a library", checksum: "same", library: "library")
      try await w.photo("photo", in: "selected", checksum: "same")
      #expect(try await counts(w) == expected { $0.total = 1; $0.backedUp = 1 })
    }
  }

  @Test func deletedForGoodOnTheServerItIsUploadedAgain() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("remote", checksum: "same")
      try await w.photo("photo", in: "selected", checksum: "same")
      try await w.deleteAsset("remote")
      #expect(try await candidates(w) == ["photo"])
    }
  }

  @Test func aChangedPhotoIsWorkAgainWithTheChecksumTheServerMayHold() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("remote", checksum: "same")
      try await w.photo("photo", in: "selected", checksum: "same")
      try await w.setChecksum("photo", "edited")
      let item = try #require(try await page(w).items.first)
      #expect(item.sha1 == sha1("edited") && item.previousSha1 == sha1("same"))
    }
  }

  @Test func whatCannotBeReadIsCountedNotTried() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.photo("broken", in: "selected", checksum: .some(nil))
      try await w.db.write { try $0.execute("UPDATE device_asset SET state = 'unreadable'") }
      #expect(try await candidates(w, hashedOnly: false) == [])
      #expect(try await counts(w) == expected { $0.total = 1; $0.unreadable = 1 })
    }
  }

  @Test func whatCannotBeReachedIsNeitherPlannedNorCounted() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      let row = try await w.photo("photo", in: "selected")
      try await w.db.write { try $0.markUnavailable(row) }
      #expect(try await candidates(w, hashedOnly: false) == [])
      #expect(try await counts(w) == BackupCounts())
    }
  }

  // iOS

  @Test func whatIsOnlyInICloudIsCountedApart() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.photo("here", in: "selected", checksum: .some(nil))
      try await w.photo("there", in: "selected", checksum: .some(nil), inCloud: true)
      try await w.photo("hashed and gone again", in: "selected", inCloud: true)
      try await w.asset("remote", checksum: "same")
      try await w.photo("backed up", in: "selected", checksum: "same", inCloud: true)
      #expect(try await counts(w) == expected { $0.total = 4; $0.backedUp = 1; $0.waiting = 3; $0.inCloud = 2; $0.hashing = 1 })
      #expect(try await counts(w).ready == 0)
      let items = try await page(w, hashedOnly: false).items
      #expect(Set(items.filter(\.inCloud).map(\.device.localIdentifier)) == ["there", "hashed and gone again"])
    }
  }

  @Test func anInheritedChecksumBacksUpAndIsCountedApart() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("remote", checksum: "same")
      try await w.photo("photo", in: "selected", checksum: .some(nil))
      try await w.upsert(.remoteAssetCloudId, w.id("remote"), "cloud", millis(noon), nil, nil, nil)
      try await w.db.write {
        try $0.setCloudId($0.long("SELECT row_key FROM device_asset"), "cloud")
        try $0.inheritChecksums()
      }
      #expect(try await counts(w) == expected { $0.total = 1; $0.backedUp = 1; $0.inherited = 1 })
      #expect(try await candidates(w) == [])
    }
  }

  @Test func aLivePhotoTheServerHasWithoutItsVideoNeedsTheVideo() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("still", checksum: "same")
      try await w.photo("live", in: "selected", checksum: "same", style: .livePhoto, paired: "video")
      try await w.asset("plain", checksum: "plain")
      try await w.photo("not live", in: "selected", checksum: "plain")
      let item = try #require(try await page(w).items.first)
      #expect(try await candidates(w) == ["live"])
      #expect(item.task == .attachVideo(to: w.id("still")))
      #expect(try await counts(w) == expected { $0.total = 2; $0.backedUp = 1; $0.needsVideo = 1 })
      try await w.asset("still", checksum: "same", livePhoto: "video")
      #expect(try await candidates(w) == [])
      #expect(try await counts(w) == expected { $0.total = 2; $0.backedUp = 2 })
    }
  }

  @Test func aVideoInAnyOfTheServersCopiesWillDoAndATrashedPhotoIsNotRepaired() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.asset("uploaded", checksum: "a")
      try await w.asset("in a library", checksum: "a", library: "library", livePhoto: "video")
      try await w.photo("one copy has it", in: "selected", checksum: "a", style: .livePhoto, paired: "v")
      try await w.asset("trashed", checksum: "b", deleted: true)
      try await w.photo("trashed on device", in: "selected", checksum: "b", style: .livePhoto, paired: "v")
      try await w.asset("trashed with video", checksum: "c", deleted: true, livePhoto: "video 2")
      try await w.asset("untrashed without", checksum: "c", library: "library")
      try await w.photo("only the trashed one has it", in: "selected", checksum: "c", style: .livePhoto, paired: "v")
      #expect(try await candidates(w) == ["only the trashed one has it"])
      #expect(try await counts(w) == expected { $0.total = 3; $0.backedUp = 1; $0.inServerTrash = 1; $0.needsVideo = 1 })
    }
  }

  @Test func aPartnersStillIsNotRepaired() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      try await w.partner("partner")
      try await w.asset("theirs", owner: "partner", checksum: "same")
      try await w.photo("live", in: "selected", checksum: "same", style: .livePhoto, paired: "v")
      #expect(try await page(w).items.first?.task == .upload)
    }
  }

  // Nothing is planned before a complete sync, and stale rows back nothing up.

  private func isChecking(_ w: World, _ session: Session? = nil) async throws -> Bool {
    let session = session ?? w.session
    let work = try await w.db.read { try $0.backupWork(session, limit: 10) }
    let summary = try await w.db.read { try $0.backupSummary(session) }
    guard case .checking = work, case .checking = summary else { return false }
    return true
  }

  @Test func beforeTheFirstCompleteSyncOfASessionEverythingIsBeingChecked() async throws {
    try await world { w in
      try await w.album("selected", .selected)
      try await w.photo("photo", in: "selected")
      #expect(try await isChecking(w))
      try await w.completeSync()
      #expect(try await candidates(w) == ["photo"])
      for other in [
        Session(account: w.session.account, generation: 2), Session(account: AccountKey(userId: w.session.account.userId, local: "x"), generation: 1),
      ] { #expect(try await isChecking(w, other)) }
    }
  }

  @Test func duringAResetEverythingIsBeingCheckedAndAfterItOnlyWhatCameBackCounts() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      for name in ["kept", "gone"] {
        try await w.asset(name)
        try await w.photo("\(name) on device", in: "selected", checksum: "bytes of \(name)")
      }
      try await w.db.write { try $0.beginReset() }
      #expect(try await isChecking(w))
      try await w.asset("kept")
      try await w.completeSync()
      #expect(try await candidates(w) == ["gone on device"])
    }
  }

  /// With something held back the plan is open while stale rows are still here.
  @Test func aStaleCopyIsNoneNeitherBackedUpNorInTheTrashNorALivePhotoToRepair() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      for name in ["there", "stale", "stale in the trash"] { try await w.photo(name, in: "selected") }
      try await w.photo("stale live", in: "selected", style: .livePhoto, paired: "v")
      func server(_ names: String...) async throws {
        for name in names { try await w.asset("server's \(name)", checksum: "bytes of \(name)", deleted: name.hasSuffix("trash")) }
      }
      try await server("there", "stale", "stale in the trash", "stale live")
      #expect(try await counts(w) == expected { $0.total = 4; $0.backedUp = 2; $0.inServerTrash = 1; $0.needsVideo = 1 })
      try await w.db.write { try $0.beginReset() }
      try await server("there")
      try await w.completeSync(held: HeldBack(types: ["PartnerAssetV2": false], keep: [.remoteAsset]))
      #expect(try await counts(w) == expected { $0.total = 4; $0.backedUp = 1; $0.waiting = 3 })
      let items = try await page(w).items
      #expect(Set(items.map(\.device.localIdentifier)) == ["stale", "stale in the trash", "stale live"])
      #expect(items.allSatisfy { $0.task == .upload })
    }
  }

  // Pages

  @Test func pagesFollowEachOtherWithoutAGapAlsoWithinOneInstant() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      let names = (0..<7).map { "photo \($0)" }
      for (i, name) in names.enumerated() { try await w.photo(name, in: "selected", at: i < 5 ? noon : "2024-01-02T00:00:00Z") }
      var seen: [String] = []
      var cursor: BackupCursor?
      repeat {
        let page = try await page(w, after: cursor, limit: 2)
        seen += page.items.map(\.device.localIdentifier)
        cursor = page.next
      } while cursor != nil
      #expect(seen == names.reversed())
    }
  }

  @Test func aPhotoThatArrivesBetweenTwoPagesMovesNothing() async throws {
    try await synced { w in
      try await w.album("selected", .selected)
      for i in 1...4 { try await w.photo("photo \(i)", in: "selected", at: "2024-01-0\(i)T00:00:00Z") }
      let first = try await page(w, limit: 2)
      try await w.photo("new", in: "selected", at: "2024-02-01T00:00:00Z")
      #expect(try await page(w, after: first.next, limit: 2).items.map(\.device.localIdentifier) == ["photo 2", "photo 1"])
    }
  }

  @Test func workLooksRowsUpAndScansNoMoreThanTheDevicesOwnIndex() async throws {
    try await synced { w in
      for (sql, args, first) in [
        (workStatement, 6, "SEARCH d USING INDEX device_asset_backup (created_at<?)"),
        (countsStatement, 2, "SCAN d USING INDEX device_asset_backup"),
      ] {
        let plan = try await w.db.read {
          try $0.query("EXPLAIN QUERY PLAN " + sql, [(any Bindable)?](repeating: nil, count: args)) { $0.text(3) }
        }
        #expect(plan.contains { $0.hasPrefix(first) || $0.hasPrefix(first.replacingOccurrences(of: "USING INDEX", with: "USING COVERING INDEX")) }, "\(plan)")
        let scans = plan.filter { $0.hasPrefix("SCAN") && !$0.hasPrefix("SCAN d ") && $0 != "SCAN photos" && $0 != "SCAN sync_state" }
        #expect(scans.isEmpty, "\(scans)")
        #expect(!plan.contains { $0.contains("TEMP B-TREE") }, "\(plan)")
      }
    }
  }
}
