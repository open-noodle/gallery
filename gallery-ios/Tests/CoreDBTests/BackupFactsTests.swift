import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the uploader asks, against the same tables as `BackupTests`.
struct BackupFactsTests {
  private func synced(_ body: (World, DatabaseBackupFacts) async throws -> Void) async throws {
    try await world { w in
      try await w.completeSync()
      try await w.album("selected", .selected)
      try await body(w, DatabaseBackupFacts(w.db))
    }
  }

  private func names(_ work: BackupWork) -> [String] {
    if case let .page(items, _) = work { items.map(\.device.localIdentifier) } else { ["checking"] }
  }

  @Test func inICloudAreThoseWithoutAChecksumNewestFirst() async throws {
    try await synced { w, facts async throws in
      try await w.photo("old", in: "selected", at: "2024-01-01T00:00:00Z", checksum: .some(nil), inCloud: true)
      try await w.photo("new", in: "selected", at: "2024-02-01T00:00:00Z", checksum: .some(nil), inCloud: true)
      try await w.photo("hashed", in: "selected", inCloud: true)
      try await w.photo("local", in: "selected", checksum: .some(nil))
      try await w.photo("elsewhere", checksum: .some(nil), inCloud: true)
      #expect(names(try await facts.work(w.session, .inCloud, after: nil, limit: 10)) == ["new", "old"])
      #expect(names(try await facts.work(w.session, .hashed, after: nil, limit: 10)) == ["hashed"])
      guard case let .page(first, next) = try await facts.work(w.session, .inCloud, after: nil, limit: 1) else { throw Silence() }
      #expect(
        first.map(\.device.localIdentifier) == ["new"] && first[0].type == .image && first[0].sha1 == nil && first[0].inCloud)
      #expect(names(try await facts.work(w.session, .inCloud, after: next, limit: 10)) == ["old"])
    }
  }

  /// Wherever its bytes are and whether they were read: in one order, page after page.
  @Test func whatIsLeftIsAllTheServerLacksNewestFirst() async throws {
    try await synced { w, facts async throws in
      try await w.photo("cloud", in: "selected", at: "2024-01-01T00:00:00Z", checksum: .some(nil), inCloud: true)
      try await w.photo("unread", in: "selected", at: "2024-02-01T00:00:00Z", checksum: .some(nil))
      try await w.photo("read", in: "selected", at: "2024-03-01T00:00:00Z")
      try await w.photo("there", in: "selected", at: "2024-04-01T00:00:00Z")
      try await w.asset("there")
      try await w.photo("elsewhere", at: "2024-05-01T00:00:00Z")
      guard case let .page(first, next) = try await facts.left(w.session, after: nil, limit: 2) else { throw Silence() }
      #expect(first.map(\.device.localIdentifier) == ["read", "unread"])
      #expect(names(try await facts.left(w.session, after: next, limit: 2)) == ["cloud"])
    }
  }

  @Test func beforeACompleteSyncNothingIsKnown() async throws {
    try await world { w in
      let facts = DatabaseBackupFacts(w.db)
      try await w.album("selected", .selected)
      try await w.photo("a", in: "selected")
      try await w.asset("a")
      for part in BackupPart.allCases {
        #expect(names(try await facts.work(w.session, part, after: nil, limit: 9)) == ["checking"])
      }
      #expect(names(try await facts.left(w.session, after: nil, limit: 9)) == ["checking"])
      #expect(try await facts.counts(w.session, sha1s: [], keys: []) == nil)
      #expect(try await !facts.isWork(w.session, DeviceKey("a")))
      #expect(try await facts.copies(w.session, [sha1("bytes of a")]).map(\.copy) == [.none])
      #expect(try await facts.assets(w.session, [w.id("a")]) == [nil])
      #expect(try await facts.selected(w.session, after: nil, limit: 9).isEmpty)
      #expect(try await facts.find(DeviceKey("a"))?.sha1 == sha1("bytes of a"), "the device needs no server")
    }
  }

  @Test func aCopyIsTheViewersOwnTheUntrashedBeforeTheLockedBeforeTheTrashed() async throws {
    try await synced { w, facts async throws in
      try await w.partner("partner")
      try await w.asset("theirs", owner: "partner", checksum: "theirs")
      try await w.asset("trashed", checksum: "one", deleted: true)
      try await w.asset("locked", checksum: "one", visibility: "locked", library: "l1")
      try await w.asset("shown", checksum: "one", library: "l2", livePhoto: "video")
      try await w.asset("gone", checksum: "two", deleted: true)
      try await w.asset("safe", checksum: "three", visibility: "locked")
      let copies = try await facts.copies(w.session, ["one", "two", "three", "theirs", "none"].map(sha1))
      #expect(copies.map(\.copy) == [.untrashed, .trashed, .locked, .none, .none])
      #expect(copies.map(\.id) == [w.id("shown"), w.id("gone"), w.id("safe"), nil, nil])
      #expect(copies[0].video == w.id("video") && copies[1].video == nil)
    }
  }

  @Test func assetsAreWhoseverTheyAre() async throws {
    try await synced { w, facts async throws in
      try await w.partner("partner")
      try await w.asset("theirs", owner: "partner", checksum: "theirs")
      try await w.asset("mine", visibility: "locked", deleted: true, livePhoto: "v")
      let found = try await facts.assets(w.session, [w.id("theirs"), w.id("nothing"), w.id("mine")])
      #expect(found[0]?.owner == w.id("partner") && found[0]?.sha1 == sha1("theirs") && found[0]?.isTrashed == false)
      #expect(found[1] == nil)
      #expect(
        found[2]?.owner == w.id("viewer") && found[2]?.isTrashed == true && found[2]?.isLocked == true
          && found[2]?.video == w.id("v"))
    }
  }

  @Test func staleRowsAreNoCopies() async throws {
    try await synced { w, facts async throws in
      try await w.asset("a")
      try await w.db.write { try $0.beginReset() }
      try await w.asset("b")
      try await w.completeSync()
      #expect(try await facts.copies(w.session, [sha1("bytes of a"), sha1("bytes of b")]).map(\.copy) == [.none, .untrashed])
    }
  }

  @Test func waitingIsCountedByBytesAndByPhotoInTheSameMoment() async throws {
    try await synced { w, facts async throws in
      try await w.photo("a", in: "selected", checksum: "same")
      try await w.photo("b", in: "selected", checksum: "same", inCloud: true)
      try await w.photo("elsewhere", checksum: "same")
      try await w.photo("there", in: "selected", checksum: "there")
      try await w.asset("there", checksum: "there")
      let found = try #require(try await facts.counts(
        w.session, sha1s: ["same", "there", "none"].map(sha1), keys: ["a", "there", "elsewhere", "none"].map { DeviceKey($0) }
      ))
      #expect(found.bySha1.map(\.all) == [2, 0, 0] && found.bySha1.map(\.inCloud) == [1, 0, 0])
      #expect(found.byKey == [true, false, false, false])
      #expect(found.counts.waiting == 2 && found.counts.backedUp == 1)
    }
  }

  @Test func isWorkSaysWhatWorkWouldBring() async throws {
    try await synced { w, facts async throws in
      try await w.album("excluded", .excluded)
      try await w.photo("yes", in: "selected")
      try await w.photo("unhashed", in: "selected", checksum: .some(nil))
      try await w.photo("excluded", in: "selected", "excluded")
      try await w.photo("there", in: "selected")
      try await w.asset("there")
      try await w.photo("live", in: "selected", style: .livePhoto, paired: "video")
      try await w.asset("live")
      try await w.photo("type", in: "selected", extension: ".xyz")
      try await facts.acceptTypes(w.session.account, [".jpg"])
      for (name, expected) in [
        ("yes", true), ("unhashed", true), ("excluded", false), ("there", false), ("live", true), ("type", false),
        ("nothing", false),
      ] { #expect(try await facts.isWork(w.session, DeviceKey(name)) == expected, "\(name)") }
    }
  }

  @Test func aBurstIsAllItsFramesTheCoverFirstWithWhatTheServerHas() async throws {
    try await synced { w, facts async throws in
      #expect(try await facts.burst(w.session, of: DeviceKey("cover")) == nil, "no scan has seen it")
      try await w.photo("late", at: "2024-01-03T00:00:00Z", checksum: .some(nil), burst: BurstPlace(id: "b", role: .rest))
      try await w.photo("cover", at: "2024-01-02T00:00:00Z", burst: BurstPlace(id: "b", role: .cover))
      try await w.photo("early", at: "2024-01-01T00:00:00Z", burst: BurstPlace(id: "b", role: .picked))
      try await w.photo("another", burst: BurstPlace(id: "c", role: .cover))
      try await w.photo("single")
      try await w.asset("other")
      try await w.stack("stack", cover: "other")
      try await w.asset("early", stack: "stack")
      try await w.asset("cover", deleted: true)
      let frames = try #require(try await facts.burst(w.session, of: DeviceKey("late")))
      #expect(frames.map(\.device.localIdentifier) == ["cover", "early", "late"] && frames.map(\.isCover) == [true, false, false])
      #expect(frames.map(\.copy.copy) == [.trashed, .untrashed, .none] && frames.map(\.sha1) == [sha1("bytes of cover"), sha1("bytes of early"), nil])
      #expect(frames.map(\.stackCover) == [nil, w.id("other"), nil])
      #expect(try await facts.burst(w.session, of: DeviceKey("single")) == [])
      #expect(try await facts.find(DeviceKey("late"))?.isInBurst == true)
      #expect(try await facts.find(DeviceKey("single"))?.isInBurst == false)
    }
  }

  @Test func findTellsOfAnyPhotoThatCanBeSeen() async throws {
    try await synced { w, facts async throws in
      let row = try await w.photo("video", checksum: "v", type: .video)
      let item = try #require(try await facts.find(DeviceKey("video")))
      #expect(
        item.row == RowKey(low: row) && item.type == .video && item.sha1 == sha1("v") && item.task == .upload && !item.isInherited
      )
      try await w.db.write { try $0.markUnavailable(row) }
      #expect(try await facts.find(DeviceKey("video")) == nil)
    }
  }

  @Test func selectedIsEveryPhotoWithHowTheServerHasIt() async throws {
    try await synced { w, facts async throws in
      for name in ["none", "shown", "locked", "trashed", "unsupported", "unread", "pending", "lame"] {
        try await w.photo(
          name, in: "selected", checksum: ["unread", "pending"].contains(name) ? .some(nil) : nil,
          style: name == "lame" ? .livePhoto : .image,
          extension: name == "unsupported" ? ".xyz" : ".jpg"
        )
      }
      try await w.asset("shown")
      try await w.asset("locked", visibility: "locked")
      try await w.asset("trashed", deleted: true)
      try await w.asset("lame")
      try await w.db.write { try $0.execute("UPDATE device_asset SET state = 'unreadable' WHERE id = 'unread'") }
      try await facts.acceptTypes(w.session.account, [".jpg"])
      let found = Dictionary(
        uniqueKeysWithValues: try await facts.selected(w.session, after: nil, limit: 100).map {
          ($0.item.device.localIdentifier, $0)
        })
      #expect(found.mapValues(\.copy) == [
          "none": .none, "shown": .untrashed, "locked": .locked, "trashed": .trashed, "unsupported": .none, "unread": .none,
          "pending": .none,
        "lame": .untrashed,
      ])
      #expect(found.filter { !$0.value.isSupported }.map(\.key) == ["unsupported"])
      #expect(found["unread"]?.hash == .unreadable && found["pending"]?.hash == .pending && found["none"]?.hash == .hashed)
      #expect(
        found.filter { $0.value.lacksVideo }.map(\.key) == ["lame"] && found["lame"]?.item.task == .attachVideo(to: w.id("lame")))
      // In pages that follow each other.
      var all: [String] = [], after: BackupCursor?
      repeat {
        let page = try await facts.selected(w.session, after: after, limit: 3)
        all += page.map(\.item.device.localIdentifier)
        after = page.count == 3 ? page.last.map { BackupCursor(createdAt: $0.item.version.createdAt, row: $0.item.row.low) } : nil
      } while after != nil
      #expect(all.count == 8 && Set(all) == Set(found.keys))
    }
  }

  @Test func aListOfTypesIsWrittenOnlyWhenItIsAnother() async throws {
    try await synced { w, facts async throws in
      try await facts.acceptTypes(w.session.account, [".jpg", ".heic"])
      let version = w.db.version
      try await facts.acceptTypes(w.session.account, [".heic", ".jpg"])
      #expect(w.db.version == version)
      try await facts.acceptTypes(w.session.account, nil)
      #expect(w.db.version > version)
      #expect(try await w.long("SELECT count(*) FROM server_media_type") == 0)
    }
  }

  @Test func whetherAnyAlbumIsSelected() async throws {
    try await world { w in
      let facts = DatabaseBackupFacts(w.db)
      try await w.album("a", AlbumSelection.none)
      try await w.album("b", .excluded)
      #expect(try await !facts.hasSelection(w.session.account))
      try await w.album("a", .selected)
      #expect(try await facts.hasSelection(w.session.account))
      #expect(try await !facts.hasSelection(AccountKey(userId: w.id("other"), local: "here")))
    }
  }

  @Test func whatItWatchesMovesWithTheDeviceTheServerTheTypesAndSync() async throws {
    try await world { w in
      let facts = DatabaseBackupFacts(w.db)
      try await w.album("selected", .selected)
      let count = Counter()
      let watching = Task { for try await _ in facts.changes() { await count.add() } }
      func moves(_ what: String, _ change: () async throws -> Void) async throws {
        try await Task.sleep(for: .milliseconds(30))
        let before = await count.value
        try await change()
        for _ in 0..<500 where await count.value == before { try await Task.sleep(for: .milliseconds(5)) }
        #expect(await count.value > before, "\(what)")
      }
      try await moves("a photo") { try await w.photo("a", in: "selected") }
      try await moves("a server photo") { try await w.asset("b") }
      try await moves("types") { try await facts.acceptTypes(w.session.account, [".jpg"]) }
      try await moves("a whole sync") { try await w.completeSync() }
      try await moves("an album") { try await w.album("more", .selected) }
      watching.cancel()
    }
  }

  @Test func marksAreLookedUpAndNotScanned() async throws {
    try await synced { w, _ async throws in
      let plan = try await w.db.read { sql in
        try [waitingBySha1, waitingByKey, copyStatement, assetStatement, findStatement].flatMap { statement in
          try sql.query("EXPLAIN QUERY PLAN " + statement.literal, row: { $0.text(3) })
        }
      }
      #expect(plan.filter { $0.hasPrefix("SCAN") && $0 != "SCAN sync_state" }.isEmpty, "\(plan)")
    }
  }
}

private actor Counter {
  var value = 0
  func add() { value += 1 }
}

extension String {
  /// Without parameters.
  fileprivate var literal: String {
    replacingOccurrences(of: "?1", with: "x'00'").replacingOccurrences(of: "?2", with: "1").replacingOccurrences(
      of: "?3", with: "x'00'")
  }
}
