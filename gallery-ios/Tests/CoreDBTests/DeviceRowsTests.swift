import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What a scan leaves behind (device index). Which photos it looks at is the scanner's.
struct DeviceRowsTests {
  private func scan(_ w: World, _ change: (inout DevicePhoto) -> Void = { _ in }) async throws -> Int64 {
    var asset = w.photoRow("photo")
    change(&asset)
    return try await w.db.write { [asset] in try $0.putDeviceAsset(asset, zone: w.zone) }
  }

  private func edited(_ asset: inout DevicePhoto, at: Int64 = 1) {
    let v = asset.version
    asset.version = DeviceVersion(adjustedAt: at, createdAt: v.createdAt, width: v.width, height: v.height, resourceName: v.resourceName)
  }

  @discardableResult
  private func hash(_ w: World, _ row: Int64, _ bytes: String, paired: String? = nil, _ change: (inout DevicePhoto) -> Void = { _ in }) async throws -> Bool {
    var asset = w.photoRow("photo")
    change(&asset)
    return try await w.db.write { [asset] in try $0.setChecksum(row, asset.version, sha1: sha1(bytes), paired: paired.map(sha1)) }
  }

  private struct Hashes: Equatable {
    var state: String
    var checksum: Data?
    var previous: Data?
    var paired: Data?
    var inherited = false
  }

  private func hashes(_ w: World, _ row: Int64) async throws -> Hashes? {
    try await w.db.read {
      try $0.single("SELECT state, checksum, previous_checksum, paired_checksum, inherited FROM device_asset WHERE row_key = ?1", row) {
        Hashes(state: $0.text(0), checksum: $0.blobOrNil(1), previous: $0.blobOrNil(2), paired: $0.blobOrNil(3), inherited: $0.bool(4))
      }
    }
  }

  @Test func aNewPhotoWaitsToBeHashed() async throws {
    try await world { w in
      let row = try await scan(w)
      #expect(try await hashes(w, row) == Hashes(state: "pending"))
    }
  }

  @Test func scanningItAgainWritesNothingAtAll() async throws {
    try await world { w in
      let row = try await scan(w)
      try await hash(w, row, "a")
      let before = try await w.db.write { $0.sql.totalChanges }
      #expect(try await scan(w) == row)
      #expect(try await w.db.write { $0.sql.totalChanges } == before)
      #expect(try await hashes(w, row) == Hashes(state: "hashed", checksum: sha1("a")))
    }
  }

  @Test func whateverIsPartOfTheVersionInvalidatesTheHashAndKeepsItAsThePreviousOne() async throws {
    func version(_ adjusted: Int64?, _ created: String, _ width: Int?, _ height: Int?, _ name: String) -> DeviceVersion {
      DeviceVersion(adjustedAt: adjusted, createdAt: millis(created), width: width, height: height, resourceName: name)
    }
    for changed in [
      version(1, noon, 4000, 3000, "photo.heic"), version(nil, "2024-01-01T12:00:01Z", 4000, 3000, "photo.heic"),
      version(nil, noon, 4001, 3000, "photo.heic"), version(nil, noon, 4000, nil, "photo.heic"), version(nil, noon, 4000, 3000, "FullRender.heic"),
    ] {
      try await world { w in
        let row = try await scan(w)
        try await hash(w, row, "a", paired: "video")
        let after = try await scan(w) { $0.version = changed }
        #expect(try await hashes(w, after) == Hashes(state: "pending", previous: sha1("a")), "\(changed)")
        // A hash of the version before comes too late.
        #expect(try await hash(w, after, "a") == false)
        // Reverted: the old hash is not trusted again.
        #expect(try await hashes(w, scan(w)) == Hashes(state: "pending", previous: sha1("a")))
      }
    }
  }

  /// The modification date moves on favorites, so it only makes the photo worth a look.
  @Test func nothingElseInvalidatesTheHash() async throws {
    let changes: [(inout DevicePhoto) -> Void] = [
      { $0.modifiedAt = 9 }, { $0.isFavorite = true }, { $0.latitude = 1 }, { $0.name = "x" }, { $0.durationMs = 4 }, { $0.otherParts = .raw },
    ]
    for change in changes {
      try await world { w in
        let row = try await scan(w)
        try await hash(w, row, "a")
        #expect(try await scan(w, change) == row)
        #expect(try await hashes(w, row) == Hashes(state: "hashed", checksum: sha1("a")))
      }
    }
  }

  @Test func everythingAScanSeesIsStored() async throws {
    try await world { w in
      var asset = DevicePhoto(
        key: DeviceKey("id"), name: "n", extension: ".mov", type: .video, playbackStyle: .videoLooping, isShared: true,
        version: DeviceVersion(adjustedAt: 1, createdAt: 2, width: 3, height: 4, resourceName: "r")
      )
      asset.modifiedAt = 5
      asset.durationMs = 6
      asset.isFavorite = true
      asset.latitude = 7.5
      asset.longitude = -8.25
      asset.otherParts = [.original, .raw]
      let first = asset
      try await w.db.write { _ = try $0.putDeviceAsset(first, zone: w.zone) }
      let changes: [(inout DevicePhoto) -> Void] = [
        { $0.name = "m" }, { $0.extension = ".mp4" }, { $0.type = .image }, { $0.playbackStyle = .image }, { $0.isShared = false },
        { $0.modifiedAt = nil }, { $0.durationMs = nil }, { $0.isFavorite = false }, { $0.latitude = nil }, { $0.longitude = 1 },
        { $0.otherParts = [] }, { $0.burst = BurstPlace(id: "b", role: .rest) }, { $0.burst = BurstPlace(id: "b", role: .cover) },
        { $0.burst = BurstPlace(id: "c", role: .cover) }, { $0.burst = nil },
      ]
      for change in changes {
        change(&asset)
        let next = asset
        let before = try await w.db.write { $0.sql.totalChanges }
        try await w.db.write { _ = try $0.putDeviceAsset(next, zone: w.zone) }
        #expect(try await w.db.write { $0.sql.totalChanges } == before + 1)
        try await w.db.write { _ = try $0.putDeviceAsset(next, zone: w.zone) }
        #expect(try await w.db.write { $0.sql.totalChanges } == before + 1)
      }
    }
  }

  @Test func aHashOfAVersionThatIsGoneIsDropped() async throws {
    try await world { w in
      let row = try await scan(w)
      _ = try await scan(w) { edited(&$0) }
      #expect(try await hash(w, row, "a") == false)
      #expect(try await hashes(w, row) == Hashes(state: "pending"))
      #expect(try await hash(w, row, "b") { edited(&$0) })
      #expect(try await hash(w, row + 1000, "b") == false)
    }
  }

  @Test func otherBytesThanKnownAreANewVersion() async throws {
    try await world { w in
      let row = try await scan(w)
      try await hash(w, row, "a")
      try await hash(w, row, "b")
      #expect(try await hashes(w, row) == Hashes(state: "hashed", checksum: sha1("b"), previous: sha1("a")))
    }
  }

  @Test func anEditOfAnEditThatWasNeverUploadedKeepsWhatWasUploadedAsThePreviousOne() async throws {
    try await world { w in
      let row = try await scan(w)
      try await hash(w, row, "a")
      try await w.db.write { try $0.rememberUploaded(row, sha1: sha1("a")) }
      _ = try await scan(w) { edited(&$0, at: 1) }
      try await hash(w, row, "b") { edited(&$0, at: 1) }
      _ = try await scan(w) { edited(&$0, at: 2) }
      #expect(try await hashes(w, row) == Hashes(state: "pending", previous: sha1("a")))
    }
  }

  @Test func thePreviousHashFollowsTheUploadsAcrossTwoEdits() async throws {
    try await world { w in
      let row = try await scan(w)
      try await hash(w, row, "a")
      try await w.db.write { try $0.rememberUploaded(row, sha1: sha1("a")) }
      _ = try await scan(w) { edited(&$0, at: 1) }
      try await hash(w, row, "b") { edited(&$0, at: 1) }
      try await w.db.write { try $0.rememberUploaded(row, sha1: sha1("b")) }
      _ = try await scan(w) { edited(&$0, at: 2) }
      #expect(try await hashes(w, row) == Hashes(state: "pending", previous: sha1("b")))
    }
  }

  @Test func bytesTheViewerHasOnTheServerAreThePreviousOnesAPartnersAreNot() async throws {
    for (owner, expected) in [("viewer", "second"), ("partner", "first")] {
      try await world { w in
        let row = try await scan(w)
        try await hash(w, row, "first")
        _ = try await scan(w) { edited(&$0, at: 1) }
        try await hash(w, row, "second") { edited(&$0, at: 1) }
        try await w.asset("remote", owner: owner, checksum: "second")
        let after = try await scan(w) { edited(&$0, at: 2) }
        #expect(try await hashes(w, after) == Hashes(state: "pending", previous: sha1(expected)))
      }
    }
  }

  // Inherited hashes

  private func cloud(
    _ w: World, _ asset: String = "remote", id: String = "cloud", created: String? = noon, adjusted: Int64? = nil, latitude: Double? = nil
  ) async throws {
    try await w.upsert(.remoteAssetCloudId, w.id(asset), id, created.map(millis), adjusted, latitude, nil)
  }

  private func inherit(_ w: World) async throws -> Int { try await w.db.write { try $0.inheritChecksums() } }

  @Test func aPhotoOfANewPhoneTakesTheServersChecksumByItsICloudIdAndJoinsItsRow() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("remote", checksum: "same")
      try await cloud(w)
      let row = try await scan(w)
      try await w.db.write { try $0.setCloudId(row, "cloud") }
      #expect(try await w.timeline().count == 2)
      #expect(try await inherit(w) == 1)
      #expect(try await hashes(w, row) == Hashes(state: "hashed", checksum: sha1("same"), inherited: true))
      #expect(try await w.timeline() == ["remote"])
      #expect(try await w.snapshot().tile(0) == [.onServer, .onDevice])
      #expect(try await inherit(w) == 0)
    }
  }

  @Test func onlyTheSameEditInstantAndPlaceOfTheSameICloudPhotoMatches() async throws {
    try await world { w in
      try await w.asset("remote", checksum: "same")
      let row = try await scan(w) {
        edited(&$0, at: 7_000)
        $0.latitude = 1.5
      }
      #expect(try await inherit(w) == 0)
      try await w.db.write { try $0.setCloudId(row, "cloud") }
      for wrong in [
        { try await cloud(w, id: "other", adjusted: 7_000, latitude: 1.5) }, { try await cloud(w, adjusted: 8_000, latitude: 1.5) },
        { try await cloud(w, adjusted: nil, latitude: 1.5) }, { try await cloud(w, adjusted: 7_000) },
        { try await cloud(w, adjusted: 7_000, latitude: 1.6) }, { try await cloud(w, created: nil, adjusted: 7_000, latitude: 1.5) },
        { try await cloud(w, created: "2024-01-01T12:00:01Z", adjusted: 7_000, latitude: 1.5) },
        { try await cloud(w, "not synced", adjusted: 7_000, latitude: 1.5) },
      ] as [() async throws -> Void] {
        try await wrong()
        #expect(try await inherit(w) == 0)
      }
      // The app has always sent whole seconds.
      try await cloud(w, created: "2024-01-01T12:00:00.900Z", adjusted: 7_400, latitude: 1.5)
      #expect(try await inherit(w) == 1)
    }
  }

  @Test func aHashReadFromTheBytesIsNotReplacedAndReadingThemEndsTheInheritance() async throws {
    try await world { w in
      try await w.asset("remote", checksum: "same")
      try await cloud(w)
      let row = try await scan(w)
      try await w.db.write { try $0.setCloudId(row, "cloud") }
      try await hash(w, row, "own")
      #expect(try await inherit(w) == 0)
      try await w.photo("second", checksum: .some(nil))
      let second = try await w.long("SELECT row_key FROM device_asset WHERE id = 'second'")
      try await w.db.write { try $0.setCloudId(second, "cloud") }
      #expect(try await inherit(w) == 1)
      let version = w.db.version
      let asset = w.photoRow("second")
      _ = try await w.db.write { try $0.setChecksum(second, asset.version, sha1: sha1("same"), paired: sha1("video")) }
      #expect(try await hashes(w, second) == Hashes(state: "hashed", checksum: sha1("same"), paired: sha1("video")))
      // No photo changed, so no timeline is read again.
      #expect(w.db.changes(since: version).retiled == [])
    }
  }

  @Test func anInheritedHashThatWasWrongIsThePreviousOne() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("remote", checksum: "same")
      try await cloud(w)
      let row = try await scan(w)
      try await w.db.write { try $0.setCloudId(row, "cloud") }
      _ = try await inherit(w)
      try await hash(w, row, "other")
      #expect(try await hashes(w, row) == Hashes(state: "hashed", checksum: sha1("other"), previous: sha1("same")))
      #expect(try await w.timeline().sorted() == ["photo", "remote"])
    }
  }

  @Test func anInheritedHashForgetsAFailure() async throws {
    try await world { w in
      try await w.asset("remote", checksum: "same")
      try await cloud(w)
      let row = try await scan(w)
      try await w.db.write {
        try $0.setCloudId(row, "cloud")
        try $0.execute("UPDATE device_asset SET state = 'unreadable'")
        try $0.execute("INSERT INTO device_hash_failure VALUES (?1, 'stalled', 5, 0)", row)
      }
      #expect(try await inherit(w) == 1)
      #expect(try await w.long("SELECT count(*) FROM device_hash_failure") == 0)
    }
  }

  // Albums

  @Test func membershipIsManyToManyAndWritesOnlyWhatChanged() async throws {
    try await world { w in
      for name in ["a", "b", "c"] { try await w.album(name) }
      let keys = try await w.db.read { try $0.query("SELECT album_key FROM device_album ORDER BY id") { $0.long(0) } }
      let row = try await w.photo("photo", in: "a", "b")
      func albums() async throws -> [String] {
        try await w.texts("SELECT a.id FROM device_album_asset m JOIN device_album a USING (album_key) WHERE m.row_key = ?1 ORDER BY a.id", row)
      }
      #expect(try await albums() == ["a", "b"])
      let before = try await w.db.write { $0.sql.totalChanges }
      try await w.db.write { try $0.setAlbums(of: row, to: [keys[1], keys[2]]) }
      #expect(try await albums() == ["b", "c"])
      #expect(try await w.db.write { $0.sql.totalChanges } == before + 2)
      let other = try await w.photo("other")
      try await w.db.write { try $0.setPhotos(ofAlbum: keys[1], to: [other]) }
      #expect(try await albums() == ["c"])
      #expect(try await w.texts("SELECT d.id FROM device_album_asset m JOIN device_asset d USING (row_key) WHERE m.album_key = ?1", keys[1]) == ["other"])
      // An album that goes takes no photo along, a photo that goes leaves every album.
      try await w.db.write { try $0.deleteDeviceAlbum(id: "c") }
      #expect(try await albums() == [])
      #expect(try await w.long("SELECT count(*) FROM device_asset") == 2)
      try await w.db.write { try $0.deleteDeviceAsset(other) }
      #expect(try await w.long("SELECT count(*) FROM device_album_asset") == 0)
    }
  }

  @Test func anAlbumOrAChoiceThatDidNotChangeIsNotWritten() async throws {
    try await world { w in
      try await w.album("a", .selected)
      let version = w.db.version
      try await w.album("a", .selected)
      #expect(w.db.version == version)
      let key = try await w.long("SELECT album_key FROM device_album")
      try await w.db.write { _ = try $0.putDeviceAlbum(id: "a", name: "renamed", kind: .user, updatedAt: 3) }
      #expect(try await w.long("SELECT album_key FROM device_album WHERE name = 'renamed' AND updated_at = 3") == key)
    }
  }

  // Rows that cannot be reached

  @Test func aRowThatIsSeenAgainIsAvailableWithTheHashItHad() async throws {
    try await world { w in
      let row = try await scan(w)
      try await hash(w, row, "a")
      try await w.db.write { try $0.markUnavailable(row) }
      #expect(try await w.long("SELECT available FROM device_asset") == 0)
      #expect(try await scan(w) == row)
      #expect(try await w.long("SELECT available FROM device_asset") == 1)
      #expect(try await hashes(w, row) == Hashes(state: "hashed", checksum: sha1("a")))
    }
  }

  @Test func whatCannotBeCannotBeStored() async throws {
    try await world { w in
      let row = try await scan(w)
      for change in [
        "state = 'hashed'", "checksum = x'01'", "inherited = 1", "paired_checksum = x'01'", "available = 2",
        "state = 'hashed', checksum = x'01', inherited = 1, paired_checksum = x'02'",
      ] {
        await expectRefused { try await w.db.write { try $0.execute("UPDATE device_asset SET \(change) WHERE row_key = ?1", row) } }
      }
      await expectRefused { try await w.db.write { try $0.execute("INSERT INTO device_album_asset VALUES (99, ?1)", row) } }
    }
  }

  @Test func theQueueOfPhotosToHashIsAnIndexTheNewestFirst() async throws {
    try await world { w in
      try await w.photo("older", at: "2024-01-01T12:00:00Z", checksum: .some(nil))
      try await w.photo("newer", at: "2024-01-01T12:00:01Z", checksum: .some(nil))
      try await w.photo("hashed")
      let sql = "SELECT id FROM device_asset WHERE state = 'pending' ORDER BY created_at DESC"
      #expect(try await w.texts(sql) == ["newer", "older"])
      let plan = try await w.db.read { try $0.query("EXPLAIN QUERY PLAN " + sql) { $0.text(3) } }
      #expect(plan == ["SEARCH device_asset USING INDEX device_asset_state (state=?)"])
    }
  }

  @Test func aFavoriteIsOnlyAnotherTileAnEditIsMore() async throws {
    try await world { w in
      let row = try await scan(w)
      var version = w.db.version
      _ = try await scan(w) { $0.isFavorite = true }
      #expect(w.db.changes(since: version).retiled == [row])
      version = w.db.version
      _ = try await scan(w) { edited(&$0) }
      #expect(w.db.changes(since: version).retiled == nil)
      version = w.db.version
      try await w.db.write {
        try $0.setInCloud(row, true)
        try $0.setCloudId(row, "x")
        try $0.rememberUploaded(row, sha1: sha1("a"))
      }
      #expect(w.db.changes(since: version).retiled == [])
    }
  }

  @Test func theChangeTokenIsKept() async throws {
    try await world { w in
      #expect(try await w.db.read { try $0.changeToken() } == nil)
      try await w.db.write { try $0.setChangeToken(Data([1, 2])) }
      #expect(try await w.db.read { try $0.changeToken() } == Data([1, 2]))
      try await w.db.write { try $0.setChangeToken(nil) }
      #expect(try await w.db.read { try $0.changeToken() } == nil)
    }
  }
}
