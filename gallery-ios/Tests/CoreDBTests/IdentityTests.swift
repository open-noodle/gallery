import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// RowKey: what a selection, a scroll anchor or an open viewer holds on to (AssetRef).
struct IdentityTests {
  private func key(_ w: World, _ name: String) async throws -> Int64? {
    let snapshot = try await w.snapshot()
    return try await w.names(snapshot).firstIndex(of: name).map { snapshot.keysLow[$0] }
  }

  private func distinct(_ w: World, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    let keys = try await w.snapshot().keysLow
    #expect(Set(keys).count == keys.count, sourceLocation: sourceLocation)
  }

  @Test func anUploadedPhotoKeepsTheKeyAndThePlaceItHadOnTheDevice() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.photo("newer", at: "2024-01-01T12:00:02Z")
      try await w.photo("photo", at: "2024-01-01T12:00:01Z")
      try await w.photo("older", at: "2024-01-01T12:00:00Z")
      let before = try await w.snapshot().keysLow
      try await w.asset("photo on the server", at: "2024-01-01T12:00:01Z", checksum: "bytes of photo")
      #expect(try await w.timeline() == ["newer", "photo on the server", "older"])
      #expect(try await w.snapshot().keysLow == before)
    }
  }

  @Test func andAmongPhotosOfTheSameMillisecond() async throws {
    try await world { w in
      try await w.selectRecents()
      for name in ["first", "photo", "last"] { try await w.photo(name) }
      let before = try await w.snapshot().keysLow
      try await w.asset("photo on the server", checksum: "bytes of photo")
      #expect(try await w.timeline() == ["last", "photo on the server", "first"])
      #expect(try await w.snapshot().keysLow == before)
    }
  }

  @Test func andKeepsItWhenItIsSyncedAgainFavoritedOrTrashedAndBack() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.photo("photo")
      let before = try await key(w, "photo")
      try await w.asset("remote", checksum: "bytes of photo")
      try await w.asset("remote", checksum: "bytes of photo", favorite: true)
      try await w.asset("remote", checksum: "bytes of photo", deleted: true)
      try await w.asset("remote", checksum: "bytes of photo")
      #expect(try await key(w, "remote") == before)
    }
  }

  @Test func aPhotoDeletedOnTheServerIsItsDevicePhotoAgain() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.photo("photo")
      let before = try #require(try await key(w, "photo"))
      try await w.asset("remote", checksum: "bytes of photo")
      try await w.deleteAsset("remote")
      #expect(try await key(w, "photo") == before)
    }
  }

  @Test func aPhotoThatTurnsOutToBeOneTheServerAlreadyShowsJoinsThatRow() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.asset("remote", checksum: "same")
      let before = try await key(w, "remote")
      let row = try await w.photo("device", checksum: .some(nil))
      try await w.setChecksum("device", "same")
      #expect(try await w.timeline() == ["remote"])
      #expect(try await key(w, "remote") == before)
      #expect(before != row)
    }
  }

  @Test func aPartnersIdenticalPhotoIsAnotherPhoto() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.partner("partner")
      try await w.photo("photo")
      let before = try await key(w, "photo")
      try await w.asset("partner's", owner: "partner", checksum: "bytes of photo")
      #expect(try await key(w, "partner's") != before)
      try await w.asset("mine", checksum: "bytes of photo")
      #expect(try await key(w, "mine") == before)
      try await distinct(w)
    }
  }

  @Test func onlyOneOfTwoServerCopiesContinuesADevicePhoto() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.photo("photo")
      try await w.asset("uploaded", checksum: "bytes of photo")
      try await w.asset("in a library", checksum: "bytes of photo", library: "library")
      #expect(try await w.timeline().count == 2)
      try await distinct(w)
    }
  }

  @Test func anEditedPhotoIsANewOneBesideTheOneItWas() async throws {
    try await world { w in
      try await w.selectRecents()
      try await w.album("Trip")
      try await w.photo("photo", in: "Trip")
      let before = try await key(w, "photo")
      try await w.asset("remote", checksum: "bytes of photo")
      let edit = w.photoRow("photo", adjusted: "2024-02-01T00:00:00Z")
      let edited = try await w.db.write { try $0.putDeviceAsset(edit, zone: w.zone) }
      #expect(try await w.timeline().sorted() == ["photo", "remote"])
      try await distinct(w)
      #expect(try await w.rowKey("remote") == before)
      #expect(edited != before)
      // Its albums went with it.
      #expect(try await w.long("SELECT row_key FROM device_album_asset") == edited)
      _ = try await w.db.write { try $0.setChecksum(edited, edit.version, sha1: sha1("edited")) }
      #expect(try await w.timeline().sorted() == ["photo", "remote"])
      try await distinct(w)
    }
  }

  @Test func aPhotoFoundToHoldOtherBytesIsANewOneToo() async throws {
    try await world { w in
      try await w.selectRecents()
      let row = try await w.photo("photo")
      try await w.asset("remote", checksum: "bytes of photo")
      try await w.setChecksum("photo", "other bytes")
      #expect(try await w.snapshot().count == 2)
      try await distinct(w)
      #expect(try await w.rowKey("remote") == row)
    }
  }

  @Test func anEditBeforeTheUploadIsTheSamePhoto() async throws {
    try await world { w in
      try await w.selectRecents()
      let row = try await w.photo("photo")
      try await w.setChecksum("photo", "edited")
      #expect(try await w.snapshot().keysLow == [row])
    }
  }

  @Test func theSameBytesUnderANewIdAsAfterAServerRestoreKeepTheKey() async throws {
    try await world { w in
      try await w.asset("before", checksum: "same")
      let before = try await key(w, "before")
      try await w.asset("after", checksum: "same")
      #expect(try await w.timeline() == ["after"])
      #expect(try await key(w, "after") == before)
    }
  }

  @Test func keysAreNeverHandedOutTwice() async throws {
    try await world { w in
      try await w.asset("a")
      let before = try await key(w, "a")
      try await w.deleteAsset("a")
      try await w.asset("b")
      #expect(try await key(w, "b") != before)
    }
  }
}
