import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// A space's people built here from what the space people streams synced, by the rules of `getPersonsBySpaceId` and
/// `getSpacePeople` (specs/2026-12-04-space-people-sync-design.md, "What the app does"). Android's
/// `DatabaseSpacePeopleTest`, case for case, and the removals and the sweep.
struct SpacePeopleQueriesTests {
  private final class Faces: @unchecked Sendable { var next = 0 }

  private struct Given {
    let w: World
    private let faces = Faces()

    var read: DatabasePeople { DatabasePeople(w.db) }

    func people(_ space: String = "Family", minimum: Int = 3) async throws -> [Person] {
      try #require(try await read.people(in: w.id(space), of: w.id(w.viewer), minimumFaces: minimum))
    }

    func names(_ space: String = "Family", minimum: Int = 3) async throws -> Set<String> {
      Set(try await people(space, minimum: minimum).map(\.name))
    }

    /// A space whose people the last stream brought in full.
    func space(_ name: String = "Family", pets: Bool = true) async throws {
      try await w.db.write { try $0.execute("UPDATE sync_state SET space_people = 1") }
      try await w.upsert(.sharedSpace, w.id(name), name, nil, nil, w.id("owner"), nil, nil, true, pets, nil, 0, 0)
    }

    /// Somebody of `space`, on `photos` of its photos, which are put into it straight.
    func someone(
      _ name: String, title: String? = nil, space: String = "Family", photos: Int = 0, count: Int? = nil, hidden: Bool = false,
      type: String = "person", identity: String? = nil, birth: Int64? = nil
    ) async throws {
      try await w.upsert(
        .sharedSpacePerson, w.id(name), w.id(space), title ?? name, birth, hidden, type, identity.map { w.id($0) }, nil,
        count ?? photos, count ?? photos, 0, 9
      )
      for i in 0..<photos {
        try await w.asset("\(name) \(i)", owner: "owner")
        try await w.inSpace(space, "\(name) \(i)")
        try await on(name, "\(name) \(i)", space: space)
      }
    }

    /// A face of `person` on `asset`, linked in `space`.
    @discardableResult
    func on(_ person: String, _ asset: String, space: String = "Family", visible: Bool = true, deleted: Bool = false) async throws -> RemoteId {
      let face = w.id("space face \(faces.next)")
      faces.next += 1
      try await w.upsert(.assetFace, face, w.id(asset), nil, 100, 100, 1, 1, 2, 2, "machine-learning", visible, deleted ? Int64(1) : nil)
      try await w.upsert(.sharedSpacePersonFace, w.id(person), face, w.id(space))
      return face
    }

    func alias(_ person: String, _ alias: String) async throws {
      try await w.upsert(.sharedSpacePersonAlias, w.id(person), w.id(w.viewer), alias)
    }
  }

  private func given(_ body: (Given) async throws -> Void) async throws { try await world { try await body(Given(w: $0)) } }

  @Test func somebodyOfTheSpaceOnOneOfItsPhotosIsListedAsTheServerListsThemAndNobodyOfAnotherSpace() async throws {
    try await given { g in
      try await g.space()
      try await g.space("Work")
      try await g.someone("Ann", photos: 1, count: 7, birth: 86_400_000 * 365)
      try await g.someone("Bob", space: "Work", photos: 1)
      let ann = try #require(try await g.people().first)
      #expect(try await g.people().count == 1)
      #expect(ann.ref == PersonRef(g.w.id("Ann"), space: g.w.id("Family")))
      #expect(ann.photos == 7, "the server's stored count, not one made here")
      #expect(ann.birthDate == BirthDay(year: 1971, month: 1, day: 1))
      #expect(ann.updatedAt == "1970-01-01T00:00:00.009Z", "as the server writes it, so the picture of the face is the same")
      #expect(!ann.isPet && !ann.isFavorite)
      #expect(try await g.names("Work") == ["Bob"])
    }
  }

  @Test func onlyAFaceThatIsShownOnAPhotoOfTheTimelineOrTheArchiveThatIsNotInTheTrashCounts() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Ann")
      for visibility in ["timeline", "archive", "hidden", "locked"] {
        try await g.w.asset(visibility, owner: "owner", visibility: visibility)
        try await g.w.inSpace("Family", visibility)
        try await g.someone(visibility)
        try await g.on(visibility, visibility)
      }
      try await g.w.asset("trashed", owner: "owner", deleted: true)
      try await g.w.inSpace("Family", "trashed")
      try await g.on("Ann", "trashed")
      try await g.w.asset("unseen", owner: "owner")
      try await g.w.inSpace("Family", "unseen")
      try await g.on("Ann", "unseen", visible: false)
      try await g.on("Ann", "unseen", deleted: true)
      #expect(try await g.names() == ["timeline", "archive"])
      try await g.on("Ann", "timeline")
      #expect(try await g.names() == ["timeline", "archive", "Ann"])
    }
  }

  @Test func aPhotoIsInTheSpaceByAnyOfItsThreeWaysAsItsTimelineHasThemAndByNoOther() async throws {
    try await given { g in
      try await g.space()
      try await g.w.member("Family")
      let ways = ["straight", "library", "album", "album not shown", "elsewhere"]
      for way in ways { try await g.someone(way) }
      try await g.w.asset("straight", owner: "owner")
      try await g.w.inSpace("Family", "straight")
      try await g.w.asset("library", owner: "owner", library: "books")
      try await g.w.linkLibrary("Family", "books")
      try await g.w.asset("album", owner: "owner")
      try await g.w.linkAlbum("Family", "trip")
      try await g.w.inAlbum("trip", "album")
      try await g.w.asset("album not shown", owner: "owner")
      try await g.w.linkAlbum("Family", "hidden trip", shown: false)
      try await g.w.inAlbum("hidden trip", "album not shown")
      try await g.w.asset("elsewhere", owner: "owner")
      for way in ways { try await g.on(way, way) }
      #expect(try await g.names() == ["straight", "library", "album"])
      // The same as the space's timeline.
      let timeline = try await g.w.photos(SpaceTimeline(space: g.w.id("Family")))
      #expect(Set(timeline) == ["straight", "library", "album"])
    }
  }

  @Test func thoseWithASharedNameAndThoseOnEnoughPhotosAreListedNobodyHiddenAndANicknameIsNoName() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Named", photos: 1)
      try await g.someone("few", title: "", photos: 1, count: 2)
      try await g.someone("enough", title: "", photos: 1, count: 3)
      try await g.someone("Hidden", photos: 1, hidden: true)
      try await g.someone("nicknamed", title: "", photos: 1, count: 1)
      try await g.alias("nicknamed", "Nick")
      #expect(try await g.people().map(\.name).sorted() == ["", "Named"])
      #expect(try await g.people(minimum: 2).map(\.name).sorted() == ["", "", "Named"], "as the preference says")
    }
  }

  @Test func theViewersNicknameIsTheNameTheySeeAndNobodyElses() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Ann", photos: 1)
      try await g.someone("Bob", photos: 1)
      try await g.alias("Ann", "Mum")
      try await g.w.upsert(.sharedSpacePersonAlias, g.w.id("Bob"), g.w.id("somebody else"), "Dad")
      try await g.someone("Cleo", photos: 1)
      try await g.alias("Cleo", "  ")
      #expect(try await g.names() == ["Mum", "Bob", "Cleo"], "a blank one is none")
    }
  }

  @Test func petsOnlyWhereTheSpaceHasThem() async throws {
    try await given { g in
      try await g.space(pets: false)
      try await g.someone("Ann", photos: 1)
      try await g.someone("Rex", photos: 1, type: "pet")
      #expect(try await g.names() == ["Ann"])
      try await g.space(pets: true)
      #expect(try await g.names() == ["Ann", "Rex"])
      #expect(try await g.people().first { $0.name == "Rex" }?.isPet == true)
      #expect(try await g.people().first { $0.name == "Ann" }?.isPet == false)
    }
  }

  @Test func aFavoriteIsTheViewersOwnPersonsLinkedToTheSameIdentityOrElseTheirFavoriteOfTheIdentity() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("by own person", photos: 1, identity: "one")
      try await g.someone("own person not a favorite", photos: 1, identity: "two")
      try await g.someone("by identity", photos: 1, identity: "three")
      try await g.someone("nobody's", photos: 1, identity: "four")
      try await g.someone("another's own person", photos: 1, identity: "five")
      try await g.someone("no identity", photos: 1)
      let w = g.w
      try await w.upsert(.person, w.id("mine"), 0, 0, w.id(w.viewer), "Mine", nil, true, false, nil, nil)
      try await w.upsert(.person, w.id("mine too"), 0, 0, w.id(w.viewer), "Mine too", nil, false, false, nil, nil)
      try await w.upsert(.person, w.id("theirs"), 0, 0, w.id("partner"), "Theirs", nil, true, false, nil, nil)
      try await w.upsert(.personIdentity, w.id("mine"), w.id("one"))
      try await w.upsert(.personIdentity, w.id("mine too"), w.id("two"))
      try await w.upsert(.personIdentity, w.id("theirs"), w.id("five"))
      // The own person wins: the two never both say something about one identity, but if they did.
      try await w.upsert(.faceIdentityFavorite, w.id("two"))
      try await w.upsert(.faceIdentityFavorite, w.id("three"))
      #expect(Set(try await g.people().filter(\.isFavorite).map(\.name)) == ["by own person", "by identity"])
    }
  }

  @Test func favoritesComeFirstThenNamesThenTheUnnamedByTheirCountThenById() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("zed", title: "Zed", photos: 1, identity: "z")
      try await g.someone("bea", title: "  Bea", photos: 1)
      try await g.someone("al", title: "Al", photos: 1)
      try await g.someone("few", title: "", photos: 1, count: 4)
      try await g.someone("many", title: "", photos: 1, count: 9)
      try await g.w.upsert(.faceIdentityFavorite, g.w.id("z"))
      #expect(try await g.people().map(\.ref.id) == ["zed", "al", "bea", "many", "few"].map { g.w.id($0) })
    }
  }

  @Test func nothingForAnAccountTheDatabaseDoesNotHold() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Ann", photos: 1)
      #expect(try await g.read.people(in: g.w.id("Family"), of: g.w.id("somebody else"), minimumFaces: 3) == nil)
    }
  }

  @Test func nothingIsBuiltHereUntilAStreamBroughtThePeopleOfSpacesInFullAndNotAfterOneThatDidNot() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Ann", photos: 1)
      let w = g.w
      func listed() async throws -> [String]? {
        try await g.read.people(in: w.id("Family"), of: w.id(w.viewer), minimumFaces: 3)?.map(\.name)
      }
      try await w.db.write { try $0.execute("UPDATE sync_state SET space_people = 0") }
      #expect(try await listed() == nil, "an older server, or none synced yet")
      try await w.db.write { try $0.completeSync(w.session, now: 1, spacePeople: true) }
      #expect(try await listed() == ["Ann"])
      try await w.db.write { try $0.completeSync(w.session, now: 2) }
      #expect(try await listed() == nil, "a server that stopped declaring them, or a line held back")
      try await w.db.write { try $0.completeSync(w.session, now: 3, spacePeople: true) }
      try await w.db.write { try $0.wipeRemote() }
      #expect(try await listed() == nil)
      try await w.db.write { try $0.startSession(w.session) }
      #expect(try await listed() == nil, "signed in again, nothing is built before a stream brings them")
    }
  }

  /// The server rewrites a link in place, and sends a delete of the old one and the new one.
  @Test func aFaceMovedToAnotherPersonCountsForThemAlone() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Ann", title: "", count: 9)
      try await g.someone("Bob", title: "", count: 9)
      try await g.w.asset("photo", owner: "owner")
      try await g.w.inSpace("Family", "photo")
      let face = try await g.on("Ann", "photo")
      #expect(try await g.people().map(\.ref.id) == [g.w.id("Ann")])
      try await g.w.db.write { [w = g.w] in try $0.delete(.sharedSpacePersonFace, w.id("Ann"), face) }
      try await g.w.upsert(.sharedSpacePersonFace, g.w.id("Bob"), face, g.w.id("Family"))
      #expect(try await g.people().map(\.ref.id) == [g.w.id("Bob")])
    }
  }

  /// Identities merge by a rewrite of their key in place: a delete of the old row, and the new one.
  @Test func aMergeOfIdentitiesCarriesTheFavoriteToTheIdentityThatStays() async throws {
    try await given { g in
      try await g.space()
      try await g.someone("Ann", photos: 1, identity: "kept")
      try await g.w.upsert(.faceIdentityFavorite, g.w.id("merged"))
      #expect(try await !(g.people().first?.isFavorite ?? true))
      try await g.w.db.write { [w = g.w] in try $0.delete(.faceIdentityFavorite, w.id("merged")) }
      try await g.w.upsert(.faceIdentityFavorite, g.w.id("kept"))
      #expect(try await g.people().first?.isFavorite == true)
      // The same for the viewer's own person, whose link moves.
      try await g.w.upsert(.person, g.w.id("mine"), 0, 0, g.w.id(g.w.viewer), "Mine", nil, false, false, nil, nil)
      try await g.w.upsert(.personIdentity, g.w.id("mine"), g.w.id("merged"))
      #expect(try await g.people().first?.isFavorite == true)
      try await g.w.db.write { [w = g.w] in try $0.delete(.personIdentity, w.id("mine"), w.id("merged")) }
      try await g.w.upsert(.personIdentity, g.w.id("mine"), g.w.id("kept"))
      #expect(try await g.people().first?.isFavorite == false, "the own person, not a favorite, wins")
    }
  }

  @Test func aPersonThatGoesTakesTheirLinksAndTheViewersNicknameAndASpaceThatGoesTakesItsPeople() async throws {
    try await given { g in
      let w = g.w
      try await g.space()
      try await g.someone("Ann", photos: 1)
      try await g.someone("Bob", photos: 1)
      try await g.alias("Ann", "Mum")
      try await w.db.write { try $0.deleteSpacePerson(w.id("Ann")) }
      #expect(try await w.long("SELECT count(*) FROM shared_space_person_face WHERE person_id = ?1", w.id("Ann")) == 0)
      #expect(try await w.count(.sharedSpacePersonAlias) == 0)
      #expect(try await g.names() == ["Bob"])
      try await g.alias("Bob", "B")
      try await w.db.write { try $0.deleteSpace(w.id("Family")) }
      for table in [RemoteTable.sharedSpacePerson, .sharedSpacePersonFace, .sharedSpacePersonAlias] {
        #expect(try await w.count(table) == 0, "\(table)")
      }
      #expect(try await w.count(.assetFace) == 2, "the faces stay, as AssetFacesV3 may hold them too")
    }
  }

  /// A resync sweeps what it did not bring from the new tables too. A face both streams hold is one row, and either one
  /// bringing it again keeps it; one of them held back keeps it as well.
  @Test func theResetSweepCoversThePeopleOfSpacesAndKeepsAFaceEitherStreamStillHolds() async throws {
    try await given { g in
      let w = g.w
      try await g.space()
      try await g.someone("Ann", photos: 2)
      try await g.alias("Ann", "Mum")
      try await w.upsert(.faceIdentityFavorite, w.id("one"))
      try await w.upsert(.personIdentity, w.id("mine"), w.id("one"))
      let faces = try await w.db.read { try $0.query("SELECT id FROM asset_face ORDER BY id") { $0.id(0) } }
      try await w.db.write { try $0.beginReset() }
      // The viewer's own stream brings one of the faces again, the space stream nothing.
      try await w.upsert(.assetFace, faces[0], w.id("Ann 0"), w.id("own person"), 100, 100, 1, 1, 2, 2, "machine-learning", true, nil)
      try await w.completeSync()
      #expect(try await w.db.read { try $0.query("SELECT id FROM asset_face") { $0.id(0) } } == [faces[0]])
      for table in [RemoteTable.sharedSpacePerson, .sharedSpacePersonFace, .sharedSpacePersonAlias, .faceIdentityFavorite, .personIdentity] {
        #expect(try await w.count(table) == 0, "\(table)")
      }
      // Held back, the face of either stream stays.
      try await w.db.write { try $0.beginReset() }
      try await w.completeSync(held: HeldBack(keep: [.assetFace]))
      #expect(try await w.count(.assetFace) == 1)
    }
  }

  // MARK: On a photo of the viewer's own (#1444)

  /// The viewer's own person of `identity`, on their photo "mine".
  private func own(_ g: Given, _ name: String, title: String = "", identity: String?, birth: Int64? = nil) async throws {
    let person = g.w.id("own \(name)")
    try await g.w.asset("mine")
    try await g.w.upsert(.person, person, 0, 7, g.w.id(g.w.viewer), title, nil, false, false, nil, birth)
    if let identity { try await g.w.upsert(.personIdentity, person, g.w.id(identity)) }
    try await g.w.upsert(
      .assetFace, g.w.id("own face of \(name)"), g.w.id("mine"), person, 100, 100, 1, 1, 2, 2, "machine-learning", true, nil)
  }

  private func onMine(_ g: Given) async throws -> [Person] { try await g.read.people(on: g.w.id("mine")) }

  @Test func onTheViewersOwnPhotoAPersonWithoutANameIsNamedAsInASpaceAndStaysTheViewersOwn() async throws {
    try await given { g in
      try await g.space()
      try await g.w.member("Family")
      try await g.someone("Ann", photos: 1, identity: "Ann", birth: 86_400_000 * 365)
      try await own(g, "Ann", identity: "Ann")
      let on = try await onMine(g)
      let ann = try #require(on.first)
      #expect(on.count == 1 && ann.name == "Ann")
      #expect(ann.birthDate == BirthDay(year: 1971, month: 1, day: 1))
      #expect(ann.ref == PersonRef(g.w.id("own Ann")), "a tap and an edit are of the viewer's own")
      #expect(ann.updatedAt == "1970-01-01T00:00:00.007Z", "the face is asked for by the time of the viewer's own")
    }
  }

  @Test func theViewersOwnNameAndBirthdayComeFirstEachForItselfThenTheirAliasThenTheSpacesName() async throws {
    try await given { g in
      for space in ["Family", "Work"] {
        try await g.space(space)
        try await g.w.member(space)
      }
      try await g.someone("Ann", photos: 1, identity: "Ann", birth: 86_400_000 * 365)
      try await own(g, "Ann", title: "Anna", identity: "Ann")
      var on = try await onMine(g)
      #expect(on.map(\.name) == ["Anna"] && on.map(\.birthDate) == [BirthDay(year: 1971, month: 1, day: 1)])
      try await own(g, "Ann", identity: "Ann", birth: 0)
      on = try await onMine(g)
      #expect(on.map(\.name) == ["Ann"] && on.map(\.birthDate) == [BirthDay(year: 1970, month: 1, day: 1)])
      try await g.someone("Ann at work", title: "Aaron", space: "Work", photos: 1, identity: "Ann")
      #expect(try await onMine(g).map(\.name) == ["Aaron"], "of two spaces the first by name")
      try await g.alias("Ann", "Mum")
      #expect(try await onMine(g).map(\.name) == ["Mum"])
    }
  }

  @Test func nobodyIsNamedByASpaceNotOnTheTimelineOrNotTheViewersByAHiddenPersonOrByOneWithoutAFace() async throws {
    try await given { g in
      for space in ["Family", "Off", "Theirs"] { try await g.space(space) }
      try await g.w.member("Family")
      try await g.w.member("Off", shown: false)
      try await g.w.member("Theirs", user: "owner")
      try await g.someone("off", space: "Off", photos: 1, identity: "off")
      try await g.someone("theirs", space: "Theirs", photos: 1, identity: "theirs")
      try await g.someone("hidden", photos: 1, hidden: true, identity: "hidden")
      try await g.someone("faceless", identity: "faceless")
      try await g.someone("no identity", photos: 1)
      for name in ["off", "theirs", "hidden", "faceless"] { try await own(g, name, identity: name) }
      try await own(g, "no identity", identity: nil)
      #expect(try await onMine(g).map(\.name) == ["", "", "", "", ""])
    }
  }

  @Test func peopleOnAPhotoAreInTheOrderOfTheNamesTheyShow() async throws {
    try await given { g in
      try await g.space()
      try await g.w.member("Family")
      try await g.someone("Ben", photos: 1, identity: "Ben")
      try await own(g, "nobody", identity: nil)
      try await own(g, "Ben", identity: "Ben")
      try await own(g, "Cleo", title: "Cleo", identity: nil)
      try await own(g, "Ann", title: "Ann", identity: nil)
      #expect(try await onMine(g).map(\.name) == ["Ann", "Ben", "Cleo", ""])
    }
  }
}
