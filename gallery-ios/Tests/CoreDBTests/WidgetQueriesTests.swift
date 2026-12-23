import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the home-screen widgets are made of: the viewer's own still photos in their timeline, favorites, an album's photos.
struct WidgetQueriesTests {
  private func names(_ w: World, _ rows: [WidgetPhotoRow]) -> [String] { rows.compactMap { $0.facts.ref.remote.map(w.name) }.sorted() }

  @Test func onlyTheViewersOwnStillPhotosInTheirTimeline() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.asset("loved", favorite: true)
      for visibility in ["locked", "hidden", "archive"] { try await w.asset(visibility, visibility: visibility) }
      try await w.asset("trashed", deleted: true)
      try await w.asset("video", type: "video")
      try await w.partner("peer")
      try await w.asset("partners", owner: "peer")
      try await w.space("s")
      try await w.member("s")
      try await w.asset("spaces", owner: "other")
      try await w.inSpace("s", "spaces")
      let widgets = DatabaseWidgetPhotos(w.db)
      #expect(names(w, try await widgets.random(.all, owner: w.id("viewer"), count: 50)) == ["loved", "mine"])
      #expect(names(w, try await widgets.random(.favorites, owner: w.id("viewer"), count: 50)) == ["loved"])
      #expect(try await widgets.random(.all, owner: w.id("viewer"), count: 1).count == 1)
    }
  }

  @Test func anAlbumShowsArchivedAndSharedPhotosButNeverLockedOrHidden() async throws {
    try await world { w in
      try await w.asset("mine")
      try await w.asset("archived", visibility: "archive")
      try await w.asset("theirs", owner: "other")
      try await w.asset("locked", visibility: "locked")
      try await w.asset("hidden", visibility: "hidden")
      try await w.asset("trashed", deleted: true)
      try await w.asset("video", type: "video")
      try await w.asset("elsewhere")
      try await w.remoteAlbum("Trip", "mine", "archived", "theirs", "locked", "hidden", "trashed", "video")
      let widgets = DatabaseWidgetPhotos(w.db)
      #expect(names(w, try await widgets.random(.album(w.id("Trip")), owner: w.id("viewer"), count: 50)) == ["archived", "mine", "theirs"])
      #expect(try await widgets.albums().map(\.name) == ["Trip"])
    }
  }

  /// A recheck sees them as they are now; a locked photo is not even there.
  /// A mosaic's: an album's or a Space's newest by upload time (not by date taken), what may be shown of it, and the album's count
  /// as its page has it, videos and archived ones included.
  @Test func aMosaicHasTheNewestByUploadAndTheAlbumsCount() async throws {
    try await world { w in
      // Taken long ago, uploaded last: first.
      var late = w.row("late", at: "2020-01-01T12:00:00Z")
      late.uploadedAt = millis("2024-03-01T12:00:00Z")
      try await w.put(late)
      try await w.asset("early", at: "2024-01-01T12:00:00Z")
      try await w.asset("middle", at: "2024-02-01T12:00:00Z", visibility: "archive")
      try await w.asset("locked", at: "2024-02-02T12:00:00Z", visibility: "locked")
      try await w.asset("video", at: "2024-02-03T12:00:00Z", type: "video")
      try await w.asset("trashed", at: "2024-02-04T12:00:00Z", deleted: true)
      try await w.remoteAlbum("Trip", "late", "early", "middle", "locked", "video", "trashed")
      try await w.space("s")
      try await w.member("s")
      try await w.inSpace("s", "early", "late")
      let widgets = DatabaseWidgetPhotos(w.db), viewer = w.id("viewer")
      let album = try await widgets.newest(.album(w.id("Trip")), owner: viewer, count: 10)
      #expect(album.compactMap { $0.facts.ref.remote.map(w.name) } == ["late", "middle", "early"])
      #expect(try await widgets.newest(.album(w.id("Trip")), owner: viewer, count: 1).count == 1)
      #expect(try await widgets.newest(.space(w.id("s")), owner: viewer, count: 10).compactMap { $0.facts.ref.remote.map(w.name) } == ["late", "early"])
      #expect(try await widgets.albumCount(w.id("Trip")) == 4)
      // Not a member: nothing.
      #expect(try await widgets.newest(.space(w.id("s")), owner: w.id("other"), count: 10).isEmpty)
    }
  }

  @Test func aRecheckSaysWhatEachIsNow() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b", visibility: "hidden")
      try await w.asset("c", deleted: true)
      try await w.asset("d", visibility: "locked")
      try await w.remoteAlbum("Trip", "a")
      let widgets = DatabaseWidgetPhotos(w.db)
      let rows = try await widgets.rows(["a", "b", "c", "d", "gone"].map(w.id))
      #expect(names(w, rows) == ["a", "b", "c"])
      #expect(rows.map(\.visibility) == ["timeline", "hidden", "timeline"] && rows.map(\.isTrashed) == [false, false, true])
      #expect(names(w, try await widgets.rows(["a", "b"].map(w.id), album: w.id("Trip"))) == ["a"])
    }
  }

  /// A Space's photos are those still in it while the viewer is a member: left, nothing of it is.
  @Test func aSpacesPhotosAreThereWhileTheViewerIsInIt() async throws {
    try await world { w in
      try await w.space("Family")
      try await w.member("Family")
      try await w.asset("in", owner: "other")
      try await w.asset("archived", owner: "other", visibility: "archive")
      try await w.asset("out", owner: "other")
      try await w.inSpace("Family", "in", "archived")
      let widgets = DatabaseWidgetPhotos(w.db), ids = ["in", "archived", "out"].map(w.id)
      #expect(names(w, try await widgets.rows(ids, space: w.id("Family"), viewer: w.id("viewer"))) == ["archived", "in"])
      try await w.db.write { try $0.delete(.sharedSpaceMember, w.id("Family"), w.id("viewer")) }
      #expect(try await widgets.rows(ids, space: w.id("Family"), viewer: w.id("viewer")).isEmpty)
    }
  }

  /// Leaving a Space, and a change to its people, are changes the shelf follows at once.
  @Test func leavingASpaceOrItsPeopleChangingIsAChange() async throws {
    try await world { w in
      try await w.space("Family")
      try await w.member("Family")
      let widgets = DatabaseWidgetPhotos(w.db)
      let count = WidgetChanges()
      let watching = Task { for await _ in widgets.changes() { await count.add() } }
      func moves(_ what: String, _ change: () async throws -> Void) async throws {
        try await Task.sleep(for: .milliseconds(30))
        let before = await count.value
        try await change()
        for _ in 0..<400 where await count.value == before { try await Task.sleep(for: .milliseconds(5)) }
        #expect(await count.value > before, "\(what)")
      }
      try await moves("leaving") { try await w.db.write { try $0.delete(.sharedSpaceMember, w.id("Family"), w.id("viewer")) } }
      try await moves("its people") {
        try await w.upsert(.sharedSpacePerson, w.id("Anna"), w.id("Family"), "Anna", nil, false, "person", nil, nil, 1, 1, 0, 9)
      }
      try await moves("the Space gone") { try await w.db.write { try $0.delete(.sharedSpace, w.id("Family")) } }
      watching.cancel()
    }
  }

  // MARK: Spaces, people and Space people (Batch 1)

  /// A face of `person` on `asset`; with `space`, linked as somebody of that Space.
  private func face(_ w: World, _ person: String, _ asset: String, space: String? = nil, visible: Bool = true) async throws {
    let face = w.id("face \(person) \(asset)")
    try await w.upsert(.assetFace, face, w.id(asset), space == nil ? w.id(person) : nil, 100, 100, 1, 1, 2, 2, "machine-learning", visible, nil)
    if let space { try await w.upsert(.sharedSpacePersonFace, w.id(person), face, w.id(space)) }
  }

  /// A Space's photos are its page's: put in it, of an album it shows, of a library it holds; archived too, never locked.
  @Test func aSpacesPhotosComeInItsThreeWaysWhileTheViewerIsInIt() async throws {
    try await world { w in
      try await w.space("Family")
      try await w.member("Family")
      try await w.asset("put", owner: "other")
      try await w.asset("archived", owner: "other", visibility: "archive")
      try await w.asset("locked", owner: "other", visibility: "locked")
      try await w.asset("video", owner: "other", type: "video")
      try await w.asset("of album", owner: "other")
      try await w.asset("of hidden album", owner: "other")
      try await w.asset("of library", owner: "other", library: "lib")
      try await w.asset("elsewhere", owner: "other")
      try await w.inSpace("Family", "put", "archived", "locked", "video")
      try await w.linkAlbum("Family", "A")
      try await w.inAlbum("A", "of album")
      try await w.linkAlbum("Family", "B", shown: false)
      try await w.inAlbum("B", "of hidden album")
      try await w.linkLibrary("Family", "lib")
      let widgets = DatabaseWidgetPhotos(w.db), viewer = w.id("viewer")
      let all = ["archived", "of album", "of library", "put"]
      #expect(names(w, try await widgets.random(.space(w.id("Family")), owner: viewer, count: 50)) == all)
      let ids = (all + ["elsewhere", "of hidden album"]).map(w.id)
      #expect(names(w, try await widgets.rows(ids, space: w.id("Family"), viewer: viewer)) == all)
      try await w.db.write { try $0.delete(.sharedSpaceMember, w.id("Family"), viewer) }
      #expect(try await widgets.random(.space(w.id("Family")), owner: viewer, count: 50).isEmpty)
      #expect(try await widgets.rows(ids, space: w.id("Family"), viewer: viewer).isEmpty)
    }
  }

  /// A person's photos are those the People page shows of them: their faces on photos in the timeline, whoever's; never a hidden
  /// person's, and never another viewer's person.
  @Test func aPersonsPhotosAreTheirFacesInTheTimeline() async throws {
    try await world { w in
      try await w.upsert(.person, w.id("Mia"), 0, 0, w.id("viewer"), "Mia", nil, false, false, nil, nil)
      try await w.upsert(.person, w.id("Hidden"), 0, 0, w.id("viewer"), "Hidden", nil, false, true, nil, nil)
      try await w.upsert(.person, w.id("Theirs"), 0, 0, w.id("other"), "Theirs", nil, false, false, nil, nil)
      try await w.upsert(.person, w.id("Nameless"), 0, 0, w.id("viewer"), "", nil, false, false, nil, nil)
      for name in ["mia 1", "mia archived", "mia unseen", "hidden 1", "theirs 1", "nameless 1"] {
        try await w.asset(name, visibility: name == "mia archived" ? "archive" : "timeline")
      }
      try await face(w, "Mia", "mia 1")
      try await face(w, "Mia", "mia archived")
      try await face(w, "Mia", "mia unseen", visible: false)
      try await face(w, "Hidden", "hidden 1")
      try await face(w, "Theirs", "theirs 1")
      try await face(w, "Nameless", "nameless 1")
      let widgets = DatabaseWidgetPhotos(w.db), viewer = w.id("viewer")
      #expect(names(w, try await widgets.random(.person(w.id("Mia")), owner: viewer, count: 50)) == ["mia 1"])
      #expect(try await widgets.random(.person(w.id("Hidden")), owner: viewer, count: 50).isEmpty)
      #expect(try await widgets.random(.person(w.id("Theirs")), owner: viewer, count: 50).isEmpty)
      #expect(names(w, try await widgets.rows(["mia 1", "theirs 1"].map(w.id), person: w.id("Mia"), viewer: viewer)) == ["mia 1"])
      // Named people only: a picker of every face cluster is no use.
      #expect(try await widgets.people(of: viewer).map(\.name) == ["Mia"])
    }
  }

  /// Somebody of a Space: their faces on the Space's photos, while the viewer is in it and they are not hidden; listed only once
  /// the people of Spaces came in full.
  @Test func aSpacePersonsPhotosAreTheirFacesInTheSpace() async throws {
    try await world { w in
      try await w.space("Family")
      try await w.member("Family")
      try await w.upsert(.sharedSpacePerson, w.id("Tom"), w.id("Family"), "Tom", nil, false, "person", nil, nil, 2, 2, 0, 9)
      try await w.upsert(.sharedSpacePerson, w.id("Gone"), w.id("Family"), "Gone", nil, true, "person", nil, nil, 1, 1, 0, 9)
      try await w.upsert(.sharedSpacePerson, w.id("Nobody"), w.id("Family"), "", nil, false, "person", nil, nil, 1, 1, 0, 9)
      for name in ["tom 1", "tom outside", "gone 1"] { try await w.asset(name, owner: "other") }
      try await w.inSpace("Family", "tom 1", "gone 1")
      try await face(w, "Tom", "tom 1", space: "Family")
      try await face(w, "Tom", "tom outside", space: "Family")
      try await face(w, "Gone", "gone 1", space: "Family")
      let widgets = DatabaseWidgetPhotos(w.db), viewer = w.id("viewer")
      let tom = DatabaseWidgetPhotos.Pick.spacePerson(space: w.id("Family"), person: w.id("Tom"))
      #expect(names(w, try await widgets.random(tom, owner: viewer, count: 50)) == ["tom 1"])
      #expect(try await widgets.random(.spacePerson(space: w.id("Family"), person: w.id("Gone")), owner: viewer, count: 50).isEmpty)
      let ids = ["tom 1", "tom outside", "gone 1"].map(w.id)
      #expect(names(w, try await widgets.rows(ids, space: w.id("Family"), person: w.id("Tom"), viewer: viewer)) == ["tom 1"])
      // Not listed until the people of Spaces have come in full.
      try await w.db.write { try $0.execute("UPDATE sync_state SET space_people = 0") }
      #expect(try await widgets.spacePeople(of: viewer).isEmpty)
      try await w.db.write { try $0.execute("UPDATE sync_state SET space_people = 1") }
      let listed = try await widgets.spacePeople(of: viewer)
      #expect(listed.map(\.name) == ["Tom"] && listed.map(\.spaceName) == ["Family"])
      try await w.db.write { try $0.delete(.sharedSpaceMember, w.id("Family"), viewer) }
      #expect(try await widgets.random(tom, owner: viewer, count: 50).isEmpty)
      #expect(try await widgets.spacePeople(of: viewer).isEmpty)
    }
  }

  /// The person widget's facts: the name, the birth date, how many photos the People page shows of them, how many of those were
  /// uploaded since a time, and the newest four still images by date taken; a Space person's count is the server's, their photos
  /// those in the Space (or those the server listed), and an alias wins over the name. Hidden people, others' people and Space
  /// people of a Space left have none.
  @Test func aPersonsFactsAreWhatThePeoplePageShows() async throws {
    try await world { w in
      let viewer = w.id("viewer"), since = millis("2024-03-01T00:00:00Z")
      try await w.upsert(.person, w.id("Mia"), 0, 5, viewer, "Mia", nil, false, false, nil, millis("2023-01-09T00:00:00Z"))
      try await w.upsert(.person, w.id("Hidden"), 0, 0, viewer, "Hidden", nil, false, true, nil, nil)
      try await w.upsert(.person, w.id("Theirs"), 0, 0, w.id("other"), "Theirs", nil, false, false, nil, nil)
      // Taken in this order; the last two uploaded this week.
      for (n, taken) in ["2020-01-01", "2021-01-01", "2022-01-01", "2023-01-01", "2024-01-01"].enumerated() {
        var row = w.row("mia \(n)", at: "\(taken)T12:00:00Z")
        row.uploadedAt = millis(n >= 3 ? "2024-03-02T12:00:00Z" : "2024-01-02T12:00:00Z")
        try await w.put(row)
        try await face(w, "Mia", "mia \(n)")
      }
      try await w.asset("mia video", at: "2025-01-01T12:00:00Z", type: "video")
      try await w.asset("mia archived", at: "2025-02-01T12:00:00Z", visibility: "archive")
      try await w.asset("mia trashed", at: "2025-03-01T12:00:00Z", deleted: true)
      for name in ["mia video", "mia archived", "mia trashed"] { try await face(w, "Mia", name) }
      let widgets = DatabaseWidgetPhotos(w.db)
      let mia = try #require(try await widgets.personFacts(.person(w.id("Mia")), viewer: viewer, since: since))
      #expect(mia.name == "Mia" && mia.birthDate == "2023-01-09" && mia.updatedAt == 5)
      // The video counts, as on the People page; it is no picture for a widget.
      #expect(mia.count == 6)
      #expect(mia.addedThisWeek == 3)
      #expect(mia.recent.compactMap { $0.facts.ref.remote.map(w.name) } == ["mia 4", "mia 3", "mia 2", "mia 1"])
      #expect(try await widgets.personFacts(.person(w.id("Hidden")), viewer: viewer, since: since) == nil)
      #expect(try await widgets.personFacts(.person(w.id("Theirs")), viewer: viewer, since: since) == nil)

      try await w.space("Family")
      try await w.member("Family")
      try await w.upsert(.sharedSpacePerson, w.id("Tom"), w.id("Family"), "Tom", nil, false, "person", nil, nil, 2, 41, 0, 9)
      try await w.upsert(.sharedSpacePersonAlias, w.id("Tom"), viewer, "Grandpa")
      for name in ["tom 1", "tom outside", "tom listed"] { try await w.asset(name, owner: "other") }
      try await w.inSpace("Family", "tom 1", "tom listed")
      try await face(w, "Tom", "tom 1", space: "Family")
      try await face(w, "Tom", "tom outside", space: "Family")
      let tom = DatabaseWidgetPhotos.Pick.spacePerson(space: w.id("Family"), person: w.id("Tom"))
      let local = try #require(try await widgets.personFacts(tom, viewer: viewer, since: since))
      #expect(local.name == "Grandpa" && local.birthDate == nil && local.count == 41 && local.updatedAt == 9)
      #expect(local.recent.compactMap { $0.facts.ref.remote.map(w.name) } == ["tom 1"])
      let listed = try #require(try await widgets.personFacts(tom, viewer: viewer, since: since, listed: ["tom listed", "tom outside"].map(w.id)))
      #expect(listed.recent.compactMap { $0.facts.ref.remote.map(w.name) } == ["tom listed"])
      try await w.db.write { try $0.delete(.sharedSpaceMember, w.id("Family"), viewer) }
      #expect(try await widgets.personFacts(tom, viewer: viewer, since: since) == nil)
    }
  }

  /// The Spaces a widget can be set to: those the viewer is in, by name, with their colour.
  @Test func theSpacesAreThoseTheViewerIsIn() async throws {
    try await world { w in
      try await w.space("Work", color: "blue")
      try await w.space("Family", color: "green")
      try await w.space("Theirs")
      try await w.member("Work")
      try await w.member("Family")
      try await w.upsert(.sharedSpace, w.id("Not mine"), "Not mine", nil, nil, w.id("other"), nil, nil, true, true, nil, 0, 0)
      let spaces = try await DatabaseWidgetPhotos(w.db).spaces(of: w.id("viewer"))
      // Only as a member: left, it goes from the picker and its widget says it is not found.
      #expect(spaces.map(\.name) == ["Family", "Work"] && spaces.map(\.color) == ["green", "blue"])
    }
  }

  /// Space pulse's facts: the server's new count and last contributor (with the colour they have among the members), its newest
  /// photos as far as they are still in the Space, and whether the viewer never opened it (all of it new, nobody named).
  @Test func aSpacesPulseIsWhatTheServerSaidOfIt() async throws {
    try await world { w in
      try await w.upsert(.user, w.id("ana"), "Ana", "ana@example.com", false, 7, "red")
      try await w.space("Family", color: "blue")
      try await w.space("Trip")
      try await w.space("Quiet")
      for space in ["Family", "Trip", "Quiet"] { try await w.member(space) }
      try await w.member("Family", user: "ana")
      for name in ["a", "b", "c", "gone"] { try await w.asset(name, owner: "ana") }
      try await w.inSpace("Family", "a", "b", "c")
      try await w.inSpace("Trip", "a")
      let news = [
        SpaceNews(
          id: w.id("Family"), name: "Family", createdBy: w.id("viewer"), lastActivityAt: 1_000, photos: 3, newPhotos: 2,
          lastContributor: "Ana", lastContributorId: w.id("ana"), recent: ["c", "gone", "b", "a", "x"].map(w.id)
        ),
        SpaceNews(id: w.id("Trip"), name: "Trip", createdBy: w.id("viewer"), photos: 1, newPhotos: 1),
        SpaceNews(id: w.id("Quiet"), name: "Quiet", createdBy: w.id("viewer"), photos: 0, newPhotos: 0),
      ]
      let account = w.session.account
      try await w.db.write { tx in try tx.setServerDocument(SpaceNews.cacheKey, of: account, to: SpaceNews.encode(news), now: 1) }
      let pulse = try await DatabaseWidgetPhotos(w.db).pulse(account)
      #expect(pulse.map(\.name) == ["Family", "Quiet", "Trip"])
      let family = try #require(pulse.first)
      #expect(family.color == "blue" && family.newPhotos == 2 && family.lastActivityAt == 1_000 && !family.neverOpened)
      #expect(family.contributor?.name == "Ana" && family.contributor?.color == "red" && family.contributor?.id == w.id("ana"))
      // In the server's order, those still in the Space.
      #expect(family.recent.compactMap { $0.facts.ref.remote.map(w.name) } == ["c", "b", "a"])
      #expect(family.cover?.facts.ref.remote != nil)
      #expect(pulse[2].neverOpened && pulse[2].contributor == nil, "everything in it is new and nobody added it since a visit")
      #expect(!pulse[1].neverOpened && pulse[1].newPhotos == 0)
    }
  }

  /// What a widget says of a photo: the day it was taken where it was taken, its place, and whose it is.
  @Test func aRowSaysWhenWhereAndWhose() async throws {
    try await world { w in
      try await w.upsert(.user, w.id("other"), "Tom", "tom@example.com", false, 7, "green")
      try await w.asset("a", owner: "other", at: "2023-08-14T22:30:00Z", local: "2023-08-15T00:30:00Z")
      try await w.asset("b")
      try await w.upsert(
        .remoteExif, w.id("a"), "Lisbon", nil, "Portugal", nil, "", nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil, nil
      )
      let rows = try await DatabaseWidgetPhotos(w.db).rows(["a", "b"].map(w.id))
      #expect(rows.map(\.takenAt) == ["2023-08-15", "2024-01-01"])
      #expect(rows.map(\.city) == ["Lisbon", nil] && rows.map(\.country) == ["Portugal", nil])
      #expect(rows.map(\.ownerName) == ["Tom", nil])
    }
  }
}

private actor WidgetChanges {
  var value = 0
  func add() { value += 1 }
}
