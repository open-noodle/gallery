import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// `remote_album_repository_test.dart`, and what the list and the page read besides.
struct AlbumQueriesTests {
  private func read(_ w: World) -> DatabaseAlbums {
    DatabaseAlbums(w.db, session: LiveValue(.active(w.session)), pause: .zero) { Issue.record($0) }
  }

  private func albums(_ w: World) async throws -> [Album] {
    let account = w.session.account
    return try await w.db.read { try $0.albums(account) }
  }

  private func only(_ w: World) async throws -> Album { try #require(try await albums(w).first) }

  private func member(_ w: World, _ album: String, _ user: String, _ role: String) async throws {
    try await w.upsert(.remoteAlbumUser, w.id(album), w.id(user), role)
  }

  private func user(_ w: World, _ name: String, _ shown: String? = nil) async throws {
    try await w.upsert(.user, w.id(name), shown ?? name, "\(name)@example.com", false, 7, "green")
  }

  // MARK: Counts, dates and covers

  @Test func anAlbumOfWhichAllIsTrashedOrNothingIsThereIsStillOne() async throws {
    try await world { w in
      try await w.asset("trashed", deleted: true)
      try await w.remoteAlbum("trash", "trashed")
      try await w.remoteAlbum("empty")
      let found = try await albums(w)
      #expect(Set(found.map(\.name)) == ["trash", "empty"])
      #expect(found.allSatisfy { $0.photos == 0 && $0.cover == nil && $0.firstAt == nil && $0.lastAt == nil })
    }
  }

  @Test func itCountsWhatItsPageShowsAndNamesItsFirstAndLast() async throws {
    try await world { w in
      try await w.asset("may", at: "2024-05-01T10:00:00Z", local: "2024-05-01T12:00:00Z")
      try await w.asset("june", at: "2024-06-01T10:00:00Z", local: "2024-06-01T12:00:00Z", visibility: "archive")
      try await w.asset("trashed", at: "2025-01-01T10:00:00Z", deleted: true)
      try await w.asset("locked", at: "2023-01-01T10:00:00Z", visibility: "locked")
      try await w.asset("video part", at: "2023-01-01T10:00:00Z", visibility: "hidden")
      try await w.remoteAlbum("album", "may", "june", "trashed", "locked", "video part", "not synced")
      let album = try await only(w)
      #expect(album.photos == 2)
      #expect(album.firstAt == millis("2024-05-01T12:00:00Z") && album.lastAt == millis("2024-06-01T12:00:00Z"))
      #expect(try await w.photos(AlbumTimeline(viewer: w.session.account.userId, album: w.id("album"))).count == album.photos)
    }
  }

  @Test func theCoverIsTheChosenOneWhereItMayBeShownAndElseTheNewest() async throws {
    try await world { w in
      try await w.put(
        w.row("old", at: "2024-05-01T10:00:00Z", thumbHash: Data([1, 2, 3, 4, 5, 6])), w.row("new", at: "2024-06-01T10:00:00Z"),
        w.row("locked", at: "2024-07-01T10:00:00Z", visibility: "locked")
      )
      try await w.remoteAlbum("album", "old", "new", "locked")
      func cover(_ chosen: String?) async throws -> Int64? {
        try await w.db.write { tx in
          try tx.execute("UPDATE remote_album SET thumbnail_asset_id = ?2 WHERE id = ?1", w.id("album"), chosen.map(w.id))
        }
        return try await only(w).cover?.low
      }
      #expect(try await cover("old") == w.rowKey("old"))
      #expect(try await only(w).coverColor == thumbhashColor(Data([1, 2, 3, 4, 5, 6])) & 0xFF_FFFF)
      #expect(try await cover(nil) == w.rowKey("new"))
      #expect(try await cover("locked") == w.rowKey("new"), "a locked photo shows nowhere")
      #expect(try await cover("not synced") == w.rowKey("new"))
    }
  }

  // MARK: Who

  @Test func theViewersRoleIsWhatTheServerSaid() async throws {
    try await world { w in
      for role in ["owner", "editor", "viewer", "curator"] {
        try await w.remoteAlbum(role)
        try await member(w, role, "viewer", role)
      }
      try await w.remoteAlbum("none")
      let roles = Dictionary(uniqueKeysWithValues: try await albums(w).map { ($0.name, $0.role) })
      #expect(roles == ["owner": .owner, "editor": .editor, "viewer": .viewer, "curator": nil, "none": nil])
    }
  }

  @Test func membersBeginWithTheOwnerAndAnAlbumIsSharedWithAnybodyElse() async throws {
    try await world { w in
      for name in ["zoe", "ben", "anna"] { try await user(w, name, name.capitalized) }
      try await w.remoteAlbum("album")
      try await member(w, "album", "zoe", "owner")
      #expect(try await !only(w).isShared)
      try await member(w, "album", "ben", "editor")
      try await member(w, "album", "anna", "viewer")
      try await member(w, "album", "not synced", "viewer")
      #expect(try await only(w).isShared)
      #expect(try await only(w).owner?.name == "Zoe")
      let found = try await w.db.read { try $0.albumMembers(w.id("album")) }
      #expect(found.map(\.user.name) == ["Zoe", "Anna", "Ben"] && found.map(\.role) == [.owner, .viewer, .editor])
      #expect(found[0].user == AlbumUser(id: w.id("zoe"), name: "Zoe", email: "zoe@example.com", color: "green", pictureChangedAt: 7))
    }
  }

  @Test func everyAccountButOnesOwnCanBeInvitedByName() async throws {
    try await world { w in
      for name in ["viewer", "ben", "Anna"] { try await user(w, name) }
      #expect(try await read(w).users().map(\.name) == ["Anna", "ben"])
    }
  }

  @Test func nothingIsSomebodyElses() async throws {
    try await world { w in
      try await w.remoteAlbum("album")
      let other = AccountKey(userId: w.id("other"), local: "here")
      #expect(try await w.db.read { try $0.albums(other) }.isEmpty)
      #expect(try await w.db.read { try $0.albums(AccountKey(userId: w.session.account.userId, local: "elsewhere")) }.isEmpty)
      let out = DatabaseAlbums(w.db, session: LiveValue(.signedOut), pause: .zero)
      #expect(try await out.users().isEmpty)
      #expect(try await out.albums(with: w.id("a")).isEmpty)
    }
  }

  // MARK: Of photos

  @Test func anAlbumsRowsAreLockedInAPickerWhereverTheAlbumCameFrom() async throws {
    try await world { w in
      for name in ["a", "b", "c", "elsewhere"] { try await w.asset(name) }
      try await w.remoteAlbum("album", "a", "b")
      try await w.inAlbum("album", "b", "c")
      let keys = try await [w.rowKey("a"), w.rowKey("b"), w.rowKey("c")]
      #expect(try await read(w).rows(of: w.id("album")) == Set(keys.map { RowKey(low: $0) }))
    }
  }

  @Test func thoseThatHoldAPhotoAlsoOneInTheTrash() async throws {
    try await world { w in
      try await w.asset("kept")
      try await w.asset("trashed", deleted: true)
      try await w.remoteAlbum("with", "kept", "trashed")
      try await w.remoteAlbum("without", "kept")
      let found = try await read(w).albums(with: w.id("trashed"))
      #expect(found.map(\.name) == ["with"] && found.first?.photos == 1)
      #expect(try await read(w).albums(with: w.id("kept")).map(\.name) == ["with", "without"])
    }
  }

  @Test func refsComeInTheOrderTheyWereAskedForWithoutWhatIsGoneOrLocked() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.asset("b")
      try await w.asset("locked", visibility: "locked")
      let keys = try await ["b", "locked", "a"].asyncMap { RowKey(low: try await w.rowKey($0)) }
      let refs = try await read(w).refs(keys + [RowKey(low: 999_999)])
      #expect(refs.map(\.remote) == [w.id("b"), w.id("a")])
    }
  }

  // MARK: Changes

  @Test func aReaderHearsOfWhatChangesAndNotOfWhatDoesNot() async throws {
    try await world { w in
      try await w.asset("a")
      try await w.remoteAlbum("album", "a")
      let states = Mutex<[AlbumsState]>([])
      let albums = read(w)
      let task = Task { for await now in albums.albums() { states.withLock { $0.append(now) } } }
      func wait(_ fits: @escaping @Sendable (AlbumsState?) -> Bool) async throws {
        try await within(.seconds(20)) {
          while !fits(states.withLock { $0.last }) { try await Task.sleep(for: .milliseconds(2)) }
        }
      }
      func count(_ state: AlbumsState?) -> Int? { if case let .ready(all) = state { all.first?.photos } else { nil } }
      try await wait { if case .ready = $0 { true } else { false } }
      #expect(states.withLock { $0.first } == .loading)
      try await w.asset("b")
      try await w.upsert(.remoteAlbumAsset, w.id("album"), w.id("b"))
      try await wait { if case let .ready(all) = $0 { all.first?.photos == 2 } else { false } }
      let heard = states.withLock { $0.count }
      // Not a thing of any album.
      try await w.asset("c")
      try await Task.sleep(for: .milliseconds(100))
      #expect(states.withLock { $0.count } == heard)
      task.cancel()
    }
  }

  @Test func anAlbumThatGoesIsNil() async throws {
    try await world { w in
      try await w.remoteAlbum("album")
      var seen: [String?] = []
      let albums = read(w)
      for await now in albums.album(w.id("album")) {
        if now == nil, seen.isEmpty { continue }
        seen.append(now?.album.name)
        if now == nil { break }
        try await w.db.write { try $0.patchAlbumDeleted(w.id("album")) }
      }
      #expect(seen == ["album", nil])
    }
  }
}

extension Sequence {
  fileprivate func asyncMap<T>(_ body: (Element) async throws -> T) async rethrows -> [T] {
    var out: [T] = []
    for one in self { out.append(try await body(one)) }
    return out
  }
}

/// What is written once the server has confirmed it.
struct AlbumPatchTests {
  private func links(_ w: World, _ table: String = "remote_album_asset") async throws -> Set<String> {
    Set(try await w.db.read { try $0.query("SELECT asset_id FROM \(table)") { $0.id(0) } }.map(w.name))
  }

  private func text(_ w: World, _ field: String, _ table: String = "remote_album") async throws -> String? {
    try await w.texts("SELECT \(field) FROM \(table)").first
  }

  @Test func aNewAlbumIsThereWithItsOwnerItsPhotosAndACover() async throws {
    try await world { w in
      try await w.asset("a")
      let new = NewAlbum(
        id: w.id("album"), name: "Alps", description: "of snow", createdAt: 3, updatedAt: 4, thumbnail: nil, isActivityEnabled: true, order: "desc"
      )
      try await w.db.write { try $0.patchAlbumCreated(new, owner: w.session.account.userId, [w.id("a")]) }
      let account = w.session.account
      let album = try #require(try await w.db.read { try $0.albums(account) }.first)
      #expect(album.name == "Alps" && album.description == "of snow" && album.role == .owner && album.photos == 1)
      #expect(try await album.cover?.low == w.rowKey("a"))
    }
  }

  @Test func eachFieldIsWrittenAloneAndAlsoWhereTheAlbumIsASpaces() async throws {
    try await world { w in
      try await w.remoteAlbum("album")
      try await w.upsert(.sharedSpaceAlbum, w.id("album"), "album", "", nil, 0, 0, true, "desc")
      let edits: [(String, String, @Sendable (Transaction) throws -> Void)] = [
        ("name", "New", { try $0.patchAlbum(w.id("album"), name: "New") }),
        ("description", "Text", { try $0.patchAlbum(w.id("album"), description: "Text") }),
        ("created_at", "5", { try $0.patchAlbum(w.id("album"), createdAt: 5) }),
        ("asset_order", "asc", { try $0.patchAlbum(w.id("album"), order: "asc") }),
        ("is_activity_enabled", "0", { try $0.patchAlbum(w.id("album"), isActivityEnabled: false) }),
      ]
      for (field, value, edit) in edits {
        let fields = edits.map(\.0).filter { $0 != field }
        let before = try await fields.asyncTexts(w)
        try await w.db.write(edit)
        for table in ["remote_album", "shared_space_album"] { #expect(try await text(w, field, table) == value, "\(table).\(field)") }
        #expect(try await fields.asyncTexts(w) == before, "\(field) leaves the others")
      }
      try await w.db.write { try $0.patchAlbum(w.id("album"), description: "") }
      #expect(try await text(w, "description") == "", "an empty one clears it")
    }
  }

  @Test func whatIsAddedGivesAnAlbumWithoutACoverItsFirstAndKeepsOneThatIsThere() async throws {
    try await world { w in
      try await w.remoteAlbum("album")
      try await w.db.write { try $0.patchAddedToAlbum(w.id("album"), [w.id("a"), w.id("b")]) }
      #expect(try await links(w) == ["a", "b"])
      func cover() async throws -> String? {
        try await w.db.read { try $0.single("SELECT thumbnail_asset_id FROM remote_album") { $0.idOrNil(0) } ?? nil }.map(w.name)
      }
      #expect(try await cover() == "a")
      try await w.db.write { try $0.patchAddedToAlbum(w.id("album"), [w.id("c")]) }
      #expect(try await cover() == "a")
      #expect(try await links(w, "shared_space_album_asset").isEmpty, "it is no album of a space here")
      try await w.db.write { try $0.patchAddedToAlbum(w.id("unknown"), [w.id("c")]) }
      #expect(try await w.count(.remoteAlbumAsset) == 3)
    }
  }

  @Test func whatIsRemovedLeavesEveryPlaceOfThatAlbumAndNoOther() async throws {
    try await world { w in
      try await w.remoteAlbum("album", "a", "b")
      try await w.remoteAlbum("other", "a")
      try await w.inAlbum("album", "a", "b")
      try await w.db.write { try $0.patchRemovedFromAlbum(w.id("album"), [w.id("a")]) }
      #expect(try await w.count(.remoteAlbumAsset) == 2)
      #expect(try await links(w, "shared_space_album_asset") == ["b"])
    }
  }

  @Test func aDeletedAlbumLeavesItsSpacesAndOneThatWasLeftStays() async throws {
    try await world { w in
      for name in ["left", "deleted"] {
        try await w.remoteAlbum(name, "a")
        try await w.upsert(.remoteAlbumUser, w.id(name), w.session.account.userId, "editor")
        try await w.upsert(.sharedSpaceAlbum, w.id(name), name, "", nil, 0, 0, true, "desc")
        try await w.inAlbum(name, "a")
        try await w.linkAlbum("space", name)
      }
      try await w.asset("a")
      try await w.db.write {
        try $0.patchAlbumLeft(w.id("left"))
        try $0.patchAlbumDeleted(w.id("deleted"))
      }
      for table in [RemoteTable.remoteAlbum, .remoteAlbumUser, .remoteAlbumAsset] { #expect(try await w.count(table) == 0, "\(table)") }
      #expect(try await w.texts("SELECT name FROM shared_space_album") == ["left"])
      for table in [RemoteTable.sharedSpaceAlbumLink, .sharedSpaceAlbumAsset] { #expect(try await w.count(table) == 1, "\(table)") }
      #expect(try await w.count(.remoteAsset) == 1, "no photo goes with an album")
    }
  }

  @Test func usersComeAndGoAndOneWhoIsThereKeepsTheRole() async throws {
    try await world { w in
      try await w.remoteAlbum("album")
      try await w.upsert(.remoteAlbumUser, w.id("album"), w.id("anna"), "viewer")
      try await w.db.write { try $0.patchAlbumUsersAdded(w.id("album"), [w.id("anna"), w.id("ben")], role: "editor") }
      #expect(try await w.texts("SELECT role FROM remote_album_user ORDER BY role") == ["editor", "viewer"])
      try await w.db.write { try $0.patchAlbumUserRemoved(w.id("album"), w.id("ben")) }
      #expect(try await w.texts("SELECT role FROM remote_album_user") == ["viewer"])
    }
  }

  @Test func anUnlinkedAlbumStaysAnAlbum() async throws {
    try await world { w in
      try await w.remoteAlbum("album")
      for space in ["one", "two"] { try await w.linkAlbum(space, "album") }
      try await w.db.write { try $0.patchAlbumUnlinked(space: w.id("one"), album: w.id("album")) }
      #expect(try await w.db.read { try $0.query("SELECT space_id FROM shared_space_album_link") { $0.id(0) } }.map(w.name) == ["two"])
      #expect(try await w.count(.remoteAlbum) == 1)
    }
  }
}

extension [String] {
  fileprivate func asyncTexts(_ w: World) async throws -> [String] {
    var out: [String] = []
    for field in self { out += try await w.texts("SELECT \(field) FROM remote_album") }
    return out
  }
}
