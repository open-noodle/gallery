import CoreModel
import Foundation
import ImageIO
import Testing
@testable import HomeWidgets

/// What the app writes for the widgets: bounded, never what a home screen must not show, and gone with the session.
@Suite(.timeLimit(.minutes(1)))
struct ShelfKeeperTests {
  private let now: Int64 = 1_800_000_000_000

  private func keeper(_ folder: ShelfFolder, _ bounds: ShelfBounds = .standard) -> ShelfKeeper {
    ShelfKeeper(folder, bounds: bounds) { [now] in now }
  }

  private func write(_ keeper: ShelfKeeper, _ library: FakeLibrary) async throws -> Shelf {
    try await keeper.commit(keeper.prepare(library), language: "de")
    return try #require(keeper.folder.shelf())
  }

  private func pictures(_ folder: ShelfFolder) -> Set<String> {
    Set(((try? FileManager.default.contentsOfDirectory(atPath: folder.url.path)) ?? []).filter { $0.hasSuffix(".jpg") })
  }

  @Test func eachSetHasTwelveAtMostAndEveryPictureIsSmall() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.all, (1...40).map { ShelfCandidate(id: id($0)) })
      library.set(.favorites, (41...45).map { ShelfCandidate(id: id($0), isFavorite: true) })
      library.state.withLock { $0.size = (width: 6000, height: 1500) }
      let shelf = try await write(keeper(folder), library)
      #expect(shelf[.all]?.photos.map(\.id) == (1...12).map(id))
      #expect(shelf[.favorites]?.photos.count == 5)
      #expect(shelf[.memories]?.photos == [])
      #expect(pictures(folder) == shelf.files && shelf.files.count == 17)
      for name in shelf.files {
        let source = try #require(CGImageSourceCreateWithURL(folder.url.appendingPathComponent(name) as CFURL, nil))
        let facts = try #require(CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any])
        let width = try #require(facts[kCGImagePropertyPixelWidth] as? Int), height = try #require(facts[kCGImagePropertyPixelHeight] as? Int)
        // 6000 by 1500 is cut by the longer side first.
        #expect(width == 2000 && height == 500)
        #expect(folder.size(name) <= ShelfBounds.standard.bytesPerPicture)
      }
      #expect(folder.language() == "de")
    }
  }

  @Test func allTheBytesTogetherHaveALimit() async throws {
    try await withFolder { folder in
      var bounds = ShelfBounds()
      bounds.bytes = 1
      let library = FakeLibrary()
      library.set(.all, [ShelfCandidate(id: id(1))])
      let shelf = try await write(keeper(folder, bounds), library)
      #expect(shelf[.all] == ShelfSet([], isIncomplete: true) && pictures(folder).isEmpty)
    }
  }

  /// Anyone who picks up the phone sees a home screen: nothing locked or hidden, nothing in the trash, no video, and outside
  /// a chosen album nobody else's photos and nothing archived.
  @Test func whatAHomeScreenMustNotShowIsNeverWritten() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      let bad = [
        ShelfCandidate(id: id(2), visibility: .locked), ShelfCandidate(id: id(3), visibility: .hidden),
        ShelfCandidate(id: id(4), visibility: .archive), ShelfCandidate(id: id(5), isTrashed: true),
        ShelfCandidate(id: id(6), isImage: false), ShelfCandidate(id: id(7), isOwn: false), ShelfCandidate(id: id(8), visibility: nil),
      ]
      library.set(.all, bad + [ShelfCandidate(id: id(1))])
      library.set(.favorites, bad.map { var one = $0; one.isFavorite = true; return one } + [ShelfCandidate(id: id(9))])
      library.set(.memories, bad.map { var one = $0; one.memory = id(100); return one } + [ShelfCandidate(id: id(10), memory: id(100))])
      let shelf = try await write(keeper(folder), library)
      #expect(shelf[.all]?.photos.map(\.id) == [id(1)])
      // Not a favorite.
      #expect(shelf[.favorites]?.photos == [])
      #expect(shelf[.memories]?.photos.map(\.id) == [id(10)])
      #expect(Set(library.fetched) == [id(1), id(10)])
    }
  }

  @Test func anAlbumShowsItsArchivedPhotosAndOthersButNeverLockedOrHidden() {
    let album = ShelfKey.album(id(50))
    #expect(ShelfRules.allows(ShelfCandidate(id: id(1), visibility: .archive, isOwn: false), in: album))
    for bad in [ShelfCandidate(id: id(2), visibility: .locked), ShelfCandidate(id: id(3), visibility: .hidden),
                ShelfCandidate(id: id(4), isTrashed: true), ShelfCandidate(id: id(5), isImage: false)] {
      #expect(!ShelfRules.allows(bad, in: album))
    }
  }

  @Test func onlyAlbumsThatWidgetsAskedForLatelyArePreparedFourAtMost() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.state.withLock { $0.albums = (50...57).map { ShelfAlbum(id: id($0), name: "Album \($0)") } }
      for album in 50...57 { library.set(.album(id(album)), [ShelfCandidate(id: id(album * 10), visibility: .archive, isOwn: false)]) }
      // Asked long ago, and of an album that is gone.
      try folder.wish(id(50), now: now - ShelfBounds.standard.wishAge - 1)
      try folder.wish(id(99), now: now)
      for album in 51...56 { try folder.wish(id(album), now: now - Int64(album)) }
      let keeper = keeper(folder)
      let shelf = try await write(keeper, library)
      #expect(Set(shelf.sets.keys.filter { $0.hasPrefix("album:") }) == Set((51...54).map { ShelfKey.album(id($0)).name }))
      #expect(shelf.albums.count == 8 && shelf[.album(id(51))]?.photos.map(\.link) == [.of(id(510), memory: nil, in: .album(id(51)))])
      #expect(await !keeper.isWaiting())
      try folder.wish(id(57), now: now)
      #expect(await keeper.isWaiting())
    }
  }

  @Test func withoutTheServerWhatWasThereStaysIfItMayStillBeShown() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.all, [ShelfCandidate(id: id(1)), ShelfCandidate(id: id(2))])
      let keeper = keeper(folder)
      _ = try await write(keeper, library)
      library.set(.all, [ShelfCandidate(id: id(3))])
      library.state.withLock { $0.failing = [id(3)] }
      library.change(ShelfCandidate(id: id(2), visibility: .locked))
      let shelf = try await write(keeper, library)
      #expect(shelf[.all] == ShelfSet([ShelfPhoto(id: id(1), file: ShelfKeeper.file(ShelfCandidate(id: id(1))), link: .photo(id(1)))], isIncomplete: true))
      #expect(pictures(folder) == shelf.files)
    }
  }

  /// In the background the lane may not be known yet: the memories there were stay, as far as they may still be shown.
  @Test func memoriesThatAreNotKnownYetStayAsTheyWere() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.memories, [1, 2].map { ShelfCandidate(id: id($0), caption: "2 years ago", memory: id(100)) })
      let keeper = keeper(folder)
      let first = try await write(keeper, library)
      library.state.withLock { $0.memories = nil }
      library.change(ShelfCandidate(id: id(2), visibility: .hidden))
      let shelf = try await write(keeper, library)
      #expect(shelf[.memories]?.photos == first[.memories]?.photos.filter { $0.id == id(1) })
      #expect(shelf[.memories]?.photos.first?.caption == "2 years ago" && shelf[.memories]?.photos.first?.link == .memory(id(100)))
    }
  }

  @Test func aPhotoLockedSinceIsTakenOffWithoutFetchingAnything() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.all, [ShelfCandidate(id: id(1)), ShelfCandidate(id: id(2))])
      library.set(.memories, [ShelfCandidate(id: id(2), caption: "3 years ago", memory: id(100))])
      let keeper = keeper(folder)
      _ = try await write(keeper, library)
      #expect(try await !keeper.sweep(library))
      library.change(ShelfCandidate(id: id(2), visibility: .locked))
      #expect(try await keeper.sweep(library))
      let shelf = try #require(folder.shelf())
      #expect(shelf[.all]?.photos.map(\.id) == [id(1)] && shelf[.memories]?.photos == [])
      #expect(pictures(folder) == shelf.files && library.fetched.count == 2)
    }
  }

  @Test func theEndOfTheSessionTakesEverythingButTheLanguage() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.all, [ShelfCandidate(id: id(1))])
      let keeper = keeper(folder)
      _ = try await write(keeper, library)
      try folder.wish(id(50), now: now)
      try await keeper.clear()
      #expect(folder.shelf() == nil && folder.wishes().isEmpty && pictures(folder).isEmpty)
      #expect(try FileManager.default.contentsOfDirectory(atPath: folder.url.path) == [ShelfFolder.languageName])
    }
  }

  /// A sign-out, or another account, while photos are fetched: nothing fetched afterwards is written, and nothing is committed.
  @Test func whatIsPreparedWhileTheSessionEndsIsNeverWritten() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.all, [ShelfCandidate(id: id(1)), ShelfCandidate(id: id(2))])
      library.state.withLock { $0.holds = true }
      let keeper = keeper(folder)
      let preparing = Task { try await keeper.prepare(library) }
      while !library.isWaiting { await Task.yield() }
      try await keeper.clear()
      library.release()
      await #expect(throws: ShelfKeeper.Failure.cleared) { _ = try await preparing.value }
      #expect(pictures(folder).isEmpty && folder.shelf() == nil)
      // Prepared before, committed after: dropped.
      let prepared = try await keeper.prepare(library)
      try await keeper.clear()
      await #expect(throws: ShelfKeeper.Failure.cleared) { try await keeper.commit(prepared) }
      #expect(folder.shelf() == nil)
    }
  }

  @Test func aShelfThatNamesSomethingOutsideItsFolderNamesNothing() throws {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: url) }
    let folder = ShelfFolder(url)
    var shelf = Shelf(writtenAt: 1)
    shelf[.all] = ShelfSet(["../../secret.jpg", "a/b.jpg", ".hidden", "ok.jpg"].map { ShelfPhoto(id: id(1), file: $0, link: .photo(id(1))) })
    try folder.write(shelf)
    #expect(folder.shelf()?[.all]?.photos.map(\.file) == ["ok.jpg"])
    try Data(count: ShelfFolder.largestFile + 1).write(to: url.appendingPathComponent(ShelfFolder.shelfName))
    #expect(folder.shelf() == nil)
  }
}
