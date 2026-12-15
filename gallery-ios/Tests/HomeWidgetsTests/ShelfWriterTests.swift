import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// What the app writes beyond the photos: where each photo's tap goes, whose shelf it is, and which widget kinds a write touches.
@Suite(.timeLimit(.minutes(1)))
struct ShelfWriterTests {
  private let now: Int64 = 1_800_000_000_000
  private let album = id(50), other = id(51)
  private var date: Date { Date(timeIntervalSince1970: Double(now) / 1000) }

  private func random(_ source: WidgetSource, _ folder: ShelfFolder) -> WidgetTimelinePlan {
    WidgetPlanner.random(
      source, showAlbumName: false, shelf: folder.contents(), pixels: CGSize(width: 10, height: 10), now: date,
      state: WidgetState(seed: 1, start: now)
    )
  }

  /// Given an album's photo that is archived, so outside the main timeline, then its widget's tap opens it within the album; a
  /// photo of all photos opens alone, as before.
  @Test func anAlbumsPhotoOpensWithinTheAlbum() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.state.withLock { $0.albums = [ShelfAlbum(id: album, name: "Trip")] }
      library.set(.all, [ShelfCandidate(id: id(1))])
      library.set(.album(album), [ShelfCandidate(id: id(2), visibility: .archive)])
      try folder.wish(.album(album), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let shelf = try #require(folder.shelf())
      #expect(shelf[.album(album)]?.photos.map(\.link.path) == ["asset?id=\(id(2))&in=album:\(album)"])
      #expect(shelf[.all]?.photos.map(\.link.path) == ["asset?id=\(id(1))"])
      let link = try #require(random(.album(album), folder).entries.first?.link)
      #expect(DeepLinkParser.parse(link.absoluteString, signedIn: true) == .open(.asset(id(2), within: .album(album))))
    }
  }

  /// Given a widget set to a Space, when the app writes the shelf, then the Space is a choice of the picker, its photo carries
  /// when, where and whose it is, and the medium frame shows the Space's badge in its colour and whose the photo is.
  @Test func aSpaceWidgetShowsItsBadgeAndWhosePhotoItIs() async throws {
    try await withFolder { folder in
      let space = id(60), library = FakeLibrary()
      library.state.withLock { state in
        state.collections = [ShelfCollection(identity: "space:\(space)", name: "Climbing crew", family: .space)]
        state.facts["space:\(space)"] = ShelfFacts(name: "Climbing crew", color: "green")
      }
      library.set(.space(space), [ShelfCandidate(id: id(4), isOwn: false, ownerName: "Tom", takenAt: "2025-09-03", place: "Dolomites")])
      try folder.wish(.space(space), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(WidgetChoices.sections(folder.shelf()).map(\.title) == ["library", "spaces"])
      let entry = try #require(WidgetPlanner.frame(
        .space(space), caption: .placeAndDate, size: .medium, shelf: folder.contents(), pixels: CGSize(width: 10, height: 10), now: date,
        state: WidgetState(seed: 1, start: now)
      ).entries.first)
      #expect(entry.caption == "Dolomites" && entry.captionDate == "2025-09-03" && entry.from == "Tom")
      #expect(entry.badge == WidgetBadge(kind: .space, name: "Climbing crew", color: "green"))
      #expect(entry.photo?.link.path == "asset?id=\(id(4))&in=space:\(space)")
    }
  }

  /// Each family's photos say what they are within; a memory's opens the memory.
  @Test(arguments: [
    (ShelfKey.all, nil, "asset?id=\(id(1))"), (.favorites, nil, "asset?id=\(id(1))"), (.memories, nil, "asset?id=\(id(1))"),
    (.memories, id(9), "memory?id=\(id(9))"), (.album(id(50)), nil, "asset?id=\(id(1))&in=album:\(id(50))"),
    (.space(id(60)), nil, "asset?id=\(id(1))&in=space:\(id(60))"), (.person(id(70)), nil, "asset?id=\(id(1))&in=person:\(id(70))"),
    (.spacePerson(space: id(60), person: id(70)), nil, "asset?id=\(id(1))&in=space-person:\(id(60)):\(id(70))"),
  ] as [(ShelfKey, RemoteId?, String)])
  func eachSetsLinkSaysWhereItsPhotoIs(_ key: ShelfKey, _ memory: RemoteId?, _ path: String) {
    #expect(ShelfLink.of(id(1), memory: memory, in: key).path == path)
  }

  /// Given a widget set to an album of one account, when another account signs in and its shelf is written, then the shelf
  /// names the new account and the widget says the album is not found, never another account's photos.
  @Test func anotherAccountsWidgetFindsNothingOfItsOwn() async throws {
    try await withFolder { folder in
      let first = FakeLibrary()
      first.state.withLock { state in
        state.account = "anna-1"
        state.albums = [ShelfAlbum(id: album, name: "Trip")]
      }
      first.set(.album(album), [ShelfCandidate(id: id(2))])
      try folder.wish(.album(album), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(first))
      #expect(random(.album(album), folder).entries.map(\.photo?.id) == [id(2)])

      try await keeper.clear()
      let second = FakeLibrary()
      second.state.withLock { state in
        state.account = "ben-2"
        state.albums = [ShelfAlbum(id: other, name: "Home")]
      }
      second.set(.all, [ShelfCandidate(id: id(3))])
      // The widget still wishes for the first account's album.
      try folder.wish(.album(album), now: now)
      try await keeper.commit(keeper.prepare(second))
      #expect(folder.shelf()?.account == "ben-2")
      #expect(random(.album(album), folder).entries.map(\.message) == [.albumMissing])
    }
  }

  /// A write reloads only the kinds whose content it changed: the photo frame for its sets and collections, the memories widget
  /// for today's memories and the photos it falls back to.
  @Test func aWriteReloadsTheKindsItChanged() {
    let photo = { (n: Int) in ShelfPhoto(id: id(n), file: "\(n).jpg", link: .photo(id(n))) }
    let base = Shelf(
      writtenAt: now, account: "a", sets: [.all: ShelfSet([photo(1)]), .memories: ShelfSet([photo(2)]), .favorites: ShelfSet([])],
      collections: [ShelfCollection(album: ShelfAlbum(id: album, name: "Trip"))]
    )
    #expect(WidgetKinds.changed(nil, base) == WidgetKinds.all)
    #expect(WidgetKinds.changed(base, nil) == WidgetKinds.all)
    var later = base
    later.writtenAt += 1
    #expect(WidgetKinds.changed(base, later).isEmpty)
    var memories = later
    memories[.memories] = ShelfSet([photo(3)])
    #expect(WidgetKinds.changed(base, memories) == [WidgetKinds.memories])
    var favorites = later
    favorites[.favorites] = ShelfSet([photo(3)])
    #expect(WidgetKinds.changed(base, favorites) == [WidgetKinds.random])
    var all = later
    all[.all] = ShelfSet([photo(4)])
    #expect(WidgetKinds.changed(base, all) == WidgetKinds.photos)
    var renamed = later
    renamed.collections = [ShelfCollection(album: ShelfAlbum(id: album, name: "Holidays"))]
    #expect(WidgetKinds.changed(base, renamed) == [WidgetKinds.random, WidgetKinds.pulse, WidgetKinds.mosaic, WidgetKinds.person])
    var account = later
    account.account = "b"
    #expect(WidgetKinds.changed(base, account) == WidgetKinds.all)
  }
}
