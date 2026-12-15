import CoreGraphics
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import HomeWidgets

/// What the server says of each photo on the shelf, as a fake: shown, gone (locked, hidden, trashed or deleted elsewhere), or not
/// known (the server could not be asked).
final class FakeServer: ShelfServer {
  struct State {
    var gone: Set<RemoteId> = []
    var unknown: Set<RemoteId> = []
    var asked: [RemoteId] = []
    var running = 0
    var most = 0
    /// Called once, while the first answer is being given.
    var during: (@Sendable () async -> Void)?
  }

  let state = Mutex(State())

  func verdict(_ photo: RemoteId) async -> ShelfVerdict {
    let during = state.withLock { state in
      state.asked.append(photo)
      state.running += 1
      state.most = max(state.most, state.running)
      defer { state.during = nil }
      return state.during
    }
    await during?()
    try? await Task.sleep(for: .milliseconds(2))
    return state.withLock { state in
      state.running -= 1
      if state.gone.contains(photo) { return .gone }
      return state.unknown.contains(photo) ? .unknown : .shows
    }
  }
}

/// The app's run asks the server about every photo on the shelf, since the widget cannot (`specs/2026-12-15-native-widgets-design.md`,
/// "What may be shown"): what was locked, hidden or trashed on another device leaves at the next run, and a server that does not
/// answer changes nothing.
@Suite(.timeLimit(.minutes(1)))
struct ShelfCheckTests {
  private let now: Int64 = 1_800_000_000_000
  private let album = id(50)

  private func written(_ folder: ShelfFolder) async throws -> (ShelfKeeper, FakeLibrary) {
    let library = FakeLibrary()
    library.state.withLock { $0.albums = [ShelfAlbum(id: album, name: "Trip")] }
    library.set(.all, (1...4).map { ShelfCandidate(id: id($0)) })
    library.set(.favorites, [ShelfCandidate(id: id(2), isFavorite: true)])
    library.set(.album(album), [ShelfCandidate(id: id(2), isFavorite: true), ShelfCandidate(id: id(5), visibility: .archive, isOwn: false)])
    try folder.wish(.album(album), now: now)
    let keeper = ShelfKeeper(folder) { [now] in now }
    try await keeper.commit(keeper.prepare(library))
    return (keeper, library)
  }

  private func pictures(_ folder: ShelfFolder) -> Set<String> {
    Set(((try? FileManager.default.contentsOfDirectory(atPath: folder.url.path)) ?? []).filter { $0.hasSuffix(".jpg") })
  }

  /// Given photo 2 locked on another device and photo 3 not answered for, then 2 leaves every set it is in, with its picture, and 3
  /// stays.
  @Test func aPhotoTheServerNoLongerShowsLeavesEverySet() async throws {
    try await withFolder { folder in
      let (keeper, _) = try await written(folder)
      let server = FakeServer()
      server.state.withLock { state in
        state.gone = [id(2)]
        state.unknown = [id(3)]
      }
      #expect(try await keeper.check(server))
      let shelf = try #require(folder.shelf())
      #expect(shelf[.all]?.photos.map(\.id) == [id(1), id(3), id(4)])
      #expect(shelf[.favorites]?.photos == [] && shelf[.album(album)]?.photos.map(\.id) == [id(5)])
      #expect(pictures(folder) == shelf.files && shelf.files.count == 4)
      // Each once, however many sets it is in.
      #expect(server.state.withLock { $0.asked.count } == 5)
    }
  }

  /// Given a server that shows them all or cannot be reached, then the shelf is not written again.
  @Test func nothingGoneWritesNothing() async throws {
    try await withFolder { folder in
      let (keeper, _) = try await written(folder)
      let before = try Data(contentsOf: folder.url.appendingPathComponent(ShelfFolder.shelfName))
      let server = FakeServer()
      #expect(try await !keeper.check(server))
      server.state.withLock { $0.unknown = Set((1...5).map(id)) }
      #expect(try await !keeper.check(server))
      #expect(try Data(contentsOf: folder.url.appendingPathComponent(ShelfFolder.shelfName)) == before)
    }
  }

  /// A few at a time, never all at once.
  @Test func theServerIsAskedAFewAtATime() async throws {
    try await withFolder { folder in
      let library = FakeLibrary()
      library.set(.all, (1...12).map { ShelfCandidate(id: id($0)) })
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let server = FakeServer()
      #expect(try await !keeper.check(server, most: 3))
      #expect(server.state.withLock { ($0.asked.count, $0.most) } == (12, 3))
    }
  }

  /// A sign-out while the server is asked: nothing is written for the account that left.
  @Test func aClearWhileAskingWritesNothing() async throws {
    try await withFolder { folder in
      let (keeper, _) = try await written(folder)
      let server = FakeServer()
      server.state.withLock { state in
        state.gone = [id(1)]
        state.during = { try? await keeper.clear() }
      }
      await #expect(throws: ShelfKeeper.Failure.cleared) { try await keeper.check(server) }
      #expect(folder.shelf() == nil && pictures(folder).isEmpty)
    }
  }

  /// Given an album gone from the account (deleted, or a Space left), when the shelf is swept, then its photos, facts and its
  /// place among the collections go at once, and its widget says it is not found.
  @Test func aCollectionGoneIsSweptWholeAndItsWidgetSaysNotFound() async throws {
    try await withFolder { folder in
      let (keeper, library) = try await written(folder)
      #expect(try await !keeper.sweep(library))
      library.state.withLock { $0.albums = [] }
      #expect(try await keeper.sweep(library))
      let shelf = try #require(folder.shelf())
      #expect(shelf[.album(album)] == nil && shelf.collections.isEmpty && shelf.facts.isEmpty)
      let plan = WidgetPlanner.random(
        .album(album), showAlbumName: false, shelf: folder.contents(), pixels: CGSize(width: 10, height: 10),
        now: Date(timeIntervalSince1970: Double(now) / 1000), state: WidgetState(seed: 1, start: now)
      )
      #expect(plan.entries.map(\.message) == [.albumMissing])
    }
  }
}
