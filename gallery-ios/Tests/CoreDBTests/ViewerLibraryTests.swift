import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the viewer reads.
struct ViewerLibraryTests {
  private func library(_ w: World) -> DatabaseViewerLibrary { DatabaseViewerLibrary(w.db) }
  private func key(_ w: World, _ asset: String) async throws -> RowKey { RowKey(low: try await w.rowKey(asset)) }

  @Test func aRowSaysWhatTheStreamSaid() async throws {
    try await world { w in
      var sent = w.row("a", owner: "bob", local: "2024-01-01T14:00:00Z", visibility: "archive", stack: "s", favorite: true, edited: true)
      sent.livePhotoVideoId = w.id("video")
      sent.durationMs = 1500
      sent.width = 300
      sent.height = 200
      sent.thumbHash = Data([1, 2, 3])
      try await w.put(sent)
      let key = try await key(w, "a")
      let row = try #require(try await library(w).row(key))
      #expect(row.ref.remote == w.id("a") && row.ref.device == nil && row.ref.row == key)
      #expect(row.owner == w.id("bob") && row.name == "a.jpg" && row.visibility == .archive && row.stack == w.id("s"))
      #expect(row.isFavorite && row.isEdited && !row.isTrashed && !row.isVideo && !row.isAnimated && row.isMotion)
      #expect(row.motion == w.id("video") && row.durationMs == 1500 && row.ratio == 1.5 && row.thumbHash == Data([1, 2, 3]))
      #expect(row.createdAt == millis(noon) && row.localDateTime == millis("2024-01-01T14:00:00Z"))
    }
  }

  /// Of a selection: all at once, each as the viewer has it, and nothing for what is not there.
  @Test func theRowsOfASelectionAreTheViewersRows() async throws {
    try await world { w in
      try await w.asset("a", owner: "bob", visibility: "archive", deleted: true, stack: "s", favorite: true)
      let merged = try await w.photo("p", checksum: "x", style: .livePhoto)
      try await w.asset("b", checksum: "x")
      let device = try await w.photo("q")
      let library = library(w)
      let keys = [try await key(w, "a"), RowKey(low: merged), RowKey(low: device), RowKey(low: 999), RowKey(high: 1, low: merged)]
      let rows = try await library.rows(of: keys)
      #expect(Set(rows.map(\.ref.row)) == Set(keys.prefix(3)) && rows.count == 3)
      for row in rows { #expect(try await library.row(row.ref.row) == row) }
      let mine = ActionPhoto(try #require(rows.first { $0.ref.remote == w.id("a") }), viewer: w.id("viewer"))
      #expect(!mine.isOwned && mine.visibility == .archive && mine.isTrashed && mine.isFavorite && mine.stack == w.id("s").description)
      let bobs = ActionPhoto(try #require(rows.first { $0.ref.remote == w.id("a") }), viewer: w.id("bob"))
      #expect(bobs.isOwned)
      let alone = ActionPhoto(try #require(rows.first { $0.ref.remote == nil }), viewer: nil)
      #expect(!alone.isOwned && alone.stack == nil)
    }
  }

  @Test func whatMovesIsToldApart() async throws {
    try await world { w in
      try await w.asset("video", type: "video", duration: 9)
      try await w.asset("gif", duration: 9)
      try await w.asset("photo", deleted: true)
      let video = try #require(try await library(w).row(try await key(w, "video")))
      let gif = try #require(try await library(w).row(try await key(w, "gif")))
      let photo = try #require(try await library(w).row(try await key(w, "photo")))
      #expect(video.isVideo && !video.isAnimated && !video.isMotion)
      #expect(!gif.isVideo && gif.isAnimated && !gif.isMotion)
      #expect(!photo.isVideo && !photo.isAnimated && photo.isTrashed && !photo.isFavorite)
    }
  }

  @Test func anUploadedPhotoKeepsItsNumberAndItsDeviceCopy() async throws {
    try await world { w in
      let number = try await w.photo("p", checksum: "x", style: .livePhoto, inCloud: true)
      let before = try #require(try await library(w).row(RowKey(low: number)))
      #expect(before.ref.device == DeviceKey("p") && before.ref.remote == nil && before.owner == nil)
      #expect(before.isDeviceLive && before.isMotion && before.isInCloud && before.ratio == 4000.0 / 3000)
      try await w.asset("a", checksum: "x")
      let after = try #require(try await library(w).row(RowKey(low: number)))
      #expect(after.ref.isMerged && after.ref == before.ref && after.ref.remote == w.id("a") && after.isDeviceLive && after.isInCloud)
    }
  }

  @Test func aDevicePhotoThatCannotBeReadIsNoCopy() async throws {
    try await world { w in
      try await w.photo("p", checksum: "x")
      try await w.asset("a", checksum: "x")
      var gone = ScanEnd()
      gone.unavailable = [DeviceKey("p")]
      let end = gone
      try await DeviceStore(w.db).finish(end)
      #expect(try await library(w).row(try await key(w, "a"))?.ref.device == nil)
    }
  }

  @Test func factsAreTheFilesAndTheOwnerIsNamedWhenItIsSomebodyElse() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.asset("theirs", owner: "bob")
      try await w.upsert(.user, w.id("bob"), "Bob", "b@x", false, 0, "primary")
      try await w.upsert(.user, w.id("viewer"), "Me", "m@x", false, 0, "primary")
      try await w.upsert(.authUser, w.id("viewer"), "Me", "m@x", false, false, 0, "primary", 0, 0, nil)
      try await w.upsert(
        .remoteExif, w.id("theirs"), "Berlin", "BE", "Germany", 77, "words", 3000, 4000, "1/100", 2.8, 4_000_000, 35.5, 52.5, 13.4, 100,
        "Make", "Model", "Lens", "1", "Europe/Berlin", nil, nil)
      let facts = try #require(try await library(w).facts(try await key(w, "theirs")))
      var want = PhotoDetails()
      (want.takenAt, want.timeZone, want.description, want.city, want.state, want.country) = (77, "Europe/Berlin", "words", "Berlin", "BE", "Germany")
      (want.latitude, want.longitude, want.make, want.model, want.lens) = (52.5, 13.4, "Make", "Model", "Lens")
      (want.exposureTime, want.fNumber, want.focalLength, want.iso, want.fileSize, want.ownerName) = ("1/100", 2.8, 35.5, 100, 4_000_000, "Bob")
      #expect(facts == want)
      #expect(try await library(w).facts(try await key(w, "mine")) == PhotoDetails(), "no file was read yet, and it is the viewer's own")
      let photo = try await w.photo("p")
      #expect(try await library(w).facts(RowKey(low: photo)) == PhotoDetails())
      #expect(try await library(w).facts(RowKey(low: 999)) == nil)
    }
  }

  @Test func aStackStartsWithItsCoverAndHoldsOnlyWhatShows() async throws {
    try await world { w in
      try await w.asset("late", at: "2024-01-03T00:00:00Z", stack: "s")
      try await w.asset("cover", at: "2024-01-02T00:00:00Z", stack: "s")
      try await w.asset("early", at: "2024-01-01T00:00:00Z", visibility: "archive", stack: "s")
      try await w.asset("trashed", deleted: true, stack: "s")
      try await w.asset("locked", visibility: "locked", stack: "s")
      try await w.asset("other", stack: "t")
      try await w.stack("s", cover: "cover")
      #expect(try await library(w).stack(w.id("s")).map(\.name) == ["cover.jpg", "early.jpg", "late.jpg"])
      #expect(try await library(w).stack(w.id("s")).map(\.isStackTop) == [true, false, false])
      #expect(try await library(w).stack(w.id("nothing")).isEmpty)
    }
  }

  @Test func aSpaceIsFoundOnEveryPathTheViewerHas() async throws {
    try await world { w in
      for space in ["direct", "library", "album", "theirs"] { try await w.space(space) }
      for space in ["direct", "library", "album"] { try await w.member(space) }
      try await w.member("theirs", user: "bob")
      func found(_ asset: String) async throws -> String? {
        try await library(w).space(with: w.id(asset), for: w.id("viewer")).map(w.name)
      }
      try await w.asset("all", owner: "bob", library: "l")
      try await w.linkLibrary("library", "l")
      try await w.linkAlbum("album", "al")
      try await w.inAlbum("al", "all", "linked")
      try await w.asset("linked", owner: "bob")
      #expect(try await found("linked") == "album")
      #expect(try await found("all") == "library")
      try await w.inSpace("direct", "all")
      #expect(try await found("all") == "direct")
      try await w.asset("partner", owner: "bob")
      try await w.inSpace("theirs", "partner")
      #expect(try await found("partner") == nil, "a space the viewer is not in")
      try await w.asset("gone", owner: "bob", deleted: true)
      try await w.inSpace("direct", "gone")
      #expect(try await found("gone") == nil)
      try await w.linkAlbum("album", "al", shown: false)
      #expect(try await found("linked") == nil, "its timeline does not show the album")
    }
  }

  /// What the details say a photo appears in (owner's B12): every space of the viewer's that has it, by any path, hidden from
  /// the space's timeline or not, each once, by name.
  @Test func theSpacesAPhotoAppearsInAreAllOfTheViewersThatHaveIt() async throws {
    try await world { w in
      for space in ["Direct", "Library", "Album", "Hidden", "Theirs"] { try await w.space(space) }
      for space in ["Direct", "Library", "Album", "Hidden"] { try await w.member(space) }
      try await w.member("Theirs", user: "bob")
      try await w.asset("photo", owner: "bob", library: "l")
      try await w.inSpace("Direct", "photo")
      try await w.inSpace("Theirs", "photo")
      try await w.linkLibrary("Library", "l")
      try await w.linkAlbum("Album", "al")
      try await w.linkAlbum("Direct", "al")
      try await w.linkAlbum("Hidden", "hidden", shown: false)
      try await w.inAlbum("al", "photo")
      try await w.inAlbum("hidden", "photo")
      func found(_ asset: String) async throws -> [String] {
        try await library(w).spaces(with: w.id(asset), for: w.id("viewer")).map(\.name)
      }
      #expect(try await found("photo") == ["Album", "Direct", "Hidden", "Library"])
      #expect(try await library(w).spaces(with: w.id("photo"), for: w.id("viewer")).first?.id == w.id("Album"))
      try await w.asset("gone", owner: "bob", deleted: true)
      try await w.inSpace("Direct", "gone")
      #expect(try await found("gone").isEmpty)
      try await w.asset("alone", owner: "bob")
      #expect(try await found("alone").isEmpty)
    }
  }

  @Test func itIsToldAtOnceAndAfterEveryChangeAndThatItWent() async throws {
    try await world { w in
      try await w.asset("a")
      let key = try await key(w, "a")
      var rows = library(w).rows(key).makeAsyncIterator()
      #expect(try await rows.next()??.isFavorite == false)
      try await w.asset("a", favorite: true)
      #expect(try await rows.next()??.isFavorite == true)
      try await w.deleteAsset("a")
      let last = try await rows.next()
      #expect(last != nil && last! == nil)
    }
  }
}
