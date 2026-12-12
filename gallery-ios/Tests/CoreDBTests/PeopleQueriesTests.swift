import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// The viewer's own people as synced, the text of photos and what troubleshooting lists (22, 23).
struct PeopleQueriesTests {
  private func person(_ w: World, _ name: String, owner: String = "viewer", shown: String = "", hidden: Bool = false) async throws {
    try await w.upsert(.person, w.id(name), 1, 2, w.id(owner), shown, nil, false, hidden, nil, 640_656_000_000)
  }

  private func face(_ w: World, _ face: String, _ asset: String, _ person: String?, visible: Bool = true) async throws {
    try await w.upsert(.assetFace, w.id(face), w.id(asset), person.map { w.id($0) }, 10, 10, 0, 0, 1, 1, "machine-learning", visible, nil)
  }

  /// A person's page: the photos they are in, once each, in the timeline; not those of hidden faces, trashed or archived photos.
  @Test func aPersonsPhotosAreThoseOfTheirFaces() async throws {
    try await world { w in
      for a in ["a", "b", "c", "other"] { try await w.asset(a) }
      try await w.asset("gone", deleted: true)
      try await w.asset("archived", visibility: "archive")
      try await person(w, "ann")
      try await person(w, "bob")
      try await face(w, "f1", "a", "ann")
      try await face(w, "f2", "a", "ann")
      try await face(w, "f3", "b", "ann")
      try await face(w, "f4", "c", "ann", visible: false)
      try await face(w, "f5", "gone", "ann")
      try await face(w, "f6", "archived", "ann")
      try await face(w, "f7", "other", "bob")
      let photos = try await w.photos(PersonTimeline(person: w.id("ann")))
      #expect(photos.count == 2 && Set(photos) == ["a", "b"])
    }
  }

  /// `person.dart`: on enough photos or named; hidden ones, others' and faces of deleted or archived photos do not count.
  @Test func theViewersOwnAreThoseOnEnoughPhotosOrNamed() async throws {
    try await world { w in
      for a in ["a", "b", "c"] { try await w.asset(a) }
      try await w.asset("gone", deleted: true)
      try await w.asset("archived", visibility: "archive")
      try await person(w, "often")
      try await person(w, "named", shown: "Ann")
      try await person(w, "rare")
      try await person(w, "hidden", hidden: true)
      try await person(w, "bobs", owner: "bob")
      for (n, a) in ["a", "b", "c"].enumerated() {
        try await face(w, "o\(n)", a, "often")
        try await face(w, "h\(n)", a, "hidden")
        try await face(w, "x\(n)", a, "bobs")
      }
      try await face(w, "n0", "a", "named")
      try await face(w, "r0", "a", "rare")
      try await face(w, "r1", "gone", "rare")
      try await face(w, "r2", "archived", "rare")
      try await face(w, "r3", "b", "rare", visible: false)
      let db = DatabasePeople(w.db)
      let people = try await db.people(of: w.id("viewer"), minimumFaces: 2)
      #expect(Set(people.map(\.ref.id)) == [w.id("often"), w.id("named")])
      #expect(people.first { $0.ref.id == w.id("often") }?.photos == 3)
      #expect(people.allSatisfy { $0.ref.space == nil && $0.birthDate == BirthDay(year: 1990, month: 4, day: 21) })
      #expect(try await db.people(of: w.id("viewer"), minimumFaces: 1).count == 3)
    }
  }

  @Test func whoIsOnOneOfTheViewersPhotos() async throws {
    try await world { w in
      try await w.asset("a")
      try await person(w, "ann", shown: "Ann")
      try await person(w, "hidden", hidden: true)
      try await face(w, "f1", "a", "ann")
      try await face(w, "f2", "a", "ann")
      try await face(w, "f3", "a", "hidden")
      try await face(w, "f4", "a", nil)
      let on = try await DatabasePeople(w.db).people(on: w.id("a"))
      #expect(on.map(\.name) == ["Ann"], "once, and nobody hidden or unknown")
    }
  }

  /// The picture of a face is kept and asked for by its time: the same in every list, as the server writes it.
  @Test func theTimeOfAPersonIsWrittenAsTheServerWritesItInEveryList() async throws {
    try await world { w in
      try await w.asset("a")
      try await person(w, "ann", shown: "Ann")
      try await face(w, "f1", "a", "ann")
      let db = DatabasePeople(w.db)
      let lists = [try await db.people(of: w.id("viewer"), minimumFaces: 1), try await db.people(on: w.id("a"))]
      #expect(lists.map { $0.map(\.updatedAt) } == [["1970-01-01T00:00:00.002Z"], ["1970-01-01T00:00:00.002Z"]])
    }
  }

  @Test func theTextOfAPhotoIsWhatWasSyncedAndVisible() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.upsert(.assetOcr, w.id("t1"), w.id("a"), 0.1, 0.2, 0.3, 0.2, 0.3, 0.25, 0.1, 0.25, 0.9, 0.9, "Hello", true)
      try await w.upsert(.assetOcr, w.id("t2"), w.id("a"), 0.0, 0.0, 0.1, 0.0, 0.1, 0.1, 0.0, 0.1, 0.9, 0.9, "Gone", false)
      let text = try await DatabasePeople(w.db).text(in: w.id("a"))
      #expect(text.map(\.text) == ["Hello"])
      #expect(text.first?.corners.first == RecognizedText.Point(0.1, 0.2))
    }
  }

  /// The rating the file says comes with the facts; 0 was an older server's none.
  @Test func theRatingIsAFact() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await w.upsert(
        .remoteExif, w.id("a"), nil, nil, nil, nil, "", nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, 4, nil)
      try await w.upsert(
        .remoteExif, w.id("b"), nil, nil, nil, nil, "", nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, 0, nil)
      let library = DatabaseViewerLibrary(w.db)
      #expect(try await library.facts(RowKey(low: try await w.rowKey("a")))?.rating == 4)
      #expect(try await library.facts(RowKey(low: try await w.rowKey("b")))?.rating == nil)
    }
  }

  @Test func troubleshootingSaysWhatIsKnownOfBothCopies() async throws {
    try await world { w in
      try await w.asset("a", favorite: true)
      try await w.upsert(.remoteAssetCloudId, w.id("a"), "CLOUD:1", nil, 1_700_000_000_000, 1.5, 2.5)
      let ref = try #require(AssetRef(row: RowKey(low: 1), remote: w.id("a"), device: DeviceKey("nowhere")))
      let f = try await DatabasePeople(w.db).facts(ref)
      #expect(f.remoteId == w.id("a").description && f.ownerId == w.id("viewer").description && f.isFavorite == true)
      #expect(f.cloudId == "CLOUD:1" && f.adjustmentTime?.hasPrefix("2023-11-14T22:13:20") == true)
      #expect(f.deviceId == "nowhere" && f.albums.isEmpty)
      #expect(f.checksum != nil && f.name == "a.jpg")
    }
  }
}
