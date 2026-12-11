import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the list of spaces and a space's page read (18a, 18b): `shared_space_repository_test.dart`, `spaces_page_test.dart`,
/// `space_detail_top_sliver_test.dart` and `space_permissions_test.dart` as far as the database decides.
struct SpaceQueriesTests {
  private func spaces(_ w: World) async throws -> [Space] {
    let account = w.session.account
    return try await w.db.read { try $0.spaces(account) }
  }

  private func space(_ w: World, _ name: String) async throws -> Space {
    try #require(try await spaces(w).first { $0.name == name })
  }

  /// A space made by `by`, with members as `[user: role]`.
  private func space(_ w: World, _ name: String, by: String = "anna", _ members: [String: String] = [:], color: String? = "green") async throws {
    try await w.upsert(.sharedSpace, w.id(name), name, "about \(name)", color, w.id(by), nil, nil, true, true, nil, 10, 20)
    for (user, role) in members { try await w.upsert(.sharedSpaceMember, w.id(name), w.id(user), role, 5, user != "viewer" || role != "hidden") }
  }

  private func user(_ w: World, _ name: String) async throws {
    try await w.upsert(.user, w.id(name), name.capitalized, "\(name)@example.com", false, 7, "pink")
  }

  // MARK: Whose they are

  @Test func theViewerSeesTheSpacesTheyAreInAndThoseTheyMade() async throws {
    try await world { w in
      try await space(w, "in", ["viewer": "viewer", "anna": "owner"])
      try await space(w, "made", by: "viewer")
      try await space(w, "not in", ["anna": "owner"])
      #expect(Set(try await spaces(w).map(\.name)) == ["in", "made"])
    }
  }

  @Test func theCreatorIsOwnerWhateverTheirRowSaysAndAnUnknownRoleIsNone() async throws {
    try await world { w in
      try await space(w, "made, no row", by: "viewer")
      try await space(w, "made, a viewer's row", by: "viewer", ["viewer": "viewer"])
      for role in ["owner", "editor", "viewer", "curator"] { try await space(w, role, ["viewer": role]) }
      let roles = Dictionary(uniqueKeysWithValues: try await spaces(w).map { ($0.name, $0.role) })
      #expect(roles == ["made, no row": .owner, "made, a viewer's row": .owner, "owner": .owner, "editor": .editor, "viewer": .viewer, "curator": nil])
    }
  }

  // MARK: Its photos

  @Test func itCountsAllThreeWaysInOnceAndNotWhatIsLockedTrashedOrHiddenFromIt() async throws {
    try await world { w in
      try await w.asset("added")
      try await w.asset("in album")
      try await w.asset("in hidden album")
      try await w.asset("in library", owner: "anna", library: "lib")
      try await w.asset("twice")
      try await w.asset("locked", visibility: "locked")
      try await w.asset("trashed", deleted: true)
      try await space(w, "family", ["viewer": "editor"])
      try await w.inSpace("family", "added", "twice", "locked", "trashed")
      try await w.linkAlbum("family", "album")
      try await w.inAlbum("album", "in album", "twice")
      try await w.linkAlbum("family", "hidden", shown: false)
      try await w.inAlbum("hidden", "in hidden album")
      try await w.linkLibrary("family", "lib")
      let family = try await space(w, "family")
      #expect(family.photos == 4)
      #expect(family.albums == 2)
      #expect(try await w.photos(SpaceTimeline(space: w.id("family"))).count == family.photos, "as its page shows them")
      let rows = try await DatabaseSpaces(w.db, session: LiveValue(.active(w.session))).rows(of: w.id("family"))
      #expect(rows.count == 4)
    }
  }

  @Test func theCoverIsTheChosenOneWhereItMayBeShownAndElseTheNewest() async throws {
    try await world { w in
      try await w.put(
        w.row("old", at: "2024-05-01T10:00:00Z", thumbHash: Data([1, 2, 3, 4, 5, 6])), w.row("new", at: "2024-06-01T10:00:00Z"),
        w.row("locked", at: "2024-07-01T10:00:00Z", visibility: "locked")
      )
      try await space(w, "family", ["viewer": "viewer"])
      try await w.inSpace("family", "old", "new", "locked")
      func cover(_ chosen: String?) async throws -> Int64? {
        try await w.db.write { tx in try tx.execute("UPDATE shared_space SET thumbnail_asset_id = ?2 WHERE id = ?1", w.id("family"), chosen.map(w.id)) }
        return try await space(w, "family").cover?.low
      }
      #expect(try await cover("old") == w.rowKey("old"))
      #expect(try await space(w, "family").coverColor == thumbhashColor(Data([1, 2, 3, 4, 5, 6])) & 0xFF_FFFF)
      #expect(try await cover(nil) == w.rowKey("new"))
      #expect(try await cover("locked") == w.rowKey("new"), "a locked photo shows nowhere")
      try await w.db.write { tx in try tx.execute("DELETE FROM shared_space_asset") }
      #expect(try await cover(nil) == nil)
    }
  }

  // MARK: Who is in it

  @Test func membersAreOwnersFirstThenByNameAndOneNotSyncedTakesTheServersWords() async throws {
    try await world { w in
      for name in ["zoe", "anna", "ben"] { try await user(w, name) }
      try await space(w, "family", by: "zoe", ["viewer": "viewer", "anna": "editor", "ben": "owner", "carl": "viewer", "zoe": "viewer"])
      var family = try await space(w, "family")
      #expect(family.members.map(\.user.name) == ["Ben", "Zoe", "Anna", "", ""], "the creator is an owner whatever their row says")
      let news = SpaceNews(
        id: w.id("family"), name: "Family", createdBy: w.id("zoe"), members: [SpaceNews.Member(user: w.id("carl"), name: "Carl", role: "viewer")],
        newPhotos: 3, lastContributor: "Anna", management: MemberManagement(canAddMembers: true)
      )
      try await w.db.write { tx in try tx.setServerDocument(SpaceNews.cacheKey, of: w.session.account, to: SpaceNews.encode([news]), now: 1) }
      family = try await space(w, "family")
      #expect(family.members.map(\.user.name).contains("Carl"))
      #expect(family.newPhotos == 3 && family.lastContributor == "Anna" && family.management?.canAddMembers == true)
      #expect(family.name == "family", "what was synced wins")
    }
  }

  @Test func whatOnlyTheServerKnowsShowsUntilAWholeStreamHasCome() async throws {
    try await world { w in
      try await space(w, "synced", ["viewer": "viewer"])
      let fresh = SpaceNews(id: w.id("fresh"), name: "Fresh", createdBy: w.id("anna"), members: [SpaceNews.Member(user: w.id("viewer"), name: "V", role: "editor")])
      let stranger = SpaceNews(id: w.id("stranger"), name: "Stranger", createdBy: w.id("anna"))
      try await w.db.write { tx in
        try tx.setServerDocument(SpaceNews.cacheKey, of: w.session.account, to: SpaceNews.encode([fresh, stranger]), now: 1)
      }
      let before = try await spaces(w)
      #expect(Set(before.map(\.name)) == ["synced", "Fresh"], "not one the viewer is not known to be in")
      #expect(before.first { $0.name == "Fresh" }.map { !$0.isSynced && $0.role == .editor } == true)
      try await w.completeSync()
      #expect(try await spaces(w).map(\.name) == ["synced"], "what is not here is not there")
    }
  }

  @Test func whatCannotBeReadOfTheServersWordsIsNothing() async throws {
    try await world { w in
      try await space(w, "family", ["viewer": "viewer"])
      try await w.db.write { tx in try tx.setServerDocument(SpaceNews.cacheKey, of: w.session.account, to: "{not json", now: 1) }
      let family = try await space(w, "family")
      #expect(family.newPhotos == nil && family.management == nil)
    }
  }

  @Test func theViewersTimelineChoiceIsTheirRows() async throws {
    try await world { w in
      try await space(w, "shown", ["viewer": "viewer"])
      try await space(w, "hidden", ["viewer": "hidden"])
      try await space(w, "made", by: "viewer")
      let shown = Dictionary(uniqueKeysWithValues: try await spaces(w).map { ($0.name, $0.showsInTimeline) })
      #expect(shown == ["shown": true, "hidden": false, "made": true])
    }
  }

  // MARK: Its albums

  @Test func theShelfHasItsAlbumsNewestLinkFirstWithTheirPhotos() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b", visibility: "locked")
      try await space(w, "family", ["viewer": "viewer"])
      for (n, name) in ["first", "second"].enumerated() {
        try await w.upsert(.sharedSpaceAlbum, w.id(name), name, nil, nil, 0, 0, true, "desc")
        try await w.upsert(.sharedSpaceAlbumLink, w.id("family"), w.id(name), n == 0, nil, nil, Int64(n), 0)
      }
      try await w.inAlbum("first", "a", "b")
      let read = DatabaseSpaces(w.db, session: LiveValue(.active(w.session)), pause: .zero)
      var shelf: [SpaceAlbumCard] = []
      for await now in read.albums(of: w.id("family")) where !now.isEmpty {
        shelf = now
        break
      }
      #expect(shelf.map(\.name) == ["second", "first"])
      #expect(shelf.map(\.photos) == [0, 1] && shelf.map(\.showsInSpace) == [false, true])
      let a = try await w.rowKey("a")
      #expect(shelf[1].cover?.low == a)
    }
  }

  /// The list never opens on nothing it read before: a second reader starts with the last list, and after a launch the counts
  /// and covers kept in `space_summary` stand in until they are counted again. Another account's data goes with it.
  @Test func theListOpensWithWhatWasReadLast() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await space(w, "family", ["viewer": "viewer"])
      try await w.inSpace("family", "a", "b")
      let session = LiveValue(SessionState.active(w.session))
      func first(_ read: DatabaseSpaces) async -> SpacesState? {
        for await now in read.spaces() { return now }
        return nil
      }
      func ready(_ read: DatabaseSpaces, _ photos: Int) async -> Bool {
        for await now in read.spaces() { if case let .ready(list) = now, list.map(\.photos) == [photos] { return true } }
        return false
      }
      let read = DatabaseSpaces(w.db, session: session, pause: .zero)
      #expect(await first(read) == .loading, "nothing was ever read")
      #expect(await ready(read, 2))
      guard case let .ready(again)? = await first(read) else { Issue.record("a second reader waited"); return }
      #expect(again.map(\.photos) == [2])

      // A launch: nothing in memory, the kept counts at once, even while a photo more is not counted yet.
      try await w.asset("c")
      try await w.inSpace("family", "c")
      let launched = DatabaseSpaces(w.db, session: session, pause: .zero)
      guard case let .ready(kept)? = await first(launched) else { Issue.record("a launch waited"); return }
      #expect(kept.map(\.photos) == [2] && kept.first?.cover != nil)
      #expect(await ready(launched, 3), "then counted again")
      // Kept for the next launch, just after it was shown.
      var kept3 = false
      for _ in 0..<500 where !kept3 {
        kept3 = try await w.db.read { try $0.long("SELECT photos FROM space_summary") } == 3
        if !kept3 { try await Task.sleep(for: .milliseconds(2)) }
      }
      #expect(kept3, "kept for the next launch")

      // The account's data goes: so do its counts.
      try await w.db.write { try $0.wipeRemote() }
      #expect(try await w.db.read { try $0.long("SELECT count(*) FROM space_summary") } == 0)
    }
  }

  // MARK: What the user changed

  @Test func whatTheServerConfirmedIsWrittenAtOnce() async throws {
    try await world { w in
      let viewer = w.id("viewer")
      try await w.db.write { tx in
        try tx.patchSpaceCreated(
          NewSpace(id: w.id("new"), name: "New", description: nil, color: "primary", hasPeople: true, hasPets: true, createdAt: 1, updatedAt: 1),
          owner: viewer, joinedAt: 2
        )
        try tx.patchSpace(w.id("new"), name: "Renamed", color: "red")
        try tx.patchMemberAdded(w.id("new"), w.id("ben"), role: "viewer", joinedAt: 3)
        try tx.patchMemberAdded(w.id("new"), w.id("ben"), role: "editor", joinedAt: 4)
        try tx.patchShownInTimeline(w.id("new"), viewer: viewer, false)
        try tx.patchAddedToSpace(w.id("new"), [w.id("a"), w.id("b")])
        try tx.patchRemovedFromSpace(w.id("new"), [w.id("a")])
      }
      let new = try await space(w, "Renamed")
      #expect(new.color == .red && new.role == .owner && !new.showsInTimeline)
      #expect(new.members.map(\.role) == [.owner, .viewer], "one who is in it keeps what was said")
      #expect(try await w.count(.sharedSpaceAsset) == 1)
      try await w.db.write { tx in
        try tx.patchMemberRole(w.id("new"), w.id("ben"), role: "editor")
        try tx.patchMemberRemoved(w.id("new"), viewer)
      }
      #expect(try await space(w, "Renamed").members.map(\.role) == [.editor], "the creator still sees it")
      try await w.db.write { tx in try tx.patchSpaceGone(w.id("new")) }
      #expect(try await spaces(w).isEmpty)
      #expect(try await w.count(.sharedSpaceMember) == 0)
      #expect(try await w.count(.sharedSpaceAsset) == 0)
    }
  }

  /// A cover chosen here shows at once, on the page and on the card the list opens with, with the crop back in the middle as
  /// the server has it. One this device does not have leaves the kept card to the next count.
  @Test func aNewCoverShowsAtOnceAlsoOnTheCardKeptForTheNextLaunch() async throws {
    try await world { w in
      try await w.asset("old", at: "2024-01-01T12:00:00Z", thumbHash: Data([1, 2, 3, 4, 5, 6]))
      try await w.asset("new", at: "2025-01-01T12:00:00Z")
      try await w.asset("locked", visibility: "locked")
      try await space(w, "family", ["viewer": "viewer"])
      try await w.inSpace("family", "old", "new", "locked")
      let family = w.id("family"), old = try await w.rowKey("old"), new = try await w.rowKey("new"), account = w.session.account
      try await w.db.write { try $0.execute("UPDATE shared_space SET thumbnail_crop_y = 30 WHERE id = ?1", family) }
      #expect(try await space(w, "family").cover?.low == new, "the newest while none is chosen")
      let list = try await w.db.read { try $0.spaces(account) }
      try await w.db.write { try $0.keepSummaries(list) }
      func kept() async throws -> Int64? { try await w.db.read { try $0.single("SELECT cover FROM space_summary") { $0.longOrNil(0) } } ?? nil }
      #expect(try await kept() == new)

      try await w.db.write { try $0.patchSpace(family, cover: w.id("old")) }
      #expect(try await space(w, "family").cover?.low == old)
      #expect(try await kept() == old, "the card the next launch opens with")
      let color = try await w.db.read { try $0.long("SELECT cover_color FROM space_summary") }
      #expect(UInt32(color) == thumbhashColor(Data([1, 2, 3, 4, 5, 6])) & 0xFF_FFFF)
      let crop = try await w.db.read { try $0.single("SELECT thumbnail_crop_y FROM shared_space") { $0.longOrNil(0) } }
      #expect(crop == .some(nil), "back to the middle")

      try await w.db.write { try $0.patchSpace(family, cover: w.id("locked")) }
      #expect(try await kept() == old, "a locked photo is never a card")
      try await w.db.write { try $0.patchSpace(family, cover: w.id("not here")) }
      #expect(try await kept() == old, "nor one this device does not have: the next count says")
      try await w.db.write { try $0.patchSpace(family, name: "Family") }
      let chosen = try await w.db.read { try $0.single("SELECT thumbnail_asset_id FROM shared_space") { $0.id(0) } }
      #expect(chosen == w.id("not here"), "a change without a cover keeps the cover")
    }
  }
}
